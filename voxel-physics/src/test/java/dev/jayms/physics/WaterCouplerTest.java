package dev.jayms.physics;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.ChunkPos;
import dev.jayms.physics.WaterCoupler.Origin;
import java.util.HashSet;
import java.util.Locale;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class WaterCouplerTest {
    private static final float DT=PhysicsClock.DT;

    @Test void floodCloseDrainAndMoveHullEveryTick() throws Exception {
        try (var scene=new PhysicsScene()) {
            var water=scene.water;
            float start=scene.boat.position.y;
            double initial=water.totals().basin(), peak=0, end=0, worst=0;
            for(int tick=0;tick<2400;tick++) {
                if (tick==120 || tick==720 || tick==1440) water.open=true;
                if (tick==600 || tick==1320) water.open=false;
                if (tick==720) scene.toggleChannel();
                if (tick>=1440 && tick%40==0) {
                    water.open=!water.open;
                    if (tick%80==0) scene.toggleChannel();
                }
                scene.boat.position.x=12+1.5f*(float)Math.sin(tick*.015);
                scene.boat.position.y=start+.5f*(float)Math.cos(tick*.035);
                scene.boat.force.zero();
                scene.boat.torque.zero();
                water.step(DT,scene.boat,1000,24);
                if (!water.open) assertTrue(water.ledger().isEmpty());
                for(var t:water.ledger()) assertEquals(0,t.toBasin()+t.toChannel());
                if (tick==119) assertEquals(initial,water.totals().basin(),water.tolerance());
                if (tick==599) peak=water.totals().basin();
                if (tick==719) assertEquals(peak,water.totals().basin(),water.tolerance());
                if (tick==1319) end=water.totals().basin();
                for(int i=0;i<scene.fluid.water.length;i++) {
                    float w=scene.fluid.water[i];
                    assertTrue(w>=0 && w<=water.capacity(i));
                    if(i%12<4) assertEquals(0,w);
                }
                for(float d:scene.shallow.depth) assertTrue(Float.isFinite(d) && d>=0);
                worst=Math.max(worst,Math.abs(water.error()));
                assertTrue(worst<=water.tolerance(),"tick "+tick+" error "+worst);
            }
            System.out.printf(Locale.ROOT,"water basin m3 %.6f -> %.6f -> %.6f worst=%.9f tolerance=%.9f%n",
                    initial,peak,end,worst,water.tolerance());
            assertTrue(peak>initial+2 && end<peak-3);
        }
    }

    @Test void chunkBoundariesMissingSidesBlockedFacesAndWithdrawalMomentum() {
        for (int edge : new int[]{0,16}) {
            var grid=new FluidGrid(1,1,1);
            var river=new ShallowWater(2,2);
            river.depth[0]=.8f;
            river.momentumX[0]=2;
            river.momentumZ[0]=-1;
            var loaded=new HashSet<ChunkPos>();
            var water=new WaterCoupler(grid,new Origin(edge-1,3,-1),river,new Origin(edge,3,-1),loaded::contains);
            water.outlet(3,-1);
            water.open=true;
            var west=new ChunkPos(edge/16-1,0,-1);
            var east=new ChunkPos(edge/16,0,-1);
            loaded.add(west);
            water.exchange(DT);
            assertEquals(0,grid.water[0]);
            loaded.clear();
            loaded.add(east);
            water.exchange(DT);
            assertEquals(0,grid.water[0]);
            loaded.add(west);
            grid.solid[0]=true;
            water.exchange(DT);
            grid.solid[0]=false;
            river.solid[0]=true;
            water.exchange(DT);
            assertEquals(0,grid.water[0]);
            river.solid[0]=false;
            water.exchange(.25f);
            assertEquals(.4f,grid.water[0],1e-6);
            assertEquals(1,river.momentumX[0],1e-6);
            assertEquals(-.5f,river.momentumZ[0],1e-6);
            assertEquals(0,water.error(),1e-6);
            assertEquals(grid.water[0],water.toBasin(),1e-6);
            water.open=false;
            water.exchange(DT);
            assertEquals(0,water.toBasin());
        }
    }

    private WaterCoupler pair(FluidGrid grid, ShallowWater river) {
        var water=new WaterCoupler(grid,new Origin(0,0,0),river,new Origin(grid.nx,0,0),c->true);
        water.outlet(0,0);
        water.open=true;
        return water;
    }

    @Test void submergedOpeningAndBedSill() {
        var grid=new FluidGrid(1,2,1);
        var river=new ShallowWater(2,2);
        grid.water[0]=1;
        grid.water[1]=.75f;
        river.depth[0]=1.25f;
        var water=pair(grid,river);
        water.exchange(.25f);
        assertEquals(-.25,water.toBasin(),1e-6);
        assertEquals(0,water.error(),1e-6);
        river.bed[0]=1;
        water.exchange(.25f);
        assertEquals(0,water.toBasin());
        grid.water[1]=0;
        river.depth[0]=0;
        river.bed[0]=.6f;
        for(int i=0;i<100;i++) water.exchange(.25f);
        assertEquals(.675,grid.water[0],1e-6);
        assertEquals(.075,river.depth[0],1e-6);
    }

    @Test void dryFullAndSeveralOutletsSharingOneDonor() {
        var grid=new FluidGrid(1,3,1);
        var river=new ShallowWater(2,2);
        var water=pair(grid,river);
        water.outlet(2,0);
        water.outlet(1,0);
        water.outlet(2,0);
        water.exchange(.25f);
        assertTrue(water.ledger().isEmpty());
        river.depth[0]=5;
        water=pair(grid,river);
        water.outlet(2,0);
        water.outlet(1,0);
        water.outlet(2,0);
        water.exchange(.25f);
        assertEquals(3,water.ledger().size());
        assertEquals(0,water.ledger().get(0).basinCell());
        assertEquals(1,grid.water[0]);
        assertEquals(1,grid.water[1]);
        assertEquals(.5,grid.water[2]);
        assertEquals(2.5,water.toBasin());
        assertEquals(0,water.error());
        water.exchange(.25f);
        assertEquals(0,water.toBasin());
        assertTrue(river.depth[0]>=0);
    }

    @Test void displacementRespectsSealedCellsAndRecoversTrappedVolume() {
        var grid=new FluidGrid(3,1,1);
        var river=new ShallowWater(2,2);
        grid.solid[1]=true;
        grid.water[0]=1;
        var water=pair(grid,river);
        var hull=new RigidBody(new Vector3f(.5f),new Vector3f(.5f),100);
        for(int i=0;i<120;i++) water.step(DT,hull,1000,9.81f);
        assertEquals(1,water.totals().retained());
        assertEquals(0,water.totals().basin());
        assertEquals(0,water.totals().channel());
        hull.position.y=2;
        water.step(DT,hull,1000,9.81f);
        assertEquals(0,water.totals().retained());
        assertEquals(1,grid.water[0]);
        assertEquals(0,grid.water[2]);
        assertEquals(0,water.error());
    }

    @Test void buoyancyAtSubmergedCentroidAndConnectedRedistribution() {
        var grid=new FluidGrid(3,1,1);
        var river=new ShallowWater(2,2);
        grid.water[0]=1;
        grid.water[1]=1;
        var water=pair(grid,river);
        var hull=new RigidBody(new Vector3f(1,1,.5f),new Vector3f(.5f,.5f,.25f),100);
        var wet=water.displace(hull);
        assertEquals(.25,wet.volume(),1e-6);
        assertEquals(.75,wet.centroid().y,1e-6);
        assertEquals(.875,grid.water[0]);
        assertEquals(.875,grid.water[1]);
        assertEquals(.25,grid.water[2]);
        assertEquals(0,water.error());
        grid.water[1]=0;
        wet=water.displace(hull);
        wet.apply(hull,1000,10);
        assertEquals(.75,wet.centroid().x,1e-6);
        assertEquals(1250,hull.force.y,1e-4);
        assertEquals(-312.5,hull.torque.z,1e-4);
        hull.position.y=2;
        assertEquals(0,water.displace(hull).volume());
    }

    @Test void surfaceJustTouchingFullFootprintHasNoImmersionOrForce() {
        var grid=new FluidGrid(1,1,1);
        grid.water[0]=.25f;
        var water=pair(grid,new ShallowWater(2,2));
        var hull=new RigidBody(new Vector3f(.5f,.75f,.5f),new Vector3f(.5f),100);
        var wet=water.displace(hull);
        wet.apply(hull,1000,10);
        assertEquals(0,wet.volume());
        assertEquals(0,hull.force.y);
        assertEquals(.25,water.capacity(0));
        assertEquals(0,water.error());
    }

    @Test void fullWidthHullSealsOutletInEitherDirectionAndReopensOnDeparture() {
        for (float depth : new float[]{0,1}) {
            var grid=new FluidGrid(1,1,1);
            grid.water[0]=.25f;
            var river=new ShallowWater(2,2);
            river.depth[0]=depth;
            var water=pair(grid,river);
            var hull=new RigidBody(new Vector3f(.75f,.5f,.5f),new Vector3f(.25f,.5f,.5f),100);
            water.displace(hull);
            water.exchange(.25f);
            assertTrue(water.ledger().isEmpty());
            assertEquals(.25,grid.water[0]);
            assertEquals(depth,river.depth[0]);
            hull.position.x=.25f; // Same occupied volume, opposite wall.
            water.displace(hull);
            water.exchange(.25f);
            assertTrue(depth==0 ? water.toBasin()<0 : water.toBasin()>0);
            assertEquals(0,water.error());
        }
    }

    @Test void occludedInternalFacesStopFlowAndDisplacementOnAllAxes() {
        for (int axis=0;axis<3;axis++) for (int side=0;side<2;side++) {
            var grid=new FluidGrid(axis==0 ? 2 : 1,axis==1 ? 2 : 1,axis==2 ? 2 : 1);
            grid.water[1]=1;
            var water=pair(grid,new ShallowWater(2,2));
            water.open=false;
            var center=new Vector3f(.5f).setComponent(axis,side==0 ? .75f : 1.25f);
            var size=new Vector3f(.5f).setComponent(axis,.25f);
            var hull=new RigidBody(center,size,100);
            for (int i=0;i<20;i++) water.step(DT,hull,1000,10);
            assertEquals(0,grid.water[0]);
            assertEquals(1,grid.water[1]+water.totals().retained());
            water.step(DT,null,1000,10);
            assertTrue(grid.water[0]>0);
            assertEquals(0,water.error(),1e-6);
        }
    }
}
