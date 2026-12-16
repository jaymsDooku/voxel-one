package dev.jayms;

import org.joml.FrustumIntersection;
import java.util.*;
import java.util.concurrent.*;

/** One CPU worker, at most four immutable jobs, one sliced GL upload. Owned by the render thread. */
public final class DetailedMeshScheduler implements AutoCloseable {
    public static final int MAX_JOBS=4;
    public static final long MAX_RESULT_BYTES=48L*1024*1024;
    public record Result(ChunkPos position,Chunk chunk,long revision,MeshData data,long meshNanos,long created) {}
    // Three queued/uploading pages + one being copied. Leave 21 MiB for the one
    // worker's growing builders, per-block ModelMesher scratch and upload slice.
    static final int PAGE_SLOTS = (int) ((MAX_RESULT_BYTES - (21L << 20))
            / (MeshDataGenerator.PAGE_QUADS * MeshDataGenerator.QUAD_BYTES)) - 1;
    private final Semaphore slots = new Semaphore(PAGE_SLOTS);
    public int pendingPages() { return PAGE_SLOTS - slots.availablePermits(); }

    private record Job(ChunkPos pos, Chunk chunk, long revision, long modelRevision, long created,
                       PageStream stream, Future<Long> future) {}

    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(MAX_JOBS),r->{var t=new Thread(r,"detailed-mesh");t.setDaemon(true);return t;});
    private final Map<ChunkPos,Job> jobs=new LinkedHashMap<>();
    enum Stage { BUDGET, BUILD, UPLOAD }
    // The chunk owns this marker until invalidation, replacement or eviction.
    record Failure(Object owner, long models) {}
    private final Object owner = new Object();
    private long budgets, builds, uploads;
    public record Failures(long budget, long build, long upload) {}
    public Failures failures() { return new Failures(budgets, builds, uploads); }

    boolean failed(World world, Chunk chunk) {
        var failure = chunk.failure;
        return failure != null && failure.owner == owner && failure.models == world.models().revision();
    }

    void fail(World world, Chunk chunk, Stage stage) {
        chunk.failure = new Failure(owner, world.models().revision());
        switch (stage) {
            case BUDGET -> budgets++;
            case BUILD -> builds++;
            case UPLOAD -> uploads++;
        }
        error = "Chunk " + stage + " failed. "
                + (chunk.getMesh() == null ? "No detail mesh." : "Previous mesh retained.")
                + " Edit to retry.";
    }

    static Stage classify(Throwable cause) {
        return cause instanceof MeshDataGenerator.BudgetExceeded
                ? Stage.BUDGET : Stage.BUILD;
    }

    public void beginFrame() {
        totalNanos = snapshotNanos = meshNanos = uploadNanos = uploadBytes = 0;
    }

    private final Map<ChunkPos,Long> waiting=new ConcurrentHashMap<>();
    private final NavigableMap<Long,Integer> waitingAges=new TreeMap<>();
    private Iterator<ChunkPos> waitingScan;
    private Iterator<Map.Entry<ChunkPos,Chunk>> dirtyScan;
    private Iterator<Map.Entry<ChunkPos,Long>> priorityScan;
    private void waitFor(ChunkPos p){if(!waiting.containsKey(p)){long now=System.nanoTime();waiting.put(p,now);waitingAges.merge(now,1,Integer::sum);}}
    private void stopWaiting(ChunkPos p){Long age=waiting.remove(p);if(age!=null)waitingAges.computeIfPresent(age,(k,n)->n==1?null:n-1);}

    private record Capture(ChunkPos pos,Chunk chunk,long revision,long models,long created,ChunkSnapshot snapshot) {}
    private Capture capture;
    private Mesh.Upload upload;
    private DetailMesh.Stage staged;
    private boolean coarse;

    public long totalNanos,snapshotNanos,meshNanos,uploadNanos,uploadBytes,rejected;
    public String error="";
    private boolean closed;
    public int queued(){return jobs.size()+(capture==null?0:1);}
    public int waiting(){return waiting.size();}
    public long oldestMillis(){long now=System.nanoTime(),oldest=now;for(var j:jobs.values())oldest=Math.min(oldest,j.created);if(!waitingAges.isEmpty())oldest=Math.min(oldest,waitingAges.firstKey());if(capture!=null)oldest=Math.min(oldest,capture.created);return (now-oldest)/1_000_000;}
    public static long bytes(MeshData d) {
        if (d==null) return 0;
        return 4L*((long)d.vertices().length+d.indices().length+(d.surface()==null ? 0 : d.surface().length))
                +(d.coarseLayers()==null ? 0 : d.coarseLayers().length);
    }
    private boolean valid(World world,Job j){return world.getLoadedChunks().get(j.pos)==j.chunk&&j.chunk.meshRevision()==j.revision&&world.models().revision()==j.modelRevision;}
    public boolean request(World world,ChunkPos p) {
        int trace=dev.jayms.OwnerTrace.begin("mesh.request");try{
        if(closed||capture!=null||queued()>=MAX_JOBS||jobs.containsKey(p))return false;
        Chunk c=world.getLoadedChunks().get(p);if(c==null||!c.dirty()||failed(world,c))return false;
        worker.purge();
        long start=System.nanoTime();var snapshot=ChunkSnapshot.begin(world,p,c,true);snapshotNanos+=System.nanoTime()-start;
        var next=new Capture(p,c,c.meshRevision(),world.models().revision(),System.nanoTime(),snapshot);
        stopWaiting(p);
        if(snapshot.complete())submit(next);else capture=next;
        return true;

        }finally{dev.jayms.OwnerTrace.end(trace,0);}
    }
    private boolean valid(World world,Capture c){return world.getLoadedChunks().get(c.pos)==c.chunk&&c.chunk.meshRevision()==c.revision&&world.models().revision()==c.models;}
    private void submit(Capture c) {
        var stream = new PageStream(slots);
        boolean cold = c.chunk.getMesh() == null;
        var future = new PublishedFuture<Long>(() -> {
            long start = System.nanoTime();
            if (!c.snapshot.isEmpty()) {
                try {
                    if (BrickData.enabled() && MeshDataGenerator.exceedsBudget(c.snapshot))
                        throw new MeshDataGenerator.BudgetExceeded(MeshDataGenerator.Limit.PAYLOAD);
                    MeshDataGenerator.pages(c.snapshot, data -> stream.send(data, false));
                } catch (MeshDataGenerator.BudgetExceeded limit) {
                    BrickData bricks = BrickData.enabled() ? BrickData.pack(c.snapshot) : null;
                    if (!cold && bricks == null) throw limit;
                    // The full-block proxy has at most 6*4096 quads. With a 256 KiB
                    // texture payload it still fits one page slot.
                    MeshDataGenerator.pages(MeshDataGenerator.coarse(c.snapshot),
                            data -> stream.send(data, true, bricks));
                }
            }
            return System.nanoTime() - start;
        });
        worker.execute(future);
        jobs.put(c.pos,new Job(c.pos,c.chunk,c.revision,c.models,c.created,stream,future));
    }

    private void capture(World world,long deadline) {
        int trace=dev.jayms.OwnerTrace.begin("mesh.snapshot");try{
        if(capture==null)return;
        if(!valid(world,capture)){capture=null;rejected++;return;}
        long start=System.nanoTime();boolean complete=capture.snapshot.pump(world,capture.pos,deadline,1536);
        snapshotNanos+=System.nanoTime()-start;
        if(complete){submit(capture);capture=null;}

        }finally{dev.jayms.OwnerTrace.end(trace,0);}
    }
    private void discard(Job job) {
        job.future.cancel(true);
        job.stream.discard();
    }

    private void clearStage() {
        if (upload != null) upload.close();
        if (staged != null) staged.close();
        upload = null;
        staged = null;
        coarse = false;
    }

    private void rejectStale(World world) {
        var iterator = jobs.values().iterator();
        boolean first = true;
        while (iterator.hasNext()) {
            Job j = iterator.next();
            if (!valid(world, j)) {
                if (first) clearStage();
                discard(j);
                iterator.remove();
                rejected++;
            }
            first = false;
        }
    }

    private boolean successful(World world, Job j) {
        try {
            meshNanos += j.future.get();
            if (valid(world, j)) return true;
            rejected++;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            rejected++;
        } catch (CancellationException e) {
            rejected++;
        } catch (ExecutionException e) {
            if (!valid(world, j) || e.getCause() instanceof CancellationException) rejected++;
            else fail(world, j.chunk, classify(e.getCause()));
        }
        return false;
    }

    /** CPU-only seam for single-page tests. Never mix with GL pumping. */
    public Result ready(World world) {
        capture(world, System.nanoTime() + 250_000L);
        rejectStale(world);
        if (jobs.isEmpty()) return null;
        Job j = jobs.values().iterator().next();
        if (j.stream.multiple()) {
            jobs.remove(j.pos);
            discard(j);
            throw new IllegalStateException("Use update for paged mesh jobs");
        }
        if (!j.future.isDone()) return null;
        jobs.remove(j.pos);
        try {
            long before = meshNanos;
            if (!successful(world, j)) return null;
            if (j.stream.multiple()) throw new IllegalStateException("Use update for paged mesh jobs");
            var page = j.stream.peek();
            return new Result(j.pos, j.chunk, j.revision, page == null ? null : page.data(),
                    meshNanos - before, j.created);
        } finally {
            j.stream.discard();
        }
    }

    private void finish(World world, Job j) {
        jobs.remove(j.pos);
        if (successful(world, j)) {
            DetailMesh complete = staged == null ? DetailMesh.EMPTY : staged.take(coarse);
            if (j.chunk.installDetail(complete, j.revision) && coarse) {
                budgets++;
                error = complete.bricks() == null
                        ? "Detail budget exceeded. Showing coarse geometry until the next edit."
                        : "Detail budget exceeded. Using brick traversal.";
            }
        }
        clearStage();
    }

    // The worker produces in insertion order. Drain the oldest stream BEFORE waiting for
    // completion so a producer blocked on a page slot can always resume.
    private void pump(World world, int limit, int bytesBudget, long deadline) {
        for (int i = 0; i < limit && !jobs.isEmpty() && System.nanoTime() < deadline; i++) {
            Job j = jobs.values().iterator().next();
            boolean done = j.future.isDone();
            var page = j.stream.peek();
            if (page == null) {
                if (!done) break;
                finish(world, j);
                continue;
            }
            try {
                if (!uploadPage(page, bytesBudget, deadline)) break;
                j.stream.release();
            } catch (RuntimeException e) {
                abortUpload(world, j, e);
                continue;
            }
            // A completed single-page job still publishes in one update.
            if (j.future.isDone() && j.stream.peek() == null) finish(world, j);
            if (uploadBytes >= bytesBudget) break;
        }
    }

    // Keep the page slot until both the geometry and any brick texture are staged.
    private boolean uploadPage(PageStream.Page page, int bytesBudget, long deadline) {
        if (upload == null) beginPage(page);
        uploadBytes += upload.pump(bytesBudget - (int) uploadBytes, deadline);
        if (!upload.ready()) return false;

        BrickData bricks = page.bricks();
        if (bricks != null) {
            if (staged.bricks == null) staged.bricks = new BrickTexture(bricks);
            uploadBytes += staged.bricks.pump(bricks, bytesBudget - (int) uploadBytes, deadline);
            if (staged.bricks.bytes() < bricks.bytes()) return false;
        }
        staged.add(upload.take(), page.data());
        upload.close();
        upload = null;
        return true;
    }

    private void beginPage(PageStream.Page page) {
        if (page.coarse() && !coarse) {
            clearStage();
            coarse = true;
        }
        if (staged == null) staged = new DetailMesh.Stage();
        staged.check(page.data());
        upload = new Mesh.Upload(page.data());
    }

    private void abortUpload(World world, Job job, RuntimeException cause) {
        clearStage();
        discard(job);
        jobs.remove(job.pos);
        if (!valid(world, job) || cause instanceof CancellationException) {
            rejected++;
        } else {
            fail(world, job.chunk, cause instanceof MeshDataGenerator.BudgetExceeded ? Stage.BUDGET : Stage.UPLOAD);
        }
    }

    // Finish columns at the eye first. A visible surface cannot replace its LOD
    // tile until the lower chunks in the same column have also finished.
    private void prioritizeNear(World world, float x, float z, long deadline) {
        int cx = Math.floorDiv((int) Math.floor(x), 16);
        int cz = Math.floorDiv((int) Math.floor(z), 16);
        if (!scanColumn(world, cx, cz, deadline)) return;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                if (!scanColumn(world, cx + dx, cz + dz, deadline)) return;
            }
        }
    }

    // Return false when no further columns can be scheduled this frame.
    private boolean scanColumn(World world, int cx, int cz, long deadline) {
        for (ChunkPos p : world.skyMembers(new ChunkPos(cx, 0, cz))) {
            if (queued() >= MAX_JOBS || capture != null || System.nanoTime() >= deadline) return false;
            Chunk chunk = world.dirtyMeshes().get(p);
            if (chunk != null && !chunk.isEmpty() && chunk.getMesh() == null) request(world, p);
        }
        return true;
    }

    public void update(World world, float x, float z, FrustumIntersection frustum,
                       int detailBlocks, int passBlocks, long nanosBudget, int bytesBudget) {
        int trace = OwnerTrace.begin("mesh.update");
        try {
            long updateStart = System.nanoTime();
            beginFrame();
            long deadline = System.nanoTime() + nanosBudget;
            rejectStale(world);
            pruneWaiting(world, x, z, passBlocks, deadline);
            if (System.nanoTime() < deadline) {
                capture(world, deadline);
                long start = System.nanoTime();
                boolean detailed = dev.jayms.net.Terrain.detailedVersion(world.terrain().version);
                pump(world, detailed ? MAX_JOBS : 1, bytesBudget, deadline);
                uploadNanos = System.nanoTime() - start;
                if (detailed) prioritizeNear(world, x, z, deadline);
                discoverDirty(world, x, z, passBlocks, deadline);
                fillSlots(world, x, z, frustum, detailBlocks, deadline);
            }
            totalNanos = System.nanoTime() - updateStart;
        } finally {
            OwnerTrace.end(trace, 0);
        }
    }

    // Resume each scan across frames so even a large backlog has bounded per-frame cost.
    private void pruneWaiting(World world, float x, float z, int passBlocks, long deadline) {
        if (waitingScan == null || !waitingScan.hasNext()) waitingScan = waiting.keySet().iterator();
        int examined = 0;
        while (waitingScan.hasNext() && examined++ < 32 && System.nanoTime() < deadline) {
            ChunkPos p = waitingScan.next();
            Chunk chunk = world.getLoadedChunks().get(p);
            if (chunk == null || !chunk.dirty() || (chunk.getMesh() == null &&
                    (Math.abs(p.chunkX() * 16 + 8 - x) > passBlocks ||
                     Math.abs(p.chunkZ() * 16 + 8 - z) > passBlocks))) {
                stopWaiting(p);
            }
        }
    }

    private static boolean inRange(ChunkPos p, float x, float z, int blocks) {
        return Math.abs(p.chunkX() * 16 + 8 - x) <= blocks &&
               Math.abs(p.chunkZ() * 16 + 8 - z) <= blocks;
    }

    private void discoverDirty(World world, float x, float z, int passBlocks, long deadline) {
        if (dirtyScan == null || !dirtyScan.hasNext()) dirtyScan = world.dirtyMeshes().entrySet().iterator();
        int examined = 0;
        while (dirtyScan.hasNext() && examined++ < 64 && System.nanoTime() < deadline) {
            var entry = dirtyScan.next();
            ChunkPos p = entry.getKey();
            Chunk chunk = entry.getValue();
            if (world.getLoadedChunks().get(p) != chunk) continue;
            if ((capture != null && capture.pos.equals(p)) || jobs.containsKey(p) || failed(world, chunk)) {
                stopWaiting(p);
            } else if (chunk.isEmpty()) {
                world.dirtyMeshes().remove(p, chunk);
                chunk.installMesh(null, null, chunk.meshRevision());
                stopWaiting(p);
            } else if (chunk.getMesh() != null || inRange(p, x, z, passBlocks)) {
                waitFor(p);
            }
        }
    }

    private void fillSlots(World world, float x, float z, FrustumIntersection frustum,
                           int detailBlocks, long deadline) {
        // Select one minimum at a time without copying or sorting the backlog.
        while (capture == null && queued() < MAX_JOBS && System.nanoTime() < deadline) {
            ChunkPos best = nextCandidate(world, x, z, frustum, detailBlocks, deadline);
            if (System.nanoTime() >= deadline || best == null || !request(world, best)) break;
        }
    }

    private ChunkPos nextCandidate(World world, float x, float z, FrustumIntersection frustum,
                                   int detailBlocks, long deadline) {
        ChunkPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        long now = System.nanoTime();
        if (priorityScan == null || !priorityScan.hasNext()) priorityScan = waiting.entrySet().iterator();
        int examined = 0;
        while (priorityScan.hasNext() && examined++ < 64 && System.nanoTime() < deadline) {
            var entry = priorityScan.next();
            ChunkPos p = entry.getKey();
            Chunk chunk = world.getLoadedChunks().get(p);
            if (chunk == null || !chunk.dirty()) {
                stopWaiting(p);
                continue;
            }
            if (jobs.containsKey(p) || failed(world, chunk)) continue;

            int minX = p.chunkX() * 16, minY = p.chunkY() * 16, minZ = p.chunkZ() * 16;
            double distance = Math.hypot(minX + 8 - x, minZ + 8 - z);
            boolean visible = inRange(p, x, z, detailBlocks) &&
                    frustum.testAab(minX, minY, minZ, minX + 16, minY + 16, minZ + 16);
            // Age eventually outranks visibility and distance, even for background jobs.
            double ageSeconds = (now - entry.getValue()) / 1e9;
            double score = distance + (visible ? 0 : 256) + (chunk.getMesh() == null ? -128 : 0) - ageSeconds * 64;
            if (score < bestScore) {
                bestScore = score;
                best = p;
            }
        }
        return best;
    }

    @Override public void close() {
        closed = true;
        capture = null;
        clearStage();
        jobs.values().forEach(this::discard);
        jobs.clear();
        waiting.clear();
        waitingAges.clear();
        waitingScan = null;
        dirtyScan = null;
        priorityScan = null;
        worker.shutdownNow();
    }
}
