package dev.jayms.physics;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import dev.jayms.physics.VoxelStructures.Cell;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class ThermalTest {
    private static final double DT=1.0/120;
    private final PhysicalMaterials.Material timber=PhysicalMaterials.DEFAULTS.resolve(Blocks.PLANKS,null).material();

    private TimberFire fire() { return new TimberFire(new PhysicalMaterials.Solid(timber,.01f),610); }

    private void check(TimberFire fire) {
        assertTrue(fire.fuelKg()>=0 && fire.residueKg()>=0);
        assertTrue(fire.timber.kelvin()>=0 && fire.timber.kelvin()<=TimberFire.MAX_K+1e-8);
        for (var layer:new TimberFire.Layer[]{fire.lower,fire.upper}) {
            assertTrue(layer.oxygenKg()>=-1e-12 && layer.oxygenKg()<=.28+1e-12);
            assertTrue(layer.smokeKg()>=0 && layer.otherProductsKg()>=0);
            assertTrue(layer.air.kelvin()>=0 && layer.air.kelvin()<=TimberFire.MAX_K+1e-8);
        }
        assertEquals(0,fire.reactionErrorKg(),1e-9);
        assertEquals(0,fire.oxygenErrorKg(),1e-9);
        assertEquals(fire.burnedKg()*.12,fire.smokeKg(),1e-9);
    }

    @Test void conductionConservesJoulesAndDoesNotOvershoot() {
        var a=ThermalBody.solid(new PhysicalMaterials.Solid(timber,.01f),700);
        var b=ThermalBody.solid(PhysicalMaterials.DEFAULTS.resolve(Blocks.STONE,null),300);
        double original=a.joules()+b.joules();
        assertEquals(6,a.kg());
        assertEquals(4000,a.conductTo(b,10,1));
        assertEquals(700-4000.0/(6*1700),a.kelvin(),1e-8);
        a.conductTo(b,1e12,1);
        assertEquals(a.kelvin(),b.kelvin(),1e-9);
        assertEquals(original,a.joules()+b.joules(),1e-6);
    }

    @Test void sealedPassageAndOxygenStarvation() {
        var closed=fire();
        var open=fire();
        double exhausted=0;
        for(int i=0;i<7200;i++) {
            closed.step(DT,0,false,false);
            open.step(DT,0,true,true);
            for (var fire:new TimberFire[]{closed,open}) {
                check(fire);
                assertEquals(fire.storedChangeJ(),fire.combustionJ()-fire.ventJ(),1e-4);
            }
            if(i==3599) exhausted=closed.fuelKg();
        }
        assertEquals(0,closed.lower.oxygenKg(),1e-9);
        assertEquals(exhausted,closed.fuelKg(),1e-9);
        assertEquals(ThermalBody.AMBIENT_K,closed.upper.air.kelvin());
        assertEquals(0,closed.upper.smokeKg());
        assertEquals(0,closed.ventJ());
        assertTrue(open.upper.air.kelvin()>ThermalBody.AMBIENT_K);
        assertTrue(open.upper.smokeKg()>0 && open.ventJ()>0);
        assertTrue(open.fuelKg()<closed.fuelKg());
    }

    @Test void burnoutStopsReactionAndRetainsResidueAfterCooling() {
        var fire=fire();
        for (int i=0;i<18000;i++) {
            fire.step(DT,0,true,true);
            check(fire);
            assertEquals(fire.storedChangeJ(),fire.combustionJ()-fire.ventJ(),.001);
        }
        assertEquals(0,fire.fuelKg());
        assertFalse(fire.burning());
        assertTrue(fire.residueKg()>0);
        assertEquals(fire.residueKg(),fire.remainingSolid().massKg(),1e-5);
        double released=fire.combustionJ();
        fire.step(DT,1e9,true,true);
        assertEquals(released,fire.combustionJ());
        assertFalse(fire.burning());
        assertTrue(fire.timber.kelvin()<=TimberFire.MAX_K);
        assertEquals(fire.storedChangeJ(),fire.combustionJ()+fire.heaterJ()-fire.ventJ(),.001);
    }

    @Test void waterCyclesThroughLatentPlateauWithMassAndEnergyConserved() {
        var cup=ThermalBody.water(2,ThermalBody.AMBIENT_K);
        double energy=0;
        for (int i=0;i<8;i++) {
            energy+=cup.supply(-2*(20*4180+.5*334000),263.15);
            assertEquals(1,cup.iceKg(),1e-8);
            assertEquals(273.15,cup.kelvin());
            energy+=cup.supply(2*.25*334000,293.15);
            assertEquals(.5,cup.iceKg(),1e-8);
            assertEquals(273.15,cup.kelvin());
            energy+=cup.supply(-1e7,263.15);
            assertEquals(2,cup.iceKg());
            assertEquals(263.15,cup.kelvin(),1e-8);
            energy+=cup.supply(1e7,293.15);
            assertEquals(0,cup.iceKg());
            assertEquals(2,cup.kg());
            assertEquals(0,energy,1e-7);
            assertEquals(0,cup.joules(),1e-7);
        }
    }

    @Test void flowingReservoirsCarryTheirHeat() {
        var hot=ThermalBody.water(2,310);
        var cold=ThermalBody.water(3,290);
        double joules=hot.joules()+cold.joules();
        hot.pourInto(cold,1);
        assertEquals(310,hot.kelvin());
        assertEquals(295,cold.kelvin());
        assertEquals(joules,hot.joules()+cold.joules(),1e-8);
        cold.pourInto(hot,4);
        assertEquals(0,cold.kg());
        assertEquals(0,cold.joules());
        assertEquals(5,hot.kg());
        assertEquals(joules,hot.joules(),1e-8);
    }

    private StructuralLoads.Report load(TimberFire fire) {
        var anchor=new Cell(0,0,0);
        var sample=new Cell(0,1,0);
        var box=new RigidBody(new Vector3f(),new Vector3f(.10772f),0);
        var cell=new VoxelCompound.Cell(box,fire.remainingSolid());
        return StructuralLoads.analyze(Map.of(anchor,cell,sample,cell),Set.of(anchor),c->true,
                new Vector3f(),Map.of(sample,new Vector3f(0,-700_000,0)));
    }

    @Test void floodQuenchesOneOfTwoMatchedSamples() throws Exception {
        try (var scene=new PhysicsScene()) {
            var t=scene.thermal;
            double worst=0;
            for(int i=0;i<1440;i++) {
                if (i==240) {
                    assertEquals(t.dry.timber.kelvin(),t.exposed.timber.kelvin());
                    scene.water.open=true;
                }
                if (i==840) scene.toggleChannel();
                if (i==1200) scene.water.open=false;
                if (i%360==0) t.toggleCycle();
                scene.water.step((float)DT,scene.boat,1000,24);
                t.step(DT);
                check(t.dry);
                check(t.exposed);
                worst=Math.max(worst,Math.abs(t.energy().errorJ()));
                assertEquals(0,t.waterErrorKg(),1e-6);
                assertEquals(scene.water.totals().basin(),t.basin.kg()/1000,scene.water.tolerance());
                assertTrue(Math.abs(scene.water.error())<=scene.water.tolerance());
                assertTrue(t.sample.iceKg()>=0 && t.sample.iceKg()<=1);
                if (i%720==359) assertEquals(1,t.sample.iceKg());
                if (i%720==719) assertEquals(0,t.sample.iceKg());
            }
            System.out.printf(Locale.ROOT,"thermal dry=%.3f K wet=%.3f K burnt=%.5f/%.5f kg smoke=%.5f/%.5f kg strength=%.4f/%.4f heat_to_water=%.4f MJ error=%.9g J%n",
                    t.dry.timber.kelvin(),t.exposed.timber.kelvin(),t.dry.burnedKg(),t.exposed.burnedKg(),
                    t.dry.smokeKg(),t.exposed.smokeKg(),t.dry.strengthFraction(),t.exposed.strengthFraction(),t.toWaterJ()/1e6,worst);
            System.out.printf(Locale.ROOT,"stored=%.4f MJ heaters=%.4f MJ combustion=%.4f MJ cooling=%.4f MJ vented=%.4f MJ%n",
                    t.energy().storedChangeJ()/1e6,t.energy().heatersJ()/1e6,t.energy().combustionJ()/1e6,
                    t.energy().chillerJ()/1e6,t.energy().ventJ()/1e6);
            assertTrue(worst<.001);
            assertTrue(t.toWaterJ()>0 && t.channel.kelvin()>ThermalBody.AMBIENT_K);
            assertEquals(t.dry.heaterJ(),t.exposed.heaterJ());
            assertTrue(t.dry.burnedKg()>2*t.exposed.burnedKg());
            assertTrue(t.dry.smokeKg()>t.exposed.smokeKg());
            assertTrue(t.dry.timber.kelvin()>TimberFire.IGNITION_K);
            assertTrue(t.exposed.timber.kelvin()<TimberFire.IGNITION_K);
            assertTrue(load(t.dry).failure().isPresent());
            assertTrue(load(t.exposed).failure().isEmpty());
            assertEquals(30_000_000,timber.compressionPa());
        }
    }
}
