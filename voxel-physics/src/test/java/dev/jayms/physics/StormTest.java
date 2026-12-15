package dev.jayms.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Locale;
import org.junit.jupiter.api.Test;

class StormTest {
    private static final float DT=PhysicsClock.DT;
    private static final int TICKS=3600;

    private void balances(StormRun s) {
        var drain=s.drain;
        assertEquals(drain.rain(),drain.stored()+drain.runoff()+drain.discharged(),1e-8);
        assertTrue(drain.infiltration()>=0 && drain.infiltration()<=RainDrainage.SOIL_CAPACITY);
        assertTrue(drain.pumped()<=drain.network.pumpRate()*DT && drain.pumped()>=0);
        assertTrue(drain.outflow()<=drain.network.outfallRate()*DT && drain.outflow()>=0);
        assertTrue(drain.pipe()>=0 && drain.pipe()<=drain.network.pipeCapacity()+1e-10);
        assertTrue(drain.pond()>=0 && drain.groundKg()>=0 && drain.exportedKg()>=0);
        assertTrue(s.suspendedKg()>=0 && s.depositedKg()>=0 && s.erodedKg()<=StormRun.BANK_KG);
        assertEquals(0,s.waterError(),s.water.tolerance());
        assertEquals(0,s.sedimentErrorKg(),1e-8);
        assertEquals(0,s.heatErrorJ(),.001);
        for (var f:new TimberFire[]{s.dry.source,s.dry.neighbor,s.exposed.source,s.exposed.neighbor}) {
            assertEquals(0,f.oxygenErrorKg(),1e-9);
            assertEquals(0,f.reactionErrorKg(),1e-9);
        }
    }

    @Test void sameStorm() throws Exception {
        double previousPeak=0;
        for (boolean assisted:new boolean[]{false,true}) try(var s=new StormRun(assisted)) {
            double water=0,sediment=0,heat=0;
            double failedAt=-1;
            assertEquals(ThermalBody.AMBIENT_K,s.exposed.neighbor.timber.kelvin());
            for(int i=0;i<TICKS;i++) {
                s.step(DT,null,i);
                balances(s);
                water=Math.max(water,Math.abs(s.waterError()));
                sediment=Math.max(sediment,Math.abs(s.sedimentErrorKg()));
                heat=Math.max(heat,Math.abs(s.heatErrorJ()));
                assertTrue(s.structure.cells().contains(StormRun.PROTECTED));
                if (s.erodedKg()<StormRun.FAILURE_KG) {
                    assertEquals(0,s.detached());
                    assertTrue(s.structure.cells().contains(StormRun.FOOT));
                } else {
                    if (failedAt<0) failedAt=s.elapsed();
                    assertEquals(3,s.detached());
                    assertFalse(s.structure.cells().contains(StormRun.FOOT));
                }
                for (float d:s.river.depth) assertTrue(d>=0 && Float.isFinite(d));
                for (float d:s.building.water) assertTrue(d>=0 && d<=1);
            }
            assertEquals(176,s.drain.rain(),1e-7);
            assertEquals(12,s.drain.infiltration());
            assertEquals(0,s.drain.pipe(),1e-6);
            assertTrue(s.drain.runoff()>0 && s.depositedKg()>0 && s.suspendedKg()>0);
            assertTrue(s.dry.ignitionSeconds()>0 && s.dry.neighbor.burnedKg()>0);
            assertTrue(s.largestRounding()<.0001);
            if (assisted) {
                assertTrue(s.peakDepth()<previousPeak*.1);
                assertEquals(0,s.peakDepth());
                assertTrue(s.drain.discharged()>140 && s.drain.exportedKg()>20);
                assertEquals(s.dry.ignitionSeconds(),s.exposed.ignitionSeconds());
                assertEquals(-1,failedAt);
            } else {
                previousPeak=s.peakDepth();
                assertTrue(s.peakDepth()>1);
                assertEquals(0,s.drain.discharged());
                assertEquals(0,s.drain.exportedKg());
                assertEquals(-1,s.exposed.ignitionSeconds());
                assertEquals(0,s.exposed.neighbor.burnedKg());
                assertTrue(failedAt>0);
                assertEquals(3,s.structure.cells().size());
                var debris=s.physics.bodies.stream().filter(b->b.inverseMass>0).toList();
                assertEquals(1,debris.size());
                assertEquals(3,debris.get(0).children.size());
                assertEquals(2.5,debris.get(0).position.y,.05);
            }
            System.out.printf(Locale.ROOT,"support loss=%.4f s rounding=%.9g m3%n",failedAt,s.largestRounding());
            System.out.printf(Locale.ROOT,"assisted=%b peak=%.6f soil=%.4f pond=%.4f pipe=%.4f out=%.4f river=%.4f building=%.4f erosion=%.4f suspended=%.4f deposited=%.4f exported=%.4f dry/wet ignition=%.4f/%.4f burned=%.6f/%.6f errors %.9g %.9g %.9g%n",
                    assisted,s.peakDepth(),s.drain.infiltration(),s.drain.pond(),s.drain.pipe(),s.drain.discharged(),
                    s.water.totals().channel(),s.water.totals().basin(),s.erodedKg(),s.suspendedKg(),s.depositedKg(),s.drain.exportedKg(),
                    s.dry.ignitionSeconds(),s.exposed.ignitionSeconds(),s.dry.neighbor.burnedKg(),s.exposed.neighbor.burnedKg(),water,sediment,heat);
        }
    }

    @Test void noRainBelowSillAndClosedDoor() throws Exception {
        for (boolean open:new boolean[]{true,false}) try(var s=new StormRun(false)) {
            s.water.open=open;
            for (int i=0;i<1200;i++) {
                if (open) s.step(DT,0,null,i);
                else s.step(DT,null,i);
                balances(s);
                assertTrue(s.water.ledger().isEmpty());
            }
            assertEquals(0,s.peakDepth());
            assertEquals(0,s.detached());
            assertEquals(open ? 0 : 176,s.drain.rain(),1e-7);
            assertEquals(0,s.erodedKg());
            assertEquals(s.dry.ignitionSeconds(),s.exposed.ignitionSeconds());
        }
    }

    @Test void finitePipeBacksUpAndUnpoweredPumpCannotDrain() {
        for(var network:new RainDrainage.Network[]{new RainDrainage.Network(0,4,18),
                new RainDrainage.Network(20,0,18),new RainDrainage.Network(20,4,0)}) {
            var d=new RainDrainage(network);
            for(int i=0;i<960;i++) d.step(DT,22*DT);
            assertEquals(0,d.discharged());
            assertEquals(network.outfallRate()==0 ? 4 : 0,d.pipe());
            assertTrue(d.overflow(DT)>0 && d.pond()>150);
            assertEquals(d.rain(),d.stored(),1e-7);
        }
    }

    @Test void stormRestartClearsScourAndPauseHoldsScene() throws Exception {
        try (var scene=new PhysicsScene()) {
            scene.scene=3;
            scene.restartStorm(false);
            scene.paused=true;
            scene.step(DT,0,new org.joml.Vector3f(),false);
            assertEquals(0,scene.storm.drain.rain());
            scene.paused=false;
            for(int i=0;i<900;i++) scene.step(DT,0,new org.joml.Vector3f(),false);
            assertEquals(3,scene.storm.detached());
            var old=scene.storm;
            scene.restartStorm(true);
            assertNotSame(old,scene.storm);
            assertEquals(0,scene.storm.detached());
            assertEquals(0,scene.storm.drain.rain());
            assertEquals(6,scene.storm.structure.cells().size());
            assertEquals(0,scene.storm.peakDepth());
            assertEquals(0,scene.thermal.exposed.burnedKg());
        }
    }
}
