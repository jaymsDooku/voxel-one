package dev.jayms;

import dev.jayms.net.*;
import dev.jayms.render.GraphicsProfile;
import static dev.jayms.render.GraphicsProfile.Key.*;
import static dev.jayms.TerrainTransitions.parent;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;

/** CPU generation stays on one worker; GL uploads and disposal stay on the render thread. */
public final class DistantTerrainRenderer implements AutoCloseable {
    public static final int MAX_PENDING = 8;
    private RenderDebug debug = RenderDebug.OFF;
    private volatile long lastBuildNanos;
    private long uploadNanos, uploadBytes;
    private int parentDraws;
    private final int[] lodDraws = new int[RenderDebug.PALETTE.size()];

    public void debug(RenderDebug mode) {
        debug = mode;
    }

    public record Stats(int wanted, int resident, long bytes, int pending, int deferred,
                        int maxTiles, long maxBytes, boolean pressure,
                        int selected, int submitted, int parentDraws, List<Integer> lodDraws,
                        int coarsened, int refined,
                        long lastBuildNanos, long uploadNanos, long uploadBytes,
                        int bricks, List<Integer> voxelNodes, int descended, int fallback, Streaming streaming) {}

    public record Streaming(long cpuCache,long cpuReady,long cpuReserved,long cpuScratch,long cpuPeak,long cpuLimit,
                            long gpuReserved,long gpuReservedPeak,long gpuStage,long gpuStagePeak,
                            long gpuPeak,long duplicatePeak,long evictions,long cancelled,long failures,
                            long oldestNanos,long maxQueueNanos,long maxBuildNanos,long maxReadyNanos,
                            long coverNanos,int provisional,long missingArea,int blocked,int cameraStep,long oldestAdmittedFrames) {}

    private Streaming streaming(List<DistantTerrainPlan.Tile> cut) {
        var cpu=queue.usage();
        long area=plan==null ? 0 : plan.roots().size()*1024L*1024;
        for (var tile:cut) area-=(long)tile.size()*tile.size();
        long now=System.nanoTime(),oldest=0;
        for (var job:pending.values()) oldest=Math.max(oldest,now-job.queued);
        int step=0;
        for (var tile:cut) if (tile.x()<=centerX && centerX<tile.x()+tile.size()
                && tile.z()<=centerZ && centerZ<tile.z()+tile.size()) step=tile.step();
        return new Streaming(hierarchy.chargedBytes(),cpu.ready(),cpu.reserved(),cpu.scratch()+(upload!=null?TerrainBuildQueue.UPLOAD:0),
                cpu.peak()+peakGlScratch+hierarchy.peakBytes(),TerrainBuildQueue.LIMIT+BrickHierarchy.BYTE_LIMIT,cache.reservedBytes(),cache.peakReservedBytes(),
                stagingBytes,peakStage,peakGpu,peakDuplicate,evictions,cancelled,failures,oldest,
                cpu.maxQueueNanos(),cpu.maxBuildNanos(),maxReady,coverNanos,covers.size(),area,cache.blocked(),step,cache.oldest(frame));
    }

    /** Snapshot on the render thread. Submitted and step counts exclude transition parents. */
    public Stats stats() {
        if (plan!=null) selectTiles();
        return stats(selectedCache);
    }

    Stats stats(List<DistantTerrainPlan.Tile> selection) {
        int bricks=0, descended=0, fallback=0;
        int[] nodes = new int[4];
        for (var tile : selection) {
            var range = ranges.get(tile);
            if (range == null) continue;
            var volume = range.volume();
            bricks += volume.bricks();
            nodes[0] += volume.ones();
            nodes[1] += volume.twos();
            nodes[2] += volume.fours();
            nodes[3] += volume.eights();
            descended += volume.descended();
            fallback += volume.fallback();
        }
        return new Stats(cache.wanted(), meshes.size(), meshBytes, pending.size(), cache.deferred(),
                cache.maxTiles(), cache.maxBytes(), cache.deferred() > 0,
                selection.size(), rendered - parentDraws, parentDraws,
                Arrays.stream(lodDraws).boxed().toList(),
                plan == null ? 0 : plan.coarsened(), plan == null ? 0 : plan.refined(),
                lastBuildNanos, uploadNanos, uploadBytes, bricks, Arrays.stream(nodes).boxed().toList(),
                descended, fallback, streaming(selection));
    }

    private final ThreadPoolExecutor worker =
            new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(MAX_PENDING),
                    r -> {
                        Thread thread = new Thread(r, "distant-terrain");
                        thread.setDaemon(true);
                        return thread;
                    });
    private Terrain terrain;
    private final BrickHierarchy hierarchy=new BrickHierarchy();
    private volatile DistantTerrainMesher mesher;
    private final Map<DistantTerrainPlan.Tile, Mesh> meshes = new HashMap<>();
    private final Map<DistantTerrainPlan.Tile, DistantTerrainMesher.Ranges> ranges = new HashMap<>();
    private final Map<DistantTerrainPlan.Tile,TerrainBuildQueue.Job> pending=new LinkedHashMap<>();
    private final TerrainBuildQueue queue=new TerrainBuildQueue();
    private final Map<DistantTerrainPlan.Tile,Long> stamps=new HashMap<>();
    private final Set<DistantTerrainPlan.Tile> covers=new HashSet<>();
    private static final long FRAME_BYTES=2L<<20;
    private World owner;
    private Mesh.Upload upload;
    private DistantTerrainPlan.Tile staging;
    private long stagingBytes,peakGpu,peakStage,peakDuplicate,peakGlScratch;
    private long evictions,cancelled,failures,frame,maxReady,coverNanos;
    private Map<String, Protocol.Edit> edits = Map.of();
    private long revision = -1;
    private DistantTerrainPlan plan;
    private final TerrainMeasurements measurements = new TerrainMeasurements();
    private int cacheMiB = 128;
    private final DistantTerrainCache cache = new DistantTerrainCache(cacheMiB);
    private boolean planDirty;
    private int centerX = Integer.MIN_VALUE, centerZ = Integer.MIN_VALUE;
    private int rendered;
    private int radius=DistantTerrainPlan.RADIUS;private float errorPixels=12;
    private long meshBytes,meshGeneration;
    private long casterRevision;

    public long casterRevision() { return casterRevision; }

    void recordRanges(DistantTerrainPlan.Tile tile,DistantTerrainMesher.Ranges uploaded) {
        if (tile.step() >= 8) casterRevision++;
        // F3 counts selected volume nodes even when drawing a whole legacy mesh.
        ranges.put(tile,uploaded);
    }

    public int renderSunCasters(ShaderProgram shader) {
        int count = 0;
        for (var tile : plan.shadowCut(meshes.keySet())) {
            int indices = ranges.get(tile).casters();
            if (indices == 0) continue;
            shader.setMatrix4("uModel", modelScratch.translation(tile.x(), 0, tile.z()));
            meshes.get(tile).renderPrefix(indices);
            count++;
        }
        return count;
    }
    private java.util.List<DistantTerrainPlan.Tile> selectedCache=java.util.List.of();private long selectedGeneration=-1;
    private Set<DistantTerrainPlan.Tile> selectedSet=Set.of();
    private final TerrainTransitions transitions=new TerrainTransitions();
    private final List<DistantTerrainPlan.Tile> transitionDraws=new ArrayList<>();
    private final Matrix4f modelScratch=new Matrix4f();
    private DistantTerrainPlan.Tuning tuning = DistantTerrainPlan.Tuning.DEFAULT;
    private int fullRadius = 32;

    public void settings(GraphicsProfile profile) {
        settings(profile.integer(HORIZON), profile.number(LOD), profile.integer(TERRAIN_CACHE));
        var next = DistantTerrainPlan.Tuning.from(profile);
        if (!tuning.equals(next)) {
            tuning = next;
            planDirty = true;
        }
        fullRadius = profile.integer(FULL_RADIUS);
        transitions.durationMillis(profile.integer(TRANSITION));
    }

    public void settings(int radius, float errorPixels) {
        settings(radius, errorPixels, cacheMiB);
    }

    public void settings(int radius, float errorPixels, int cacheMiB) {
        if (this.radius != radius || this.errorPixels != errorPixels || this.cacheMiB != cacheMiB) {
            this.radius = radius;
            this.errorPixels = errorPixels;
            this.cacheMiB = cacheMiB;
            planDirty = true;
        }
    }

    private int projectionPixels;
    private float screenProjection,elevation; private int screenHeight; private boolean orthographic;
    public void screen(Matrix4f projection,int height,boolean iso,float cameraY) {
        // Quantize viewport scale to avoid rebuilding on tiny zoom changes.
        int scale=Math.round(Math.abs(projection.m11())*height/32f)*32;
        if(scale!=projectionPixels || iso!=orthographic || Math.abs(cameraY-elevation)>16) {
            projectionPixels=scale;screenHeight=height;screenProjection=scale/(float)Math.max(1,height);orthographic=iso;elevation=cameraY;planDirty=true;
        }
    }

    public DistantTerrainRenderer(long seed) {
        this(seed, Terrain.CURRENT_VERSION);
    }

    public DistantTerrainRenderer(long seed, int generatorVersion) {
        terrain = new Terrain(seed, generatorVersion);
    }

    public WorldBounds bounds() {
        return plan.bounds();
    }

    public int renderedTiles() {
        return rendered;
    }

    // Prioritize all siblings on the path from the root to camera-adjacent
    // tiles. A lone child cannot replace its parent without the other three.
    static boolean nearFamily(DistantTerrainPlan.Tile tile, int x, int z) {
        int span = tile.size() == DistantTerrainPlan.ROOT_SIZE ? tile.size() : tile.size()*2;
        int left = Math.floorDiv(tile.x(),span)*span, back = Math.floorDiv(tile.z(),span)*span;
        return left <= x+64 && back <= z+64 && left+span >= x-64 && back+span >= z-64;
    }

    static boolean siblingsSelected(Set<DistantTerrainPlan.Tile> selected, DistantTerrainPlan.Tile parent) {
        int s = parent.size()/2;
        for (int x=0;x<2;x++) for (int z=0;z<2;z++)
            if (!selected.contains(new DistantTerrainPlan.Tile(parent.x()+x*s,parent.z()+z*s,s)))
                return false;
        return true;
    }

    public void update(World world, float x, float z) {
        frame++;
        uploadNanos = uploadBytes = coverNanos = 0;
        if (owner != world || terrain.stressGrid() != world.terrain().stressGrid()) resetTerrain(world);

        updatePlan(planCenter(x), planCenter(z));
        if (revision != world.editsVersion()) applyEdits(world);
        coverRoots(world);
        uploadReadyTiles(world);
        queueMissingTiles();
    }

    private void resetTerrain(World world) {
        remove(t -> true);
        cache.invalidate(t -> true);
        cache.resetAge();
        stamps.clear();
        measurements.reset();
        terrain = new Terrain(world.terrain().seed, world.terrain().version);
        terrain.stressGrid(world.terrain().stressGrid());
        owner = world;
        revision = -1;
        edits = Map.of();
        plan = null;
        casterRevision++;
    }

    private static int planCenter(float coordinate) {
        return Math.floorDiv((int) Math.floor(coordinate), 16) * 16;
    }

    private void updatePlan(int px, int pz) {
        long now = System.nanoTime();
        boolean moved = plan == null || planDirty || px != centerX || pz != centerZ;
        // Deferred families cannot arrive until the plan changes. Wait only for admitted work.
        boolean settled = pending.isEmpty() && meshes.size() == cache.limit()
                && cache.firstMissing(meshes.keySet()) == cache.limit();
        if (!moved && !measurements.due(now, settled, cache.deferred() > 0)) return;

        planDirty = false;
        boolean jump = plan == null || Math.max(Math.abs(px - centerX), Math.abs(pz - centerZ)) >= 512;
        if (jump) {
            cache.resetAge();
            transitions.reset();
        }
        int dx = jump ? 0 : tuning.lead(px - centerX);
        int dz = jump ? 0 : tuning.lead(pz - centerZ);
        centerX = px;
        centerZ = pz;
        plan = new DistantTerrainPlan(px, pz, screenProjection, screenHeight, orthographic,
                Math.max(0, elevation - 24), radius, errorPixels, measurements::error, tuning);
        measurements.planned(plan, now, !moved);
        stamps.keySet().retainAll(new HashSet<>(plan.tiles()));
        cache.replan(plan, px, pz, cacheMiB, measurements, dx, dz, frame, meshes.keySet());
        selectedGeneration = -1;
        remove(t -> !cache.admitted(t));
        reprioritize();
    }

    private void applyEdits(World world) {
        Map<String, Protocol.Edit> next = world.editsSnapshot();
        var changed = DistantTerrainMesher.changedTiles(terrain, edits, next);
        Predicate<DistantTerrainPlan.Tile> dirty = changed::contains;
        for (var tile : plan.tiles()) {
            if (!dirty.test(tile)) continue;
            stamps.put(tile, world.editsVersion());
            cache.waiting(tile, frame);
        }
        changed.forEach(transitions::invalidate);
        measurements.invalidate(changed);
        cancel(dirty);
        int blocked = cache.blocked();
        var drop = cache.invalidateEdits(dirty, meshes.keySet());
        if (blocked != cache.blocked()) planDirty = true;
        remove(drop::contains);
        reprioritize();
        edits = next;
        mesher = new DistantTerrainMesher(terrain, edits.values(), hierarchy);
        revision = world.editsVersion();
        casterRevision++;
    }

    private void uploadReadyTiles(World world) {
        long deadline = System.nanoTime() + 1_500_000L;
        while (System.nanoTime() < deadline && uploadBytes < FRAME_BYTES) {
            int first = cache.firstMissing(meshes.keySet());
            if (first >= cache.limit()) break;
            var tile = cache.tile(first);
            if (!tile.equals(staging)) abandonUpload();
            try {
                if (!reserveGroup(first)) break;
                if (!publish(world, tile, deadline)) break;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Terrain generation interrupted", e);
            } catch (ExecutionException e) {
                throw new IllegalStateException("Terrain generation failed", e.getCause());
            }
        }
    }

    private void queueMissingTiles() {
        int first = cache.firstMissing(meshes.keySet());
        for (int i = first; i < cache.limit() && pending.size() < MAX_PENDING; i++) {
            var tile = cache.tile(i);
            if (!cache.needsBuild(tile, meshes.keySet()) || pending.containsKey(tile)) continue;
            var job = queue.reserve(stamps.getOrDefault(tile, 0L), () -> prepareTile(tile));
            if (job == null) break; // A cancelled callable is still unwinding.
            pending.put(tile, job);
            worker.execute(job);
        }
    }

    private DistantTerrainMesher.Prepared prepareTile(DistantTerrainPlan.Tile tile) {
        long start = System.nanoTime();
        // Read the current mesher on the worker. Dirty jobs are cancelled before publication.
        var result = mesher.prepare(tile);
        lastBuildNanos = System.nanoTime() - start;
        return result;
    }

    static int lead(int delta) { return DistantTerrainPlan.Tuning.DEFAULT.lead(delta); }

    private void coverRoots(World world) {
        for (var node:plan.roots()) {
            var root=node.tile();
            if (meshes.containsKey(root)) continue;
            abandonUpload();
            peakGlScratch=TerrainBuildQueue.UPLOAD+TerrainBuildQueue.COVER;
            long start=System.nanoTime();
            var data=DistantTerrainMesher.cover(world.terrain(),root);
            long bytes=DetailedMeshScheduler.bytes(data.data());
            int limit=cache.limit();
            cache.covered(root,bytes);
            if (cache.limit()<limit) remove(t -> !cache.admitted(t));
            checkGpu(bytes,0);
            try (var stage=new Mesh.Upload(data.data())) {
                while (!stage.ready()) stage.pump((int)bytes,Long.MAX_VALUE);
                meshes.put(root,stage.take());
            }
            covers.add(root);
            recordRanges(root,data.ranges());
            meshBytes+=bytes;
            meshGeneration++;
            uploadBytes+=bytes;
            coverNanos+=System.nanoTime()-start;
        }
    }

    private void checkGpu(long next,long old) {
        if (meshBytes+next>cache.maxBytes()) throw new AssertionError("Terrain admission overflow");
        peakGpu=Math.max(peakGpu,meshBytes+next);
        peakStage=Math.max(peakStage,next);
        peakDuplicate=Math.max(peakDuplicate,Math.min(next,old));
    }

    private void abandonUpload() {
        if (upload!=null) {
            upload.close();
            upload=null;
            staging=null;
            stagingBytes=0;
        }
    }

    private boolean current(World world,DistantTerrainPlan.Tile tile,TerrainBuildQueue.Job job) {
        return owner==world && !world.isClosed() && world.editsVersion()==revision
                && terrain.stressGrid()==world.terrain().stressGrid()
                && stamps.getOrDefault(tile,0L)==job.stamp && pending.get(tile)==job && cache.admitted(tile);
    }

    private boolean publish(World world,DistantTerrainPlan.Tile tile,long deadline)
            throws InterruptedException,ExecutionException {
        var job=pending.get(tile);
        var ready=job.get();
        if (!current(world,tile,job)) { cancel(tile::equals); return false; }
        long bytes=DetailedMeshScheduler.bytes(ready.data());
        long start=System.nanoTime();
        Mesh previous=meshes.get(tile);
        try {
            if (upload==null) {
                checkGpu(bytes,previous==null?0:previous.byteSize());
                peakGlScratch=Math.max(peakGlScratch,TerrainBuildQueue.UPLOAD);
                upload=new Mesh.Upload(ready.data());
                staging=tile;
                stagingBytes=bytes;
                maxReady=Math.max(maxReady,start-job.finished);
            }
            uploadBytes+=upload.pump((int)(FRAME_BYTES-uploadBytes),deadline);
            if (!upload.ready()) return false;
        } catch (IllegalStateException failed) {
            // Keep the old parent and stop retrying this family until invalidated.
            park(tile);
            return false;
        } finally {
            uploadNanos+=System.nanoTime()-start;
        }
        if (!current(world,tile,job)) { cancel(tile::equals); return false; }
        meshes.put(tile,upload.take());
        abandonUpload();
        if (previous!=null) dispose(tile,previous);
        meshBytes+=bytes;
        recordRanges(tile,ready.ranges());
        measurements.measure(plan,tile,ready.error());
        cache.installed(tile);
        meshGeneration++;
        pending.remove(tile).discard();
        return true;
    }

    private void park(DistantTerrainPlan.Tile tile) {
        failures++;
        cache.block(tile);
        planDirty=true;
        cancel(tile::equals);
    }

    // Wait for every missing sibling without blocking the render thread. Reserve
    // the whole group before its first GL allocation, even across paced frames.
    private boolean reserveGroup(int first) throws InterruptedException, ExecutionException {
        int end = cache.groupEnd(first);
        for (int i = first; i < end; i++) {
            var tile = cache.tile(i);
            if (!cache.needsBuild(tile, meshes.keySet())) continue;
            var job = pending.get(tile);
            if (job == null || !job.isDone()) return false;
        }
        int oldLimit = cache.limit();
        for (int i = first; i < end && i < cache.limit(); i++) {
            var tile = cache.tile(i);
            if (cache.needsBuild(tile, meshes.keySet())) {
                try {
                    cache.measure(tile,DetailedMeshScheduler.bytes(pending.get(tile).get().data()));
                } catch (ExecutionException failure) {
                    park(tile);
                    if (failure.getCause() instanceof DistantTerrainMesher.Oversize) return false;
                    throw failure;
                }
            }
        }
        if (cache.limit() < oldLimit) {
            for (int i = oldLimit - 1; i >= cache.limit(); i--) {
                var tile = cache.tile(i);
                Mesh mesh = meshes.remove(tile);
                if (mesh != null) { evictions++; dispose(tile,mesh); }
            }
            cancel(t -> !cache.admitted(t));
        }
        return first < cache.limit();
    }

    private void reprioritize() {
        var next = new HashSet<DistantTerrainPlan.Tile>();
        for (int i = cache.firstMissing(meshes.keySet()); i < cache.limit() && next.size() < MAX_PENDING; i++) {
            var tile = cache.tile(i);
            if (cache.needsBuild(tile, meshes.keySet())) next.add(tile);
        }
        cancel(t -> !next.contains(t));
    }

    private void dispose(DistantTerrainPlan.Tile tile, Mesh mesh) {
        covers.remove(tile);
        cache.retired(tile);
        meshBytes -= mesh.byteSize();
        mesh.close();
        transitions.invalidate(tile);
        ranges.remove(tile);
        if (tile.step() >= 8) casterRevision++;
        meshGeneration++;
    }

    private void remove(Predicate<DistantTerrainPlan.Tile> obsolete) {
        meshes.entrySet()
                .removeIf(
                        e -> {
                            if (!obsolete.test(e.getKey())) return false;
                            evictions++;
                            dispose(e.getKey(), e.getValue());
                            return true;
                        });
        cancel(obsolete);
    }

    private void cancel(Predicate<DistantTerrainPlan.Tile> obsolete) {
        pending.entrySet()
                .removeIf(
                        e -> {
                            if (!obsolete.test(e.getKey())) return false;
                            if (e.getKey().equals(staging)) abandonUpload();
                            cancelled++;
                            e.getValue().discard();
                            return true;
                        });
        worker.purge();
    }

    private final Set<ChunkPos> near = new HashSet<>();
    private final Set<ChunkPos> visibleDetail = new HashSet<>();

    private void selectTiles() {
        if (selectedGeneration == meshGeneration) return;
        selectedCache = plan.select(meshes.keySet());
        selectedSet = new HashSet<>(selectedCache);
        selectedGeneration = meshGeneration;
    }

    static boolean fullDetail(boolean wasNear, float distance) {
        return fullDetail(wasNear, distance, 32);
    }

    static boolean fullDetail(boolean wasNear, float distance, int radius) {
        return distance <= radius + (wasNear ? 8 : 0);
    }

    /** Keep full geometry until a one-block surface tile can replace it.
     * Always prefer resident edits and non-generator content within the graphics range. */
    public Set<ChunkPos> detailMask(World world, float x, float z, int range) {
        var complete = world.renderedColumns(x,z,range);
        if (!Terrain.detailedVersion(terrain.version)) return complete;
        selectTiles();
        near.retainAll(complete);
        visibleDetail.clear();
        for (var p : complete) {
            // Wider parent cells span several chunk columns and cannot yet be
            // clipped at a chunk edge. Their children have explicit skirts.
            int bx = p.chunkX()*16, bz = p.chunkZ()*16;
            if (selectedSet.contains(new DistantTerrainPlan.Tile(Math.floorDiv(bx,512)*512,
                    Math.floorDiv(bz,512)*512,512))
                    || selectedSet.contains(new DistantTerrainPlan.Tile(Math.floorDiv(bx,1024)*1024,
                    Math.floorDiv(bz,1024)*1024,1024))) continue;
            float distance = Math.max(Math.abs(p.chunkX()*16+8-x),Math.abs(p.chunkZ()*16+8-z));
            if (fullDetail(near.contains(p),distance,Math.min(range,fullRadius))) near.add(p);
            else near.remove(p);
            if (near.contains(p) || world.skyEditRevision(p) != 0
                    || world.geometryRevision(p.chunkX(),p.chunkZ()) != 0
                    || !selectedSet.contains(new DistantTerrainPlan.Tile(p.chunkX()*16,p.chunkZ()*16,16)))
                visibleDetail.add(p);
        }
        return visibleDetail;
    }

    private boolean currentMesh(DistantTerrainPlan.Tile tile) {
        return meshes.containsKey(tile) && !covers.contains(tile) && cache.current(tile);
    }

    // A wide parent cannot be cut at a 16-block mask edge. Smaller tiles have
    // internal skirts and share the same fragment mask as their children.
    static boolean canFade(DistantTerrainPlan.Tile tile,int[] rows,int ox,int oz) {
        var mask=coverage(rows,Math.floorDiv(tile.x(),16)-ox,Math.floorDiv(tile.z(),16)-oz,tile.step());
        return mask!=Coverage.FULL && (mask!=Coverage.PARTIAL || tile.step()<=16);
    }

    private boolean inView(FrustumIntersection frustum,DistantTerrainPlan.Tile tile) {
        if (tile.x()>=bounds().maxX() || tile.z()>=bounds().maxZ()
                || tile.x()+tile.size()<=bounds().minX() || tile.z()+tile.size()<=bounds().minZ()) return false;
        return frustum.testAab(tile.x(),Terrain.MIN_Y,tile.z(),tile.x()+tile.size(),
                terrain.maxY()+1,tile.z()+tile.size());
    }

    private enum Coverage { FULL, PARTIAL, HALO, NONE }

    /** Return the index prefix needed for the current mask and neighbouring LOD tiles. */
    static int visibleIndices(DistantTerrainPlan.Tile tile, DistantTerrainMesher.Ranges ranges,
                              int[] rows, int ox, int oz, Set<DistantTerrainPlan.Tile> selected,
                              Set<DistantTerrainPlan.Tile> fading) {
        int x = Math.floorDiv(tile.x(), 16) - ox;
        int z = Math.floorDiv(tile.z(), 16) - oz;
        return switch (coverage(rows, x, z, tile.step())) {
            case FULL -> 0;
            case PARTIAL -> ranges.all();
            case HALO -> ranges.border();
            case NONE -> needsBorder(tile, selected, fading) ? ranges.border() : ranges.base();
        };
    }

    private static Coverage coverage(int[] rows, int x, int z, int size) {
        // A one-column halo catches detailed neighbours that need this tile's border.
        if (x + size < 0 || z + size < 0 || x > 16 || z > 16) return Coverage.NONE;
        int interior = columnMask(x, x + size);
        int halo = columnMask(x - 1, x + size + 1);
        boolean full = x >= 0 && z >= 0 && x + size <= 16 && z + size <= 16;
        boolean clipped = false;
        boolean nearby = false;
        for (int row = Math.max(0, z - 1); row < Math.min(16, z + size + 1); row++) {
            nearby |= (rows[row] & halo) != 0;
            if (row < z || row >= z + size) continue;
            int covered = rows[row] & interior;
            full &= covered == interior;
            clipped |= covered != 0;
        }
        if (full) return Coverage.FULL;
        if (clipped) return Coverage.PARTIAL;
        return nearby ? Coverage.HALO : Coverage.NONE;
    }

    /** Bits for the half-open interval [start, end) clipped to the 16-column detail mask. */
    private static int columnMask(int start, int end) {
        int left = Math.max(0, start);
        int right = Math.min(16, end);
        return (1 << right) - (1 << left);
    }

    private static boolean needsBorder(DistantTerrainPlan.Tile tile, Set<DistantTerrainPlan.Tile> selected,
                                       Set<DistantTerrainPlan.Tile> fading) {
        if (fading.contains(tile) || fading.contains(parent(tile))) return true;
        int x = tile.x(), z = tile.z(), size = tile.size();
        return exposedEdge(x - size, z, size, selected, fading)
                || exposedEdge(x + size, z, size, selected, fading)
                || exposedEdge(x, z - size, size, selected, fading)
                || exposedEdge(x, z + size, size, selected, fading);
    }

    private static boolean exposedEdge(int x, int z, int size, Set<DistantTerrainPlan.Tile> selected,
                                       Set<DistantTerrainPlan.Tile> fading) {
        var neighbour = new DistantTerrainPlan.Tile(x, z, size);
        return !selected.contains(neighbour) || fading.contains(neighbour) || fading.contains(parent(neighbour));
    }

    public void render(ShaderProgram shader, FrustumIntersection frustum, Set<ChunkPos> detailed) {
        int ox = Math.floorDiv(centerX, 16) - 7, oz = Math.floorDiv(centerZ, 16) - 7;
        int[] rows = detailRows(detailed, ox, oz);
        bindTerrain(shader, rows, ox, oz);
        rendered = parentDraws = 0;
        Arrays.fill(lodDraws, 0);
        selectTiles();

        boolean detailedTerrain = Terrain.detailedVersion(terrain.version);
        long now = (long) (org.lwjgl.glfw.GLFW.glfwGetTime() * 1_000_000_000L);
        transitions.begin(selectedSet, this::currentMesh,
                tile -> inView(frustum, tile) && canFade(tile, rows, ox, oz), now);
        for (var tile : drawOrder()) {
            if (!inView(frustum, tile)) continue;
            int count = detailedTerrain
                    ? visibleIndices(tile, ranges.get(tile), rows, ox, oz, selectedSet, transitions.parents())
                    : meshes.get(tile).indexCount();
            if (count == 0) continue;
            drawTile(shader, tile, count);
            if (tile.step() > 1 && currentMesh(tile) && canFade(tile, rows, ox, oz))
                transitions.submitted(tile);
        }

        if (debug == RenderDebug.LOD) shader.setVector3("uDebugTint", 0, 0, 0);
        shader.setInt("uDistantTerrain", 0);
        shader.setFloat("uLodFade", 1);
        shader.setInt("uLodParent", 0);
    }

    private static int[] detailRows(Set<ChunkPos> detailed, int ox, int oz) {
        int[] rows = new int[16];
        for (ChunkPos column : detailed) {
            int x = column.chunkX() - ox, z = column.chunkZ() - oz;
            if (x >= 0 && x < 16 && z >= 0 && z < 16) rows[z] |= 1 << x;
        }
        return rows;
    }

    private void bindTerrain(ShaderProgram shader, int[] rows, int ox, int oz) {
        shader.setVector3("uTerrainMinimum", bounds().minX(), 0, bounds().minZ());
        shader.setVector3("uTerrainMaximum", bounds().maxX(), 0, bounds().maxZ());
        shader.setVector3("uDetailOrigin", ox, 0, oz);
        shader.setInts("uDetailRows", rows);
        shader.setInt("uDistantTerrain", 1);
        shader.setInt("uVertexColor", 1);
        shader.setInt("uInstanced", 0);
    }

    private Iterable<DistantTerrainPlan.Tile> drawOrder() {
        transitionDraws.clear();
        if (transitions.parents().isEmpty()) return selectedCache;
        transitionDraws.addAll(selectedCache);
        transitions.appendExtras(transitionDraws);
        return transitionDraws;
    }

    private void drawTile(ShaderProgram shader, DistantTerrainPlan.Tile tile, int count) {
        shader.setMatrix4("uModel", modelScratch.translation(tile.x(), 0, tile.z()));
        boolean parent = transitions.parents().contains(tile);
        shader.setFloat("uLodFade", transitions.threshold(tile));
        shader.setInt("uLodParent", parent ? 1 : 0);
        int level = Integer.numberOfTrailingZeros(tile.step());
        if (parent) parentDraws++;
        else lodDraws[level]++;
        if (debug == RenderDebug.LOD) {
            var colour = RenderDebug.PALETTE.get(level);
            shader.setVector3("uDebugTint", colour.r(), colour.g(), colour.b());
        }
        meshes.get(tile).renderPrefix(count);
        rendered++;
    }

    @Override
    public void close() {
        cancel(t -> true);
        edits=Map.of();
        abandonUpload();
        worker.shutdownNow();
        meshes.forEach(this::dispose);
        meshes.clear();
        covers.clear();
        meshBytes=0;
        plan=null;
        owner=null;
        selectedCache=List.of();
        selectedSet=Set.of();
        transitions.reset();
        transitionDraws.clear();
        cache.invalidate(t -> true);
        ranges.clear();
        pending.clear();
    }
}
