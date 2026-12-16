package dev.jayms;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import dev.jayms.net.Terrain;
import dev.jayms.net.model.ModelLibrary;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DetailedMeshSchedulerTest {
    private static World scene(){var w=new World();var c=new Chunk();c.setBlock(15,0,0,Blocks.BRICKS);w.addChunk(new ChunkPos(0,0,0),c);return w;}
    private static DetailedMeshScheduler.Result await(DetailedMeshScheduler scheduler,World w)throws Exception {
        long end=System.nanoTime()+5_000_000_000L;
        while(System.nanoTime()<end){var result=scheduler.ready(w);if(result!=null)return result;Thread.sleep(2);}
        fail("Mesh worker did not finish");return null;
    }
    @Test void negativeEyeColumnPrecedesItsNeighbors() throws Exception {
        try (var world = new World(1, new ModelLibrary(), Terrain.DETAIL_VERSION);
             var scheduler = new DetailedMeshScheduler()) {
            ChunkPos eye = new ChunkPos(-1, 0, -1);
            for (var pos : java.util.List.of(new ChunkPos(-2, 0, -2), new ChunkPos(0, 0, 0), eye)) {
                Chunk chunk = new Chunk();
                chunk.setBlock(1, 1, 1, Blocks.STONE);
                world.addChunk(pos, chunk);
            }

            // Exclude all columns from ordinary distance-based discovery.
            scheduler.update(world, -0.5f, -0.5f, new org.joml.FrustumIntersection(),
                    0, 0, 1_000_000_000L, 8192);
            assertEquals(eye, await(scheduler, world).position());
        }
    }

    @Test void snapshotPreservesSurfaceAndClosedLoadedBorder()throws Exception {
        try(var w=scene()){
            var n=new Chunk();n.setBlock(0,0,0,Blocks.STONE);w.addChunk(new ChunkPos(1,0,0),n);
            var c=w.getLoadedChunks().get(new ChunkPos(0,0,0));
            w.apply(new Protocol.Edit(15,0,1,Blocks.LED,1,1,0,0).withColor(0xff2040));
            var snapshot=new ChunkSnapshot(w,new ChunkPos(0,0,0),c);
            var expected=MeshDataGenerator.generate(c);var actual=MeshDataGenerator.generate(snapshot);
            assertArrayEquals(expected.vertices(),actual.vertices());assertArrayEquals(expected.indices(),actual.indices());assertArrayEquals(expected.surface(),actual.surface());
            n.setBlock(0,0,0,0);assertEquals(Blocks.STONE,snapshot.neighbor(16,0,0));
        }
    }
    @Test void editAndUnloadFenceResults()throws Exception {
        try(var w=scene();var s=new DetailedMeshScheduler()){
            var p=new ChunkPos(0,0,0);assertTrue(s.request(w,p));w.apply(new Protocol.Edit(15,0,0,0));
            assertNull(s.ready(w));assertEquals(1,s.rejected);
            assertTrue(s.request(w,p));var latest=await(s,w);assertNull(latest.data());
            w.apply(new Protocol.Edit(15,0,0,Blocks.BRICKS));assertTrue(s.request(w,p));w.unloadChunk(p);
            assertNull(s.ready(w));assertEquals(2,s.rejected);
        }
    }
    @Test void boundedJobsAndNeighborInvalidation()throws Exception {
        try(var w=scene();var s=new DetailedMeshScheduler()){
            var p=new ChunkPos(0,0,0);long rev=w.getLoadedChunks().get(p).meshRevision();
            assertTrue(s.request(w,p));var adjacent=new Chunk();w.addChunk(new ChunkPos(1,0,0),adjacent);
            assertTrue(w.getLoadedChunks().get(p).meshRevision()>rev);assertNull(s.ready(w));
            for(int i=0;i<10;i++){var pos=new ChunkPos(i,1,0);var c=new Chunk();c.setBlock(0,0,0,Blocks.STONE);w.addChunk(pos,c);s.request(w,pos);assertTrue(s.queued()<=DetailedMeshScheduler.MAX_JOBS);}
            assertEquals(DetailedMeshScheduler.MAX_JOBS,s.queued());
        }
    }
    @Test void independentlySwappedOpaqueBordersRemainClosed()throws Exception {
        try(var w=scene()){
            var p=new ChunkPos(0,0,0);var n=new Chunk();n.setBlock(0,0,0,Blocks.STONE);w.addChunk(new ChunkPos(1,0,0),n);
            var c=w.getLoadedChunks().get(p);var before=MeshDataGenerator.generate(new ChunkSnapshot(w,p,c,true));
            assertEquals(36,before.indices().length,"Hidden opaque boundary face closes the mesh");
            w.apply(new Protocol.Edit(16,0,0,0));var after=MeshDataGenerator.generate(new ChunkSnapshot(w,p,c,true));
            assertArrayEquals(before.vertices(),after.vertices(),"Neighbor removal cannot expose a stale border hole");
            w.apply(new Protocol.Edit(16,0,0,Blocks.WATER));
            assertEquals(new ChunkSnapshot(w,p,c).neighbor(16,0,0),new ChunkSnapshot(w,p,c,true).neighbor(16,0,0),"Water visibility is unchanged");
        }
    }
    @Test void incrementalColumnsTrackEditsUnloadAndDistance()throws Exception {
        try(var w=new World()){
            var p=new ChunkPos(0,4,0);var c=new Chunk();w.addChunk(p,c);
            var first=w.renderedColumns(8.2f,8.2f,112);assertTrue(first.contains(new ChunkPos(0,0,0)));
            assertSame(first,w.renderedColumns(8.3f,8.3f,112),"Unchanged visual mask is reused");
            w.apply(new Protocol.Edit(1,65,1,Blocks.BRICKS));assertFalse(w.renderedColumns().contains(new ChunkPos(0,0,0)),"Parent stays until a nonempty mesh exists");
            assertTrue(w.dirtyMeshes().containsKey(p));w.apply(new Protocol.Edit(1,65,1,0));assertTrue(w.renderedColumns().contains(new ChunkPos(0,0,0)));
            assertFalse(w.renderedColumns(1000,1000,16).contains(new ChunkPos(0,0,0)));w.unloadChunk(p);
            assertTrue(w.renderedColumns().isEmpty());assertTrue(w.dirtyMeshes().isEmpty());
        }
    }
    @Test void partialHintsAndDeferredBorderCaptureStayExact()throws Exception {
        try(var world=new World();var scheduler=new DetailedMeshScheduler()) {
            var p=new ChunkPos(0,4,0);var c=new Chunk();world.addChunk(p,c);
            assertFalse(c.hasFractional());world.apply(new Protocol.Edit(15,64,0,Blocks.LED,4,15,0,0).withColor(0x123456));assertTrue(c.hasFractional());
            assertTrue(scheduler.request(world,p));var result=await(scheduler,world);
            var reference=MeshDataGenerator.generate(new ChunkSnapshot(world,p,c,true));
            assertArrayEquals(reference.vertices(),result.data().vertices());assertArrayEquals(reference.indices(),result.data().indices());
            world.apply(new Protocol.Edit(15,64,0,Blocks.STONE));assertFalse(c.hasFractional());
            assertTrue(scheduler.request(world,p));world.apply(new Protocol.Edit(15,64,0,0));assertNull(scheduler.ready(world));
        }
    }
    @org.junit.jupiter.api.Test void expiredBudgetDoesNotWalkTheDirtyWorldAndResumedScansFinish() throws Exception {
        try(var world=new World(42);var scheduler=new DetailedMeshScheduler()){
            for(int i=0;i<2048;i++)world.addChunk(new ChunkPos(i,7,0),new Chunk());
            int initial=world.dirtyMeshes().size();
            var frustum=new org.joml.FrustumIntersection(new org.joml.Matrix4f());
            scheduler.update(world,0,0,frustum,0,0,0,4096);
            org.junit.jupiter.api.Assertions.assertEquals(initial,world.dirtyMeshes().size());
            for(int frame=0;frame<200&&!world.dirtyMeshes().isEmpty();frame++)scheduler.update(world,0,0,frustum,0,0,1_000_000,4096);
            org.junit.jupiter.api.Assertions.assertTrue(world.dirtyMeshes().isEmpty(),"Resumed scans eventually retire every empty chunk without a full collection sweep");
        }
    }

    private static ChunkPos adjacent(ChunkPos p,Face f) {
        return new ChunkPos(p.chunkX()+f.dx(),p.chunkY()+f.dy(),p.chunkZ()+f.dz());
    }

    @Test void fractionalCaptureChargesOnlyUnloadedFaces() throws Exception {
        try (var world=new World()) {
            var p=new ChunkPos(0,4,0);
            var c=new Chunk();
            world.addChunk(p,c);
            world.apply(new Protocol.Edit(15,68,4,Blocks.STONE,1,1,0,0));
            world.apply(new Protocol.Edit(16,68,4,Blocks.LED,1,0,0,0).withColor(0x123456));
            var faces=Face.values();
            for (int loaded=0;loaded<=faces.length;loaded++) {
                var snapshot=ChunkSnapshot.begin(world,p,c,false);
                int remaining=(faces.length-loaded)*256;
                assertEquals(remaining==0,snapshot.complete());
                if (remaining!=0) {
                    assertFalse(snapshot.pump(world,p,0,remaining),"Deadline");
                    assertFalse(snapshot.pump(world,p,Long.MAX_VALUE,remaining-1),"Cell budget");
                    assertTrue(snapshot.pump(world,p,Long.MAX_VALUE,1));
                }
                assertEquals(Blocks.LED,snapshot.material(256,64,64));
                assertEquals(world.value(256,68*16,64),snapshot.value(256,64,64));
                assertEquals(0,snapshot.material(256,64,79));
                if (loaded<faces.length) world.addChunk(adjacent(p,faces[loaded]),new Chunk());
            }
        }
    }

    @Test void negativeCornerAndInteriorInvalidateOnlyDependentFaces() throws Exception {
        try (var world=new World()) {
            var p=new ChunkPos(-1,-1,-1);
            world.addChunk(p,new Chunk());
            for (var face:Face.values()) world.addChunk(adjacent(p,face),new Chunk());
            for (int x:new int[]{-16,-8,-1}) for (int y:new int[]{-16,-8,-1}) for (int z:new int[]{-16,-8,-1}) {
                for (var c:world.getLoadedChunks().values()) c.installMesh(null,null,c.meshRevision());
                world.apply(new Protocol.Edit(x,y,z,Blocks.STONE,1,0,0,0));
                assertTrue(world.getLoadedChunks().get(p).dirty());
                for (var face:Face.values()) {
                    boolean touched=ChunkPos.fromBlock(x+face.dx(),y+face.dy(),z+face.dz()).equals(adjacent(p,face));
                    assertEquals(touched,world.getLoadedChunks().get(adjacent(p,face)).dirty(),face.name());
                }
            }
        }
    }

    @Test void residentSnapshotSurvivesInteriorNeighborEditsButNotSeamOrReplacement() throws Exception {
        try (var w=scene(); var s=new DetailedMeshScheduler()) {
            var p=new ChunkPos(0,0,0);
            var right=new ChunkPos(1,0,0);
            w.addChunk(right,new Chunk());
            assertTrue(s.request(w,p));
            w.apply(new Protocol.Edit(17,2,2,Blocks.LED));
            assertEquals(p,await(s,w).position());
            assertTrue(s.request(w,p));
            w.apply(new Protocol.Edit(16,2,2,Blocks.STONE));
            assertNull(s.ready(w));
            assertTrue(s.request(w,p));
            w.unloadChunk(right);
            assertNull(s.ready(w));
            assertTrue(s.request(w,p));
            w.apply(new Protocol.Edit(16,2,2,0));
            assertNull(s.ready(w),"Unloaded fractional fallback depends on adjacent edits too");
            assertTrue(s.request(w,p));
            w.addChunk(right,new Chunk());
            assertNull(s.ready(w));
            assertEquals(4,s.rejected);
        }
    }

    @Test void rapidUndoAndReloadDoNotStarveUnrelatedQueuedChunks() throws Exception {
        try (var w=new World();var s=new DetailedMeshScheduler()) {
            var p=new ChunkPos(0,4,0);
            var red=new Protocol.Edit(6,68,4,Blocks.LED).withColor(0xff0000);
            w.addChunk(p,new Chunk());
            w.apply(red);
            assertTrue(s.request(w,p));
            for (int i=1;i<DetailedMeshScheduler.MAX_JOBS;i++) {
                var other=new ChunkPos(i*2,4,0);
                var chunk=new Chunk();
                chunk.setBlock(1,1,1,Blocks.STONE);
                w.addChunk(other,chunk);
                assertTrue(s.request(w,other));
            }
            w.apply(red.withColor(0x0000ff));
            w.apply(red);
            for (int i=1;i<DetailedMeshScheduler.MAX_JOBS;i++)
                assertEquals(new ChunkPos(i*2,4,0),await(s,w).position());
            assertTrue(s.request(w,p));
            w.unloadChunk(p);
            var current=new Chunk();
            w.addChunk(p,current);
            assertNull(s.ready(w));
            assertEquals(2,s.rejected);
            assertTrue(s.request(w,p));
            var latest=await(s,w);
            assertSame(current,latest.chunk());
            assertEquals(current.meshRevision(),latest.revision());
            assertArrayEquals(MeshDataGenerator.generate(current).surface(),latest.data().surface());
            assertEquals(0,s.queued());
        }
    }
}
