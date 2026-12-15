package dev.jayms;

import org.joml.FrustumIntersection;
import java.util.*;
import java.util.concurrent.*;

/** One CPU worker, at most four immutable jobs, one sliced GL upload. Owned by the render thread. */
public final class DetailedMeshScheduler implements AutoCloseable {
    public static final int MAX_JOBS=4;
    public static final long MAX_RESULT_BYTES=48L*1024*1024;
    public record Result(ChunkPos position,Chunk chunk,long revision,MeshData data,long meshNanos,long created) {}
    private record Job(ChunkPos pos,Chunk chunk,long revision,long modelRevision,long created,Future<Result> future) {}
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(MAX_JOBS),r->{var t=new Thread(r,"detailed-mesh");t.setDaemon(true);return t;});
    private final Map<ChunkPos,Job> jobs=new LinkedHashMap<>();
    private static final class CompletionLimit extends IllegalStateException {}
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
        return cause instanceof MeshDataGenerator.BudgetExceeded || cause instanceof CompletionLimit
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
    private Mesh.Upload upload;private Result uploading;
    private long uploadModels;
    public long totalNanos,snapshotNanos,meshNanos,uploadNanos,uploadBytes,rejected;
    public String error="";
    private boolean closed;
    public int queued(){return jobs.size()+(upload==null?0:1)+(capture==null?0:1);}
    public int waiting(){return waiting.size();}
    public long oldestMillis(){long now=System.nanoTime(),oldest=now;for(var j:jobs.values())oldest=Math.min(oldest,j.created);if(!waitingAges.isEmpty())oldest=Math.min(oldest,waitingAges.firstKey());if(uploading!=null)oldest=Math.min(oldest,uploading.created);if(capture!=null)oldest=Math.min(oldest,capture.created);return (now-oldest)/1_000_000;}
    public static long bytes(MeshData d){return d==null?0:4L*((long)d.vertices().length+d.indices().length+(d.surface()==null?0:d.surface().length));}
    private boolean valid(World world,Job j){return world.getLoadedChunks().get(j.pos)==j.chunk&&j.chunk.meshRevision()==j.revision&&world.models().revision()==j.modelRevision;}
    public boolean request(World world,ChunkPos p) {
        int trace=dev.jayms.OwnerTrace.begin("mesh.request");try{
        if(closed||capture!=null||queued()>=MAX_JOBS||jobs.containsKey(p)||uploading!=null&&uploading.position.equals(p))return false;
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
        var future=new PublishedFuture<Result>(()->{long then=System.nanoTime();MeshData data=c.snapshot.isEmpty()?null:MeshDataGenerator.generate(c.snapshot);if(bytes(data)>MAX_RESULT_BYTES)throw new CompletionLimit();return new Result(c.pos,c.chunk,c.revision,data,System.nanoTime()-then,c.created);});
        worker.execute(future);
        jobs.put(c.pos,new Job(c.pos,c.chunk,c.revision,c.models,c.created,future));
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
    /** Pure result fencing is exposed for CPU checks; no GL work here. */
    public Result ready(World world) {
        capture(world,System.nanoTime()+250_000L);return readyWithoutCapture(world);
    }
    private Result readyWithoutCapture(World world) {
        var it=jobs.values().iterator();
        while(it.hasNext()) {
            Job j=it.next();
            if(!valid(world,j)){j.future.cancel(true);it.remove();rejected++;continue;}
            if(!j.future.isDone())continue;it.remove();
            try{Result r=j.future.get();if(!valid(world,j)){rejected++;continue;}meshNanos+=r.meshNanos;return r;}
            catch(InterruptedException e){Thread.currentThread().interrupt();return null;}
            catch(CancellationException e){rejected++;}
            catch(ExecutionException e){
                if (!valid(world,j) || e.getCause() instanceof CancellationException) rejected++;
                else fail(world, j.chunk, classify(e.getCause()));
            }
        }
        return null;
    }
    // Finish columns at the eye first. A visible surface cannot replace its LOD
    // tile until the lower chunks in the same column have also finished.
    private void prioritizeNear(World world, float x, float z, long deadline) {
        int cx = Math.floorDiv((int)Math.floor(x),16), cz = Math.floorDiv((int)Math.floor(z),16);
        for (int ring=0; ring<=1; ring++)
            for (int a=-ring; a<=ring; a++) for (int b=-ring; b<=ring; b++) {
                if (Math.max(Math.abs(a),Math.abs(b)) != ring) continue;
                for (var p : world.skyMembers(new ChunkPos(cx+a,0,cz+b))) {
                    if (queued() >= MAX_JOBS || capture != null || System.nanoTime() >= deadline) return;
                    Chunk c = world.dirtyMeshes().get(p);
                    if (c != null && !c.isEmpty() && c.getMesh() == null) request(world,p);
                }
            }
    }

    public void update(World world,float x,float z,FrustumIntersection frustum,int detailBlocks,int passBlocks,long nanosBudget,int bytesBudget) {
        int trace=dev.jayms.OwnerTrace.begin("mesh.update");try{
        long updateStart=System.nanoTime();
        beginFrame();
        long deadline=System.nanoTime()+nanosBudget;
        if(waitingScan==null||!waitingScan.hasNext())waitingScan=waiting.keySet().iterator();
        int maintenance=0;
        while(waitingScan.hasNext()&&maintenance++<32&&System.nanoTime()<deadline){var p=waitingScan.next();Chunk c=world.getLoadedChunks().get(p);if(c==null||!c.dirty()||(c.getMesh()==null&&(Math.abs(p.chunkX()*16+8-x)>passBlocks||Math.abs(p.chunkZ()*16+8-z)>passBlocks)))stopWaiting(p);}
        if(System.nanoTime()>=deadline){totalNanos=System.nanoTime()-updateStart;return;}
        if(uploading!=null&&(world.getLoadedChunks().get(uploading.position)!=uploading.chunk||uploading.chunk.meshRevision()!=uploading.revision||world.models().revision()!=uploadModels)){upload.close();upload=null;uploading=null;rejected++;}
        capture(world,deadline);
        long start=System.nanoTime();
        boolean detailed = dev.jayms.net.Terrain.detailedVersion(world.terrain().version);
        try {
            int limit = detailed ? MAX_JOBS : 1;
            for (int i = 0; i < limit && System.nanoTime() < deadline; i++) {
                if (upload == null) {
                    Result next = readyWithoutCapture(world);
                    if (next == null) break;
                    if (next.data == null) {
                        next.chunk.installMesh(null,null,next.revision);
                        continue;
                    }
                    uploading = next;
                    uploadModels = world.models().revision();
                    upload = new Mesh.Upload(next.data);
                }
                uploadBytes += upload.pump(bytesBudget-(int)uploadBytes,deadline);
                if (!upload.ready()) break;
                uploading.chunk.installMesh(upload.take(),uploading.data,uploading.revision);
                upload = null;
                uploading = null;
                if (uploadBytes >= bytesBudget) break;
            }
        } catch (RuntimeException e) {
            if (upload != null) upload.close();
            if (uploading == null) throw e;
            if (world.getLoadedChunks().get(uploading.position) != uploading.chunk
                    || uploading.chunk.meshRevision() != uploading.revision
                    || world.models().revision() != uploadModels || e instanceof CancellationException)
                rejected++;
            else fail(world, uploading.chunk, Stage.UPLOAD);
            upload = null;
            uploading = null;
        }
        uploadNanos=System.nanoTime()-start;
        if (detailed) prioritizeNear(world,x,z,deadline);
        if(dirtyScan==null||!dirtyScan.hasNext())dirtyScan=world.dirtyMeshes().entrySet().iterator();
        int discovered=0;
        while(dirtyScan.hasNext()&&discovered++<64&&System.nanoTime()<deadline){var e=dirtyScan.next();
            if(world.getLoadedChunks().get(e.getKey())!=e.getValue())continue;
            if(capture!=null&&capture.pos.equals(e.getKey())||jobs.containsKey(e.getKey())||uploading!=null&&uploading.position.equals(e.getKey())||failed(world,e.getValue())){stopWaiting(e.getKey());continue;}
            if(e.getValue().isEmpty()){world.dirtyMeshes().remove(e.getKey(),e.getValue());e.getValue().installMesh(null,null,e.getValue().meshRevision());stopWaiting(e.getKey());continue;}
            if(e.getValue().getMesh()!=null||Math.abs(e.getKey().chunkX()*16+8-x)<=passBlocks&&Math.abs(e.getKey().chunkZ()*16+8-z)<=passBlocks)waitFor(e.getKey());
        }
        // Select one minimum at a time only when slots are free; no full-frame list copy/sort.
        while(capture==null&&queued()<MAX_JOBS&&System.nanoTime()<deadline) {
            ChunkPos best=null;double score=Double.POSITIVE_INFINITY;long now=System.nanoTime();
            if(priorityScan==null||!priorityScan.hasNext())priorityScan=waiting.entrySet().iterator();
            int examined=0;
            while(priorityScan.hasNext()&&examined++<64&&System.nanoTime()<deadline){var e=priorityScan.next();
                ChunkPos p=e.getKey();Chunk c=world.getLoadedChunks().get(p);
                if(c==null||!c.dirty()){stopWaiting(p);continue;}
                if(jobs.containsKey(p)||uploading!=null&&uploading.position.equals(p)||failed(world,c))continue;
                double distance=Math.hypot(p.chunkX()*16+8-x,p.chunkZ()*16+8-z);
                boolean visible=Math.abs(p.chunkX()*16+8-x)<=detailBlocks&&Math.abs(p.chunkZ()*16+8-z)<=detailBlocks&&frustum.testAab(p.chunkX()*16,p.chunkY()*16,p.chunkZ()*16,p.chunkX()*16+16,p.chunkY()*16+16,p.chunkZ()*16+16);
                // Age eventually outranks visibility/distance, including background jobs.
                double candidate=distance+(visible?0:256)+(c.getMesh()==null?-128:0)-(now-e.getValue())/1e9*64;
                if(candidate<score){score=candidate;best=p;}
            }
            if(System.nanoTime()>=deadline||best==null||!request(world,best))break;
        }
        totalNanos=System.nanoTime()-updateStart;

        }finally{dev.jayms.OwnerTrace.end(trace,0);}
    }
    @Override public void close(){closed=true;capture=null;for(var j:jobs.values())j.future.cancel(true);jobs.clear();waiting.clear();waitingAges.clear();waitingScan=null;dirtyScan=null;priorityScan=null;worker.shutdownNow();if(upload!=null)upload.close();upload=null;uploading=null;}
}
