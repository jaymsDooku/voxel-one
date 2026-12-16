package dev.jayms.render;

import dev.jayms.*;
import dev.jayms.net.*;
import dev.jayms.net.model.*;

import java.util.*;
import java.util.concurrent.*;

/**
 * One worker, coalesced edits, immutable octree snapshots; no GL or shared terrain cache on worker.
 */
public final class WorldLighting implements AutoCloseable {
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "voxel-lighting");
                        t.setDaemon(true);
                        return t;
                    });
    private Future<LightVolume> pending;
    public long submitted,completed,rejected,captureRestarts;
    public record WorkerTiming(long id,long wallNanos,long cpuNanos) {}
    private final java.util.concurrent.atomic.AtomicReference<WorkerTiming> finishedWorkerTiming=new java.util.concurrent.atomic.AtomicReference<>(new WorkerTiming(0,0,0));
    public boolean bakeDone(){return pending!=null&&pending.isDone();}
    public WorkerTiming workerTiming(){return finishedWorkerTiming.get();}
    public long pendingAgeNanos(){return submittedCapture==null?0:System.nanoTime()-submittedCapture.created;}

    private int centerX = Integer.MIN_VALUE, centerZ;
    private long revision = -1, submittedRevision;
    private int submittedX, submittedZ;
    private float ambient = -1, submittedAmbient;
    private boolean separateSky,submittedSeparateSky;
    private Object skyKey,submittedSkyKey;
    private World acceptedWorld,submittedWorld;

    private Capture capture,submittedCapture,acceptedCapture;
    private long acceptedModels=-1,submittedModels;
    static final class Capture {
        final long created=System.nanoTime();
        final World world;final int x,y,z;final long stamp,modelsRevision;
        final ModelLibrary models;final Object terrainGrid;
        final long[] geometry=new long[36];final boolean[] ceilings=new boolean[36];
        SparseVoxelOctree[] chunks=new SparseVoxelOctree[288];
        SparseVoxelOctree[][] overrides=new SparseVoxelOctree[288][];
        int capturedCells,editing;
        int index;Iterator<World.EditedCell> cells=Collections.emptyIterator();
        Capture(World world,int x,int z) {
            this.world=world;this.y=world.lightingBase();this.x=x;this.z=z;terrainGrid=world.terrain().stressGrid();
            stamp=stamp(world,x,z);modelsRevision=world.models().revision();models=world.models().copy();
            for(int i=0;i<36;i++){int a=Math.floorDiv(x-48,16)+i%6,b=Math.floorDiv(z-48,16)+i/6;geometry[i]=world.geometryRevision(a,b);ceilings[i]=world.requiresSkyCeiling(a,b);}
        }
        static long stamp(World w,int x,int z){return w.localRevision(x-48,x+47,z-48,z+47);}
        boolean valid(World w,int x,int z){
            if(world!=w||y!=w.lightingBase()||w.isClosed()||terrainGrid!=w.terrain().stressGrid()||this.x!=x||this.z!=z||modelsRevision!=w.models().revision()||stamp!=stamp(w,x,z))return false;
            for(int i=0;i<36;i++)if(geometry[i]!=w.geometryRevision(Math.floorDiv(x-48,16)+i%6,Math.floorDiv(z-48,16)+i/6))return false;
            return true;
        }
        int slot(int px,int py,int pz){return (px-x+48)/16+6*((py-y)/16+8*((pz-z+48)/16));}
        SparseVoxelOctree overrideAt(int px,int py,int pz){
            if(px<x-48||px>x+47||py<y||py>=y+128||pz<z-48||pz>z+47)return null;
            var cells=overrides[slot(px,py,pz)];return cells==null?null:cells[Math.floorMod(px,16)+16*(Math.floorMod(py,16)+16*Math.floorMod(pz,16))];
        }
        void releasePayload(){chunks=null;overrides=null;}
        boolean pump(long deadline) {
        int trace=dev.jayms.OwnerTrace.begin("gi.capture");try{
            int steps=0;
            while(System.nanoTime()<deadline&&steps++<1024) {
                if(cells.hasNext()){
                    var c=cells.next();if(overrides[editing]==null)overrides[editing]=new SparseVoxelOctree[4096];
                    overrides[editing][Math.floorMod(c.x(),16)+16*(Math.floorMod(c.y(),16)+16*Math.floorMod(c.z(),16))]=c.voxels();capturedCells++;continue;
                }
                if(index==288)return true;
                int i=index++,cx=Math.floorDiv(x-48,16)+i%6,cy=y/16+i/6%8,cz=Math.floorDiv(z-48,16)+i/48;
                var p=new ChunkPos(cx,cy,cz);var chunk=world.getLoadedChunks().get(p);
                if(chunk!=null)chunks[i]=chunk.snapshot();else{editing=i;cells=world.editedCellsInChunk(p).iterator();}
            }
            return index==288&&!cells.hasNext();

        }finally{dev.jayms.OwnerTrace.end(trace,index);}
    }
    }

    static float skyVisibility(WorldSkyVisibility sky,boolean[] ceilings,int cx,int cz,float x,float y,float z){
        int a=Math.floorDiv((int)Math.floor(x),16)-Math.floorDiv(cx-48,16),b=Math.floorDiv((int)Math.floor(z),16)-Math.floorDiv(cz-48,16);
        return sky==null||a<0||a>=6||b<0||b>=6||!ceilings[a+6*b]?1:sky.sampleKnown(x,y,z,1);
    }
    Capture acceptedFence(){return acceptedCapture;}
    /** A renderer-discarded payload must be regenerated even if the player returns to the same focus. */
    public void invalidateAccepted(){acceptedCapture=null;acceptedWorld=null;revision=-1;}

    public LightVolume update(World world, float px, float pz) {
        return update(world, px, pz, 1);
    }

    public LightVolume update(World world, float px, float pz, float skyStrength) {return update(world,px,pz,skyStrength,false);}
    public LightVolume update(World world,float px,float pz,float skyStrength,boolean dynamicSky) {return update(world,px,pz,skyStrength,dynamicSky,null);}
    public LightVolume update(World world,float px,float pz,float skyStrength,boolean dynamicSky,WorldSkyVisibility globalSky) {return update(world,px,pz,skyStrength,dynamicSky,globalSky,globalSky);}
    public LightVolume update(World world,float px,float pz,float skyStrength,boolean dynamicSky,WorldSkyVisibility globalSky,Object globalSkyKey) {
        return update(world,px,pz,skyStrength,dynamicSky,globalSky,globalSkyKey,System.nanoTime()+FrameBudget.STREAMING_CPU_NANOS);
    }
    public LightVolume update(World world,float px,float pz,float skyStrength,boolean dynamicSky,WorldSkyVisibility globalSky,Object globalSkyKey,long deadline) {
        return update(world,px,pz,skyStrength,dynamicSky,globalSky,globalSkyKey,deadline,true);
    }
    public LightVolume update(World world,float px,float pz,float skyStrength,boolean dynamicSky,WorldSkyVisibility globalSky,Object globalSkyKey,long deadline,boolean allowPrepare) {
        return updateInternal(world,px,pz,px,pz,skyStrength,dynamicSky,globalSky,globalSkyKey,globalSkyKey,deadline,allowPrepare,false,true);
    }
    public LightVolume updatePredicted(World world,float px,float pz,float actualX,float actualZ,float skyStrength,boolean dynamicSky,SkyVisibilityScheduler.Prepared prepared,long deadline,boolean allowPrepare){
        return updatePredicted(world,px,pz,actualX,actualZ,skyStrength,dynamicSky,prepared,deadline,allowPrepare,true);
    }
    public LightVolume updatePredicted(World world,float px,float pz,float actualX,float actualZ,float skyStrength,boolean dynamicSky,SkyVisibilityScheduler.Prepared prepared,long deadline,boolean allowPrepare,boolean collect){
        if(capture!=null&&capture.valid(world,capture.x,capture.z)&&Math.abs(actualX-capture.x)<=80&&Math.abs(actualZ-capture.z)<=80){px=capture.x;pz=capture.z;}
        Object key=SkyVisibilityScheduler.ceilingKey(prepared,world,px,pz);
        Object completionKey=pending==null?key:SkyVisibilityScheduler.ceilingKey(prepared,world,submittedX,submittedZ);
        return updateInternal(world,px,pz,actualX,actualZ,skyStrength,dynamicSky,prepared==null?null:prepared.data,key,completionKey,deadline,allowPrepare,true,collect);
    }
    private LightVolume updateInternal(World world, float px, float pz, float actualX, float actualZ,
                                       float skyStrength, boolean dynamicSky, WorldSkyVisibility globalSky,
                                       Object globalSkyKey, Object completionKey, long deadline,
                                       boolean allowPrepare, boolean predicted, boolean collect) {
        int trace = OwnerTrace.begin("gi.update");
        try {
            if (world.isClosed() || System.nanoTime() >= deadline) return null;
            int cx = Math.floorDiv((int) Math.floor(px), 16) * 16;
            int cz = Math.floorDiv((int) Math.floor(pz), 16) * 16;
            if (collect && bakeDone()) {
                boolean inFocus = predicted
                        ? Math.abs(actualX - submittedX) <= 80 && Math.abs(actualZ - submittedZ) <= 80
                        : submittedX == cx && submittedZ == cz;
                LightVolume result = collectBake(world, inFocus, skyStrength, dynamicSky, completionKey);
                // Let the caller occupy the GPU slot before considering another capture.
                if (result != null) return result;
            }
            if (allowPrepare && pending == null && needsBake(world, cx, cz, skyStrength, dynamicSky, globalSkyKey)) {
                Capture prepared = prepareCapture(world, cx, cz, deadline);
                if (prepared != null) submitBake(prepared, skyStrength, dynamicSky, globalSky, globalSkyKey);
            }
            return null;
        } finally {
            OwnerTrace.end(trace, 0);
        }
    }

    private LightVolume collectBake(World world, boolean inFocus, float skyStrength,
                                    boolean dynamicSky, Object completionKey) {
        try {
            LightVolume baked = pending.get();
            if (!submittedCapture.valid(world, submittedX, submittedZ)
                    || submittedModels != world.models().revision() || submittedWorld != world
                    || submittedRevision != Capture.stamp(world, submittedX, submittedZ)
                    || !inFocus || submittedAmbient != skyStrength || submittedSeparateSky != dynamicSky
                    || !Objects.equals(submittedSkyKey, completionKey)) {
                rejected++;
                return null;
            }
            completed++;
            revision = submittedRevision;
            acceptedModels = submittedModels;
            acceptedCapture = submittedCapture;
            ambient = submittedAmbient;
            separateSky = submittedSeparateSky;
            skyKey = submittedSkyKey;
            acceptedWorld = world;
            centerX = submittedX;
            centerZ = submittedZ;
            return baked;
        } catch (Exception e) {
            throw new IllegalStateException("Voxel lighting failed", e);
        } finally {
            pending = null;
            submittedCapture.releasePayload();
            submittedCapture = null;
        }
    }

    private boolean needsBake(World world, int cx, int cz, float skyStrength, boolean dynamicSky, Object key) {
        return acceptedCapture == null || !acceptedCapture.valid(world, cx, cz)
                || acceptedModels != world.models().revision() || acceptedWorld != world
                || cx != centerX || cz != centerZ || revision != Capture.stamp(world, cx, cz)
                || ambient != skyStrength || separateSky != dynamicSky || !Objects.equals(skyKey, key);
    }

    private Capture prepareCapture(World world, int cx, int cz, long deadline) {
        if (capture == null || !capture.valid(world, cx, cz)) {
            if (capture != null) captureRestarts++;
            capture = new Capture(world, cx, cz);
        }
        if (!capture.pump(deadline)) return null;
        Capture prepared = capture;
        capture = null;
        return prepared.valid(world, cx, cz) ? prepared : null;
    }

    private void submitBake(Capture prepared, float skyStrength, boolean dynamicSky,
                            WorldSkyVisibility globalSky, Object globalSkyKey) {
        World world = prepared.world;
        int cx = prepared.x, cz = prepared.z;
        submittedCapture = prepared;
        submitted++;
        submittedSkyKey = globalSkyKey;
        submittedWorld = world;
        submittedAmbient = skyStrength;
        submittedSeparateSky = dynamicSky;
        submittedX = cx;
        submittedZ = cz;
        submittedRevision = prepared.stamp;
        submittedModels = prepared.modelsRevision;
        int baseY=prepared.y;
        var chunks=prepared.chunks;
        var overrides=prepared.overrides;var ceilings=prepared.ceilings;
        var timing=finishedWorkerTiming;long workerTicket=submitted;
        long seed = world.terrain().seed;
        int generatorVersion = world.terrain().version;
        var stressGrid = world.terrain().stressGrid();
        ModelLibrary models = prepared.models;
        var task =
                new dev.jayms.PublishedFuture<LightVolume>(
                        () -> {
                            long started=System.nanoTime();var bean=java.lang.management.ManagementFactory.getThreadMXBean();long cpu=bean.isCurrentThreadCpuTimeSupported()?bean.getCurrentThreadCpuTime():-1;
                            var terrain = new Terrain(seed, generatorVersion);
                            terrain.stressGrid(stressGrid);
                            WorldVoxels fallback = new WorldVoxels(terrain);

                            var bakedField=LightVolume.bake(
                                    cx - 48,
                                    baseY,
                                    cz - 48,
                                    96,
                                    128,
                                    96,
                                    skyStrength,
                                    new LightVolume.Sampler() {
                                        public float skyVisibility(float x,float y,float z){return WorldLighting.skyVisibility(globalSky,ceilings,cx,cz,x,y,z);}
                                        private final Map<Integer, SparseVoxelOctree> geometry =
                                                new HashMap<>();

                                        private SparseVoxelOctree cell(int x, int y, int z) {
                                            int slot=(x-cx+48)/16+6*((y-baseY)/16+8*((z-cz+48)/16));
                                            var octree=chunks[slot];var cells=overrides[slot];
                                            var override=cells==null?null:cells[Math.floorMod(x,16)+16*(Math.floorMod(y,16)+16*Math.floorMod(z,16))];
                                            return octree == null
                                                    ? override==null?fallback.cell(x,y,z):override
                                                    : octree.region(
                                                            Math.floorMod(x, 16) * 16,
                                                            Math.floorMod(y, 16) * 16,
                                                            Math.floorMod(z, 16) * 16,
                                                            16);
                                        }

                                        public int value(int x, int y, int z) {
                                            int slot=(x-cx+48)/16+6*((y-baseY)/16+8*((z-cz+48)/16));
                                            var root=chunks[slot];var cells=overrides[slot];var override=cells==null?null:cells[Math.floorMod(x,16)+16*(Math.floorMod(y,16)+16*Math.floorMod(z,16))];
                                            int value=root!=null?root.uniform(Math.floorMod(x,16)*16,Math.floorMod(y,16)*16,Math.floorMod(z,16)*16,16):override!=null?override.uniform(0,0,0,16):WorldVoxels.encode(terrain.block(x,y,z));
                                            return WorldVoxels.decode(value) == Blocks.PARTIAL || Blocks.isModel(WorldVoxels.decode(value))
                                                    ? -1
                                                    : value;
                                        }

                                        public SparseVoxelOctree detail(int x, int y, int z) {
                                            var tree = cell(x, y, z);
                                            int type =
                                                    WorldVoxels.decode(
                                                            tree.uniform(0, 0, 0, 16));
                                            if (!Blocks.isModel(type)) return tree;
                                            return geometry.computeIfAbsent(
                                                    type, id -> modelGeometry(models.get(id)));
                                        }
                                    },dynamicSky);
                            long endCpu=bean.isCurrentThreadCpuTimeSupported()?bean.getCurrentThreadCpuTime():-1;timing.set(new WorkerTiming(workerTicket,System.nanoTime()-started,cpu<0||endCpu<0?-1:endCpu-cpu));return bakedField;
                        });
        pending = task;
        worker.execute(task);
    }

    /**
     * Model colours are opaque ARGB, not encoded block IDs. Preserve their actual 8/16/32 geometry.
     */
    public static SparseVoxelOctree modelGeometry(ModelLibrary.Entry entry) {
        var model = entry == null ? null : entry.definition().voxels();
        var tree = new SparseVoxelOctree(model == null ? 16 : model.size());
        if (model == null) tree.fill(0, 0, 0, 16, 16, 16, WorldVoxels.encode(Blocks.STONE));
        else
            for (var leaf : model.leaves())
                tree.fill(
                        leaf.x(),
                        leaf.y(),
                        leaf.z(),
                        leaf.x() + leaf.side(),
                        leaf.y() + leaf.side(),
                        leaf.z() + leaf.side(),
                        WorldVoxels.encode(Blocks.STONE));
        return tree;
    }

    @Override
    public void close() {
        if(pending!=null){pending.cancel(true);pending=null;}
        capture=submittedCapture=acceptedCapture=null;skyKey=null;submittedSkyKey=null;acceptedWorld=null;submittedWorld=null;
        worker.shutdownNow();
        try{if(!worker.awaitTermination(3,TimeUnit.SECONDS))throw new IllegalStateException("Lighting worker did not stop");}
        catch(InterruptedException e){Thread.currentThread().interrupt();}
    }
}
