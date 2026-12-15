package dev.jayms;

import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DistantStreamingTest {
    @Test void cancellationKeepsScratchAndOutputReservedUntilCallableExits() throws Exception {
        var queue=new TerrainBuildQueue();
        var entered=new CountDownLatch(1);
        var exit=new CountDownLatch(1);
        var slow=queue.reserve(1,()->{
            entered.countDown();
            while(exit.getCount()!=0) {
                try { exit.await(); }
                catch(InterruptedException ignored) { /* worker still owns its arrays */ }
            }
            return DistantTerrainMesher.cover(BrickHierarchyTest.flat(),new Tile(0,0,1024));
        });
        var thread=new Thread(slow);
        thread.start();
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            var waiting=new ArrayList<TerrainBuildQueue.Job>();
            for(int i=1;i<DistantTerrainRenderer.MAX_PENDING;i++) waiting.add(queue.reserve(1,()->null));
            slow.discard();
            assertTrue(slow.isDone());
            assertNull(queue.reserve(2,()->null));
            assertEquals(TerrainBuildQueue.WORKER,queue.usage().scratch());
            waiting.forEach(TerrainBuildQueue.Job::discard);
            assertEquals(TerrainBuildQueue.RESULT,queue.usage().reserved());
        } finally {
            exit.countDown();
            thread.join(5000);
        }
        assertFalse(thread.isAlive());
        assertEquals(0,queue.usage().ready()+queue.usage().reserved()+queue.usage().scratch());
        assertTrue(queue.usage().peak()<=TerrainBuildQueue.LIMIT);
    }

    @Test void completedSiblingAndFailureReleaseTheirPayloadsOnce() throws Exception {
        var queue=new TerrainBuildQueue();
        var first=queue.reserve(7,()->DistantTerrainMesher.cover(BrickHierarchyTest.flat(),new Tile(-1024,0,1024)));
        var second=queue.reserve(7,()->{throw new DistantTerrainMesher.Oversize();});
        first.run();
        second.run();
        assertInstanceOf(DistantTerrainMesher.Oversize.class,assertThrows(ExecutionException.class,second::get).getCause());
        assertEquals(DetailedMeshScheduler.bytes(first.get().data()),queue.usage().ready());
        assertEquals(2*TerrainBuildQueue.RESULT,queue.usage().ready()+queue.usage().reserved());
        first.discard();
        first.discard();
        second.discard();
        assertEquals(0,queue.usage().ready()+queue.usage().reserved());
    }

    @Test void excessiveQuadIsRefusedBeforeGrowingBuilder() {
        var b=new DistantTerrainMesher.Builder(true);
        int faces=(int)(TerrainBuildQueue.RESULT/216);
        for(int i=0;i<faces;i++) b.face(Face.TOP,0,0,0,1,1,1,Blocks.GRASS);
        assertThrows(DistantTerrainMesher.Oversize.class,()->b.face(Face.TOP,0,0,0,1,1,1,Blocks.GRASS));
        assertEquals(faces*216L,DetailedMeshScheduler.bytes(b.finish()));
    }

    @Test void motionAndAgeBreakTiesWithoutDisplacingCameraOnLongBuilds() {
        var p=new DistantTerrainPlan(0,0,1,1080,false,60);
        var east=new Tile(256,0,64);
        var west=new Tile(-320,0,64);
        assertTrue(p.priority(east,6,0,0,0)>p.priority(east,2,0,0,0));
        assertTrue(p.priority(east,6,96,0,0)>p.priority(west,6,96,0,0));
        assertTrue(p.priority(east,6,-96,0,0)<p.priority(west,6,-96,0,0));
        assertTrue(p.priority(east,6,0,0,120)>p.priority(west,6,0,0,0));
        assertTrue(p.priority(new Tile(0,0,32),0,0,0,0)>p.priority(west,256,0,0,100000));
        assertEquals(96,DistantTerrainRenderer.lead(160));
    }

    @Test void provisionalRootsCoverDisjointJumpsWithSkirtsAndNoCasters() {
        var terrain=BrickHierarchyTest.flat();
        for(int x:new int[]{16,-8192,8192}) {
            var p=new DistantTerrainPlan(x,0);
            var ready=new HashSet<Tile>();
            long payload=0;
            for (var root:p.roots()) {
                var cover=DistantTerrainMesher.cover(terrain,root.tile());
                assertEquals(0,cover.ranges().casters());
                assertEquals(80*6,cover.ranges().all());
                float[] v=cover.data().vertices();
                int top=0,low=0;
                for(int i=0;i<v.length;i+=9) {
                    if(v[i+4]==1)top++;
                    if(v[i+1]==Terrain.MIN_Y)low++;
                }
                assertEquals(16*4,top);
                assertEquals(64*2,low);
                payload+=DetailedMeshScheduler.bytes(cover.data());
                ready.add(root.tile());
            }
            assertTrue(payload<=25L*80*168);
            assertEquals(ready,new HashSet<>(p.select(ready)));
        }
    }

    @Test void oversizeSiblingKeepsParentAndOtherFamiliesProgress() {
        var cache=new DistantTerrainCache(64);
        var plan=new DistantTerrainPlan(0,0);
        var denied=new Tile(0,0,16);
        cache.block(denied);
        cache.replan(plan,0,0,64);
        assertTrue(cache.admitted(new Tile(0,0,32)));
        assertFalse(cache.admitted(new Tile(16,0,16)));
        assertTrue(cache.admitted(new Tile(-16,0,16)));
        cache.invalidate(denied::equals);
        cache.replan(plan,0,0,64);
        assertTrue(cache.admitted(denied));
    }

    @Test void editInvalidatesOnlyAffectedHeightErrorsAndLocalLighting() throws Exception {
        try (var world=new World(748291)) {
            var plan=new DistantTerrainPlan(0,0);
            var measurements=new TerrainMeasurements();
            var local=new Tile(-128,0,128);
            var far=new Tile(512,0,128);
            measurements.measure(plan,local,5);
            measurements.measure(plan,far,8);
            var old=world.editsSnapshot();
            long lighting=world.localRevision(-48,47,-48,47);
            world.setBlock(-1,80,0,Blocks.LED);
            var dirty=DistantTerrainMesher.changedTiles(world.terrain(),old,world.editsSnapshot());
            measurements.invalidate(dirty);
            assertTrue(Double.isNaN(measurements.error(local)));
            assertEquals(8,measurements.error(far));
            assertTrue(dirty.contains(new Tile(-1024,0,1024)));
            assertNotEquals(lighting,world.localRevision(-48,47,-48,47));
            assertEquals(0,world.localRevision(512,560,0,48));
        }
    }
}
