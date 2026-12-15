package dev.jayms.render;

import dev.jayms.*;
import dev.jayms.net.Protocol;
import dev.jayms.net.model.ModelLibrary;
import java.util.*;
import java.util.concurrent.*;

/** Cached 16x16 sky tiles. Immutable preparation shares the bounded terrain CPU lane. */
public final class SkyVisibilityScheduler implements AutoCloseable {
    private static final int BATCH=8;
    private record Ticket(World owner,ChunkPos column,List<ChunkPos> positions,List<Chunk> chunks,long[] revisions,long edits,long models,long geometry,Object terrainGrid,boolean completeTerrain) {
        boolean valid(World world) {
            if(world!=owner||world.isClosed()||world.terrain().stressGrid()!=terrainGrid||world.models().revision()!=models||world.skyEditRevision(column)!=edits||world.skyMembers(column).size()!=positions.size()||!world.skyColumns().contains(column))return false;
            for(int i=0;i<positions.size();i++)if(world.getLoadedChunks().get(positions.get(i))!=chunks.get(i)||chunks.get(i).geometryVersion()!=revisions[i])return false;
            return true;
        }
        boolean displayValid(World world){
            if(!completeTerrain)return valid(world);
            return world==owner&&!world.isClosed()&&world.terrain().stressGrid()==terrainGrid&&world.models().revision()==models&&world.skyEditRevision(column)==edits&&world.geometryRevision(column.chunkX(),column.chunkZ())==geometry;
        }
    }
    public static final class Prepared {
        public final WorldSkyVisibility data;
        public final long createdNanos=System.nanoTime();
        private final List<Ticket> tickets;
        private final Map<ChunkPos,Cached> localParts;
        private final boolean residentIndependent;
        private final long logicalEdits,logicalGeometry,logicalMembership;
        private boolean hasPackingFence(World world){
            return logicalMembership>=0&&belongsTo(world)&&tickets.get(0).models==world.models().revision()&&tickets.get(0).terrainGrid==world.terrain().stressGrid();
        }
        private boolean unchangedTerrain(World world){
            if(tickets.isEmpty()||world.isClosed())return false;
            var t=tickets.get(0);return t.owner==world&&logicalEdits==world.editsVersion()&&logicalGeometry==world.skyGeometryRevision()&&t.models==world.models().revision()&&t.terrainGrid==world.terrain().stressGrid()&&(residentIndependent||logicalMembership==world.skyStamp());
        }
        private long validationStamp(World w){return residentIndependent?w.editsVersion():w.skyStamp();}
        private record Tile(ChunkPos column,WorldSkyVisibility data) {}
        public boolean belongsTo(World world){return !tickets.isEmpty()&&tickets.get(0).owner()==world;}
        public boolean localReady(World world,float x,float z){
            int cx=Math.floorDiv((int)Math.floor(x),16),cz=Math.floorDiv((int)Math.floor(z),16);
            for(int a=-3;a<3;a++)for(int b=-3;b<3;b++){
                var p=new ChunkPos(cx+a,0,cz+b);
                if(!world.skyColumns().contains(p)||!world.skyColumnReady(p))continue;
                var part=localParts.get(p);if(part==null||!part.valid(world))return false;
            }return true;
        }
        public Object localKey(float x,float z){
            int cx=Math.floorDiv((int)Math.floor(x),16)*16,cz=Math.floorDiv((int)Math.floor(z),16)*16;
            var result=new ArrayList<Tile>();for(int a=-3;a<3;a++)for(int b=-3;b<3;b++){var p=new ChunkPos(cx/16+a,0,cz/16+b);var part=localParts.get(p);if(part!=null)result.add(new Tile(p,part.data));}
            result.sort(Comparator.<Tile>comparingInt(t->t.column.chunkX()).thenComparingInt(t->t.column.chunkZ()));return result;
        }
        private World checked;private long stamp=Long.MIN_VALUE,models=Long.MIN_VALUE,geometry=Long.MIN_VALUE;private Object grid;private long changesChecked;
        private Prepared(WorldSkyVisibility data,List<Cached> parts,boolean fenced,long edits,long geometry,long membership){
            this.data=data;
            this.residentIndependent=parts.stream().allMatch(c->c.ticket.completeTerrain&&c.ticket.owner==parts.get(0).ticket.owner&&c.ticket.models==parts.get(0).ticket.models&&c.ticket.terrainGrid==parts.get(0).ticket.terrainGrid);
            this.tickets=parts.stream().map(Cached::ticket).toList();
            logicalEdits=fenced?edits:Long.MIN_VALUE;logicalGeometry=fenced?geometry:Long.MIN_VALUE;logicalMembership=fenced?membership:Long.MIN_VALUE;
            this.localParts=new HashMap<>();for(var c:parts)localParts.put(c.ticket.column,c);
        }
        public boolean valid(World world){
        int trace=dev.jayms.OwnerTrace.begin("sky.validate");int checks=0;try{
            if(world.isClosed()||checked!=world||models!=world.models().revision()||grid!=world.terrain().stressGrid())return false;
            if(stamp==validationStamp(world)&&geometry==world.skyGeometryRevision())return true;
            long latest=world.skyStamp();
            if(latest-changesChecked>64||latest<changesChecked)return false;
            for(long change=changesChecked+1;change<=latest;change++){
                checks++;
                var column=world.skyChange(change);if(column==null)return false;
                var part=localParts.get(column);if(part!=null&&!part.ticket.displayValid(world))return false;
            }
            stamp=validationStamp(world);geometry=world.skyGeometryRevision();changesChecked=latest;return true;

        }finally{dev.jayms.OwnerTrace.end(trace,checks);}
    }
    }
    /** GI samples sky above its local volume; below-boundary natural tiles are not dependencies. */
    public static boolean ceilingReady(Prepared prepared,World world,float x,float z){
        int cx=Math.floorDiv((int)Math.floor(x),16),cz=Math.floorDiv((int)Math.floor(z),16);
        for(int a=-3;a<3;a++)for(int b=-3;b<3;b++)if(world.requiresSkyCeiling(cx+a,cz+b)){
            if(prepared==null)return false;var part=prepared.localParts.get(new ChunkPos(cx+a,0,cz+b));if(part==null||!part.valid(world))return false;
        }return true;
    }
    public static Object ceilingKey(Prepared prepared,World world,float x,float z){
        int cx=Math.floorDiv((int)Math.floor(x),16),cz=Math.floorDiv((int)Math.floor(z),16);var result=new ArrayList<Prepared.Tile>();
        for(int a=-3;a<3;a++)for(int b=-3;b<3;b++)if(world.requiresSkyCeiling(cx+a,cz+b)){
            var p=new ChunkPos(cx+a,0,cz+b);var part=prepared==null?null:prepared.localParts.get(p);result.add(new Prepared.Tile(p,part==null?null:part.data));
        }return List.copyOf(result);
    }
    private static final class Cached {
        final Ticket ticket;final WorldSkyVisibility data;final long installedGeneration;
        private World checked;private long stamp=Long.MIN_VALUE,models=Long.MIN_VALUE,geometry=Long.MIN_VALUE;private Object grid;
        Cached(Ticket ticket,WorldSkyVisibility data,long generation){this.ticket=ticket;this.data=data;installedGeneration=generation;}
        WorldSkyVisibility data(){return data;}
        Ticket ticket(){return ticket;}
        boolean valid(World w){
            if(checked==w&&stamp==(ticket.completeTerrain?w.editsVersion():w.skyStamp())&&models==w.models().revision()&&geometry==w.skyGeometryRevision()&&grid==w.terrain().stressGrid())return true;
            if(!ticket.displayValid(w))return false;
            checked=w;stamp=ticket.completeTerrain?w.editsVersion():w.skyStamp();models=w.models().revision();geometry=w.skyGeometryRevision();grid=w.terrain().stressGrid();return true;
        }
    }
    private static final class Capture {
        final Ticket ticket;final ModelLibrary models;final Iterator<Protocol.Edit> edits;
        final List<WorldSkyVisibility.Geometry> chunks=new ArrayList<>();
        final List<WorldSkyVisibility.EditedCell> cells=new ArrayList<>();
        final Set<String> seen=new HashSet<>();int chunk;
        Capture(World w,ChunkPos column,ModelLibrary models) {
            var positions=new ArrayList<>(w.skyMembers(column));var references=new ArrayList<Chunk>();long[] revisions=new long[positions.size()];
            for(int i=0;i<positions.size();i++){Chunk c=w.getLoadedChunks().get(positions.get(i));references.add(c);revisions[i]=c.geometryVersion();}
            ticket=new Ticket(w,column,positions,references,revisions,w.skyEditRevision(column),w.models().revision(),w.geometryRevision(column.chunkX(),column.chunkZ()),w.terrain().stressGrid(),w.skyTerrainEquivalent(column));
            this.models=models;edits=w.skyEdits(column);
        }
        boolean pump(World world,long deadline) {
        int trace=dev.jayms.OwnerTrace.begin("sky.capture");try{
            while(chunk<ticket.positions.size()&&System.nanoTime()<deadline) {
                chunks.add(new WorldSkyVisibility.Geometry(ticket.positions.get(chunk),ticket.chunks.get(chunk).snapshot()));chunk++;
            }
            while(chunk==ticket.positions.size()&&edits.hasNext()&&System.nanoTime()<deadline) {
                var e=edits.next();if(!world.isLoaded(e.x(),e.y(),e.z())&&seen.add(e.cellKey()))cells.add(new WorldSkyVisibility.EditedCell(e.x(),e.y(),e.z(),world.cell(e.x(),e.y(),e.z()).copy().freeze()));
            }
            return chunk==ticket.positions.size()&&!edits.hasNext();

        }finally{dev.jayms.OwnerTrace.end(trace,chunk);}
    }
        WorldSkyVisibility.Input input(){return new WorldSkyVisibility.Input(List.copyOf(chunks),List.copyOf(cells),models);}
    }
    private final Map<ChunkPos,Cached> cache=new ConcurrentHashMap<>();
    /** A generation-bounded view freezes membership without an owner-thread cache copy. */
    private final ConcurrentSkipListMap<Long,Cached> cacheOrder=new ConcurrentSkipListMap<>();
    private Iterator<ChunkPos> scan;
    private Iterator<Map.Entry<ChunkPos,Cached>> cleaning;
    private Capture capture;
    private final List<Ticket> tickets=new ArrayList<>();
    private final List<WorldSkyVisibility.Input> inputs=new ArrayList<>();
    private Future<List<WorldSkyVisibility>> pending;
    private Future<Prepared> packed;
    private Prepared completed;private int validated;
    private long validationStamp,validationModels;private Object validationGrid;
    private WorldSkyVisibility lastProduced;
    private List<Cached> packingParts;
    private Iterator<Cached> packingIterator;
    private long generation,packingGeneration,submittedGeneration,bytes,packingInts;
    private int packingLimit;private boolean submittedTruncated;
    private World packingWorld;private long packingEdits,packingGeometry,packingModels,packingMembership;private Object packingGrid;private boolean packingCurrent;
    private ModelLibrary models;private World modelWorld;private long modelRevision=Long.MIN_VALUE;
    private boolean dirty,closed;
    public int packingChecks;
    public long rejected,workerNanos,ownerNanos,published,partialPublications,nearChecks,scanChecks;
    public int cachedColumns(){return cache.size();}
    private final java.util.concurrent.atomic.AtomicLong finishedWorkerNanos=new java.util.concurrent.atomic.AtomicLong();
    public int pending(){return (pending==null?0:1)+(packed==null&&completed==null?0:1)+(capture==null?0:1)+((dirty||packingIterator!=null||!inputs.isEmpty())?1:0);}
    public long cachedBytes(){return bytes;}
    public SkyVisibilityScheduler(){}
    private void remove(ChunkPos p,Cached c){if(cache.remove(p,c)){cacheOrder.remove(c.installedGeneration,c);bytes-=4L*c.data.data.length;generation++;dirty=true;}}

    private static boolean remoteUnloaded(World world,ChunkPos p,float x,float z) {
        return world.skyMembers(p).isEmpty()&&(Math.abs(p.chunkX()-Math.floorDiv((int)Math.floor(x),16))>6||Math.abs(p.chunkZ()-Math.floorDiv((int)Math.floor(z),16))>6);
    }
    private static final int MAX_CHANGES_PER_UPDATE = 64;
    private static final int MAX_TILES_PER_UPDATE = 8;

    private void collectPackedSky(World world) throws InterruptedException, ExecutionException {
        if (packed == null || !packed.isDone()) return;
        completed = packed.get();
        packed = null;
        boolean fenced = completed.hasPackingFence(world);
        validated = fenced ? packingParts.size() : 0;
        validationStamp = fenced ? completed.logicalMembership : world.skyStamp();
        validationModels = world.models().revision();
        validationGrid = world.terrain().stressGrid();
    }

    /** Resume validation across frames. Only publish once membership and all tiles are current. */
    private Prepared validateAndPublish(World world, long deadline) {
        int trace = OwnerTrace.begin("sky.publish");
        int checks = 0, changes = 0;
        try {
            if (!completed.belongsTo(world)
                    || validationModels != world.models().revision()
                    || validationGrid != world.terrain().stressGrid()) return rejectPackedSky();
            if (completed.unchangedTerrain(world)) {
                validated = packingParts.size();
                validationStamp = world.skyStamp();
            }
            while (validationStamp < world.skyStamp()
                    && changes < MAX_CHANGES_PER_UPDATE
                    && System.nanoTime() < deadline) {
                var column = world.skyChange(++validationStamp);
                changes++;
                if (column == null) return rejectPackedSky();
                var part = completed.localParts.get(column);
                if (part != null && !part.ticket.displayValid(world)) {
                    remove(column, part);
                    return rejectPackedSky();
                }
            }
            while (validationStamp == world.skyStamp()
                    && validated < packingParts.size()
                    && checks < MAX_TILES_PER_UPDATE
                    && System.nanoTime() < deadline) {
                var part = packingParts.get(validated++);
                checks++;
                if (!part.ticket.displayValid(world)) {
                    remove(part.ticket.column, part);
                    return rejectPackedSky();
                }
            }
            if (validated != packingParts.size() || validationStamp != world.skyStamp())
                return null;
            return publishPackedSky(world);
        } finally {
            OwnerTrace.end(trace, checks + changes);
        }
    }

    private Prepared rejectPackedSky() {
        rejected++;
        dirty = true;
        completed = null;
        packingParts = null;
        return null;
    }

    private Prepared publishPackedSky(World world) {
        published++;
        if (submittedGeneration != generation || submittedTruncated) {
            partialPublications++;
            dirty = true;
        }
        var ready = completed;
        lastProduced = ready.data;
        ready.checked = world;
        ready.stamp = ready.validationStamp(world);
        ready.models = validationModels;
        ready.geometry = world.skyGeometryRevision();
        ready.grid = validationGrid;
        ready.changesChecked = world.skyStamp();
        completed = null;
        packingParts = null;
        return ready;
    }

    private void collectPreparedTiles(World world) throws InterruptedException, ExecutionException {
        if (pending == null || !pending.isDone()) return;
        var results = pending.get();
        pending = null;
        for (int i = 0; i < results.size(); i++) {
            var ticket = tickets.get(i);
            if (!ticket.valid(world)) {
                rejected++;
                continue;
            }
            var next = new Cached(ticket, results.get(i), generation + 1);
            var old = cache.put(ticket.column, next);
            if (old != null) cacheOrder.remove(old.installedGeneration, old);
            cacheOrder.put(next.installedGeneration, next);
            bytes += 4L * next.data.data.length - (old == null ? 0 : 4L * old.data.data.length);
            generation++;
            dirty = true;
        }
        tickets.clear();
        inputs.clear();
        if (bytes > 4L * WorldSkyVisibility.MAX_INTS)
            throw new IllegalStateException(
                    "Loaded sky visibility exceeds bounded buffer capacity");
    }

    public Prepared update(World world, long nanos) {
        return update(world, 0, 0, nanos);
    }

    public Prepared update(World world, float x, float z, long nanos) {
        return update(world, x, z, nanos, false);
    }

    public Prepared update(World world, float x, float z, long nanos, boolean initial) {
        int trace = OwnerTrace.begin("sky.update");
        try {
            long start = System.nanoTime();
            long budget = Math.max(0, nanos);
            long deadline = start + budget;
            nearChecks = scanChecks = packingChecks = 0;
            workerNanos = finishedWorkerNanos.getAndSet(0);
            if (closed || world.isClosed()) return null;
            Prepared ready = null;
            try {
                collectPackedSky(world);
                if (completed != null) ready = validateAndPublish(world, deadline);
                collectPreparedTiles(world);
                long maintenanceDeadline = Math.min(deadline, start + budget / 8);
                long captureDeadline = Math.min(deadline, start + budget * 3 / 4);
                cleanCache(world, x, z, maintenanceDeadline);
                // Continue an existing pack first, leaving the last quarter for publication work.
                if (packingIterator != null) pack(world, captureDeadline);
                if (pending == null)
                    captureBatch(world, x, z, initial ? BATCH * 2 : BATCH, captureDeadline);
                pack(world, deadline);
                return ready;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (RejectedExecutionException e) {
                dirty = true;
                return ready;
            } catch (ExecutionException e) {
                throw new IllegalStateException("Sky visibility preparation failed", e.getCause());
            } finally {
                ownerNanos = System.nanoTime() - start;
            }
        } finally {
            OwnerTrace.end(trace, 0);
        }
    }

    private void cleanCache(World world, float x, float z, long deadline) {
        if (cleaning == null || !cleaning.hasNext()) cleaning = cache.entrySet().iterator();
        while (cleaning.hasNext() && System.nanoTime() < deadline) {
            var entry = cleaning.next();
            if (remoteUnloaded(world, entry.getKey(), x, z) || !entry.getValue().valid(world))
                remove(entry.getKey(), entry.getValue());
        }
    }

    private void captureBatch(World world, float x, float z, int batch, long deadline) {
        boolean nearExhausted = false;
        if (scan == null || !scan.hasNext()) scan = world.skyColumns().iterator();
        while ((capture != null || tickets.size() < batch) && System.nanoTime() < deadline) {
            if (capture == null) {
                // Reserve the last slot for the persistent scan so distant edits make progress.
                ChunkPos column = null;
                if (!nearExhausted && tickets.size() < batch - 1)
                    column = nearestPendingColumn(world, x, z);
                if (column == null) {
                    nearExhausted = true;
                    if (!scan.hasNext()) break;
                    column = scan.next();
                    scanChecks++;
                    if (remoteUnloaded(world, column, x, z) || !needsCapture(world, column))
                        continue;
                }
                capture = beginCapture(world, column);
            }
            if (!capture.ticket.valid(world)) {
                capture = null;
                rejected++;
                continue;
            }
            if (!capture.pump(world, deadline)) break;
            tickets.add(capture.ticket);
            inputs.add(capture.input());
            capture = null;
        }
        // A partially captured column stays on the owner thread until the next update.
        if (!inputs.isEmpty()) submitBatch(world);
    }

    private ChunkPos nearestPendingColumn(World world, float x, float z) {
        int cx = Math.floorDiv((int) Math.floor(x), 16);
        int cz = Math.floorDiv((int) Math.floor(z), 16);
        // Four rings include the loaded edge ahead of the predicted camera focus.
        for (int ring = 0; ring <= 4; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    nearChecks++;
                    var candidate = new ChunkPos(cx + dx, 0, cz + dz);
                    if (world.skyColumns().contains(candidate) && needsCapture(world, candidate))
                        return candidate;
                }
            }
        }
        return null;
    }

    private boolean needsCapture(World world, ChunkPos column) {
        for (var ticket : tickets) if (ticket.column.equals(column)) return false;
        var previous = cache.get(column);
        if (previous != null && previous.valid(world)) return false;
        // Partial terrain columns still use distant-parent coverage.
        return world.skyColumnReady(column);
    }

    private Capture beginCapture(World world, ChunkPos column) {
        if (modelWorld != world || modelRevision != world.models().revision()) {
            models = world.models().copy();
            modelRevision = world.models().revision();
            modelWorld = world;
        }
        return new Capture(world, column, models);
    }

    private void submitBatch(World world) {
        var work = List.copyOf(inputs);
        var timings = finishedWorkerNanos;
        pending =
                world.prepareTerrainTask(
                        () -> {
                            long then = System.nanoTime();
                            var result = new ArrayList<WorldSkyVisibility>(work.size());
                            for (var input : work) result.add(WorldSkyVisibility.build(input));
                            timings.addAndGet(System.nanoTime() - then);
                            return result;
                        });
    }

    private static final int MAX_PACKING_CHECKS = 256;

    private enum PackingProgress {
        PAUSED,
        COMPLETE,
        TRUNCATED
    }

    /** Both calls in one owner update share the same tile budget. */
    private void pack(World world, long deadline) {
        if (packed != null || completed != null || !dirty || System.nanoTime() >= deadline) return;
        int trace = OwnerTrace.begin("sky.pack");
        int before = packingChecks;
        try {
            if (packingIterator == null) beginPacking(world);
            // Once the snapshot changes, publication must validate the individual tiles.
            packingCurrent = packingCurrent && snapshotCurrent(world);
            var progress = selectTiles(world, deadline);
            if (progress != PackingProgress.PAUSED) submitMerge(world, progress);
        } finally {
            OwnerTrace.end(trace, packingChecks - before);
        }
    }

    private void beginPacking(World world) {
        packingGeneration = generation;
        packingParts = new ArrayList<>();
        packingIterator = cacheOrder.headMap(packingGeneration, true).values().iterator();
        packingLimit = cache.size();
        packingInts = 0;
        packingWorld = world;
        packingEdits = world.editsVersion();
        packingGeometry = world.skyGeometryRevision();
        packingModels = world.models().revision();
        packingGrid = world.terrain().stressGrid();
        packingMembership = world.skyStamp();
        packingCurrent = true;
    }

    private boolean snapshotCurrent(World world) {
        return packingWorld == world
                && packingEdits == world.editsVersion()
                && packingGeometry == world.skyGeometryRevision()
                && packingModels == world.models().revision()
                && packingGrid == world.terrain().stressGrid();
    }

    private PackingProgress selectTiles(World world, long deadline) {
        while (packingIterator.hasNext()) {
            if (packingParts.size() >= packingLimit) return PackingProgress.TRUNCATED;
            if (packingChecks >= MAX_PACKING_CHECKS || System.nanoTime() >= deadline)
                return PackingProgress.PAUSED;
            packingChecks++;
            var part = packingIterator.next();
            if (part.installedGeneration > packingGeneration) continue;
            if (!part.valid(world)) {
                remove(part.ticket.column, part);
                continue;
            }
            int size = part.data.data.length;
            if (packingInts + size > WorldSkyVisibility.MAX_INTS) return PackingProgress.TRUNCATED;
            packingParts.add(part);
            packingInts += size;
        }
        return PackingProgress.COMPLETE;
    }

    private void submitMerge(World world, PackingProgress progress) {
        submittedTruncated = progress == PackingProgress.TRUNCATED;
        submittedGeneration = packingGeneration;
        dirty = false;
        packingIterator = null;

        // Capture this generation's inputs before handing them to the terrain worker.
        var parts = packingParts;
        boolean fenced = packingCurrent;
        long edits = packingEdits;
        long geometry = packingGeometry;
        long membership = packingMembership;
        var timings = finishedWorkerNanos;
        var previous = lastProduced;
        packed =
                world.prepareTerrainTask(
                        () -> {
                            long then = System.nanoTime();
                            var result =
                                    WorldSkyVisibility.merge(
                                            parts.stream().map(Cached::data).toList());
                            // Identity signals the renderer that it can keep the existing GPU
                            // atlas.
                            if (previous != null && Arrays.equals(previous.data, result.data))
                                result = previous;
                            var prepared =
                                    new Prepared(
                                            result, parts, fenced, edits, geometry, membership);
                            timings.addAndGet(System.nanoTime() - then);
                            return prepared;
                        });
    }

    @Override public void close(){closed=true;if(pending!=null)pending.cancel(true);if(packed!=null)packed.cancel(true);pending=null;packed=null;completed=null;capture=null;cache.clear();cacheOrder.clear();tickets.clear();inputs.clear();packingParts=null;packingIterator=null;lastProduced=null;models=null;modelWorld=null;scan=null;cleaning=null;bytes=0;dirty=false;}
}
