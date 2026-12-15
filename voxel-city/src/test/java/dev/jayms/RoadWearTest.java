package dev.jayms;

import dev.jayms.net.city.*;
import dev.jayms.net.city.CitySimulation.*;
import dev.jayms.net.city.Polygon.Cell;
import dev.jayms.net.city.Polygon.Point;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RoadWearTest {
    @TempDir Path dir;
    static CitySimulation city(CityTestFixtures.Ground g) {
        var city = new CitySimulation(new GameConfig(true,true,1200,2), g, g.terrain, null);
        road(city, 90, 90, 120, 90);
        return city;
    }

    static void road(CitySimulation city, int x, int z, int tx, int tz) {
        String message = city.command(new CityCommand(CityCommand.ROAD,0,List.of(new Point(x,z),new Point(tx,tz))),1,null);
        assertTrue(message.contains("built"),message);
    }

    static void advance(CitySimulation city, int steps) {
        for (int i = 0; i < steps; i++) city.advance(.1);
    }

    static int street(CitySimulation city) { return city.frame().addresses().nearest(95,90).id(); }

    static String repair(CitySimulation city) {
        return city.command(new CityCommand(CityCommand.REPAIR_ROAD,street(city),List.of()),1,null);
    }

    // Drive the real travel path as in RoadTrafficTest, fixing the itinerary instead of relying on the job market.
    static final class Bus {
        final CitySimulation city;
        final int passenger, provider;
        final Method travel;
        final Position pos;
        final Household household;
        final Travel route;

        Bus(CitySimulation city, boolean provision) throws Exception {
            this.city = city;
            passenger = city.ecs.query(Household.class).get(0);
            pos = city.ecs.get(passenger, Position.class);
            household = city.ecs.get(passenger, Household.class);
            route = city.ecs.get(passenger, Travel.class);
            provider = city.economy.companies().stream().filter(c -> c.kind==43).findFirst().orElseThrow().id;
            if (provision) {
                var resources = city.economy.resources;
                for (var era : IndustrialProgression.TIERS.subList(1,5))
                    for (var proof : era.proofs()) {
                        var firm = city.economy.companies().stream().filter(f -> resources.catalog.recipes(f.kind)
                                .stream().anyMatch(r -> r.id().equals(proof))).findFirst().orElseThrow();
                        resources.batch(firm.id,proof,0,1);
                    }
                city.economy.resources.add(0,provider,IndustrialProgression.BUS,CityMaterials.UNIT);
                city.economy.resources.add(0,provider,IndustrialProgression.FUEL,CityMaterials.UNIT);
                city.ecs.get(passenger,Needs.class).money=10;
            }
            travel = CitySimulation.class.getDeclaredMethod("travel",int.class,Position.class,Household.class,Travel.class,float.class);
            travel.setAccessible(true);
        }

        long fuel() { return city.economy.resources.available(0,provider,IndustrialProgression.FUEL); }

        float trip() throws Exception {
            pos.x=90.5f;
            pos.z=91.75f;
            route.clearRoadLanes();
            route.route.clear();
            route.accessRoute=false;
            route.passingPoints=0;
            for (int x=90; x<=120; x++) route.route.add(new Cell(x,90));
            for (int i=0; i<40; i++) travel.invoke(city,passenger,pos,household,route,.1f);
            assertFalse(route.lanes.isEmpty());
            return pos.x - 90.5f;
        }
    }

    @Test void samePassengerAndFareCoverLessDistanceOnMeltwater() throws Exception {
        var dry = city(new CityTestFixtures.Ground());
        var wet = city(new CityTestFixtures.Ground());
        advance(wet, 63);
        var a = new Bus(dry,true);
        var b = new Bus(wet,true);
        long fuel = a.fuel();
        double cash = wet.economy.company(b.provider).cash;
        float dryDistance=a.trip(), wetDistance=b.trip();
        assertTrue(dryDistance > 22 && wetDistance > 12 && wetDistance < dryDistance * .9);
        assertTrue(b.fuel()<fuel);
        assertEquals(fuel-a.fuel(),fuel-b.fuel());
        assertEquals(.2 * 39 * .1 * 24 / 1200,wet.economy.company(b.provider).cash-cash,1e-6);
        var cell = wet.roadCondition(94,91);
        for(int i=0;i<5;i++) b.trip();
        var worn = wet.roadCondition(94,91);
        assertTrue(worn.compaction()>cell.compaction() && worn.trackDepth()>cell.trackDepth());
        assertTrue(worn.support()<cell.support() && worn.travelCost()>cell.travelCost());
        assertTrue(wet.frame().wear().cells().entrySet().stream()
                .anyMatch(e -> e.getKey().z()==91 && e.getValue().slopeMovement()>0));
        var before = wet.frame().wear();
        b.route.clearRoadLanes(); b.route.route.clear();
        b.travel.invoke(wet,b.passenger,b.pos,b.household,b.route,.1f);
        assertEquals(before,wet.frame().wear());
        System.out.printf(Locale.ROOT,"Bus dry=%.4f wet=%.4f fuel=%d after six passes %s support=%.5f cost=%.5f%n",
                dryDistance,wetDistance,fuel-a.fuel(),worn,worn.support(),worn.travelCost());
    }

    @Test void midMeltDiskReloadContinuesThenRepairsIdentically() throws Exception {
        var g = new CityTestFixtures.Ground();
        var live = city(g);
        advance(live,52);
        live.advance(.07);
        new Bus(live,true).trip();
        var file = dir.resolve("storm.city");
        live.save(file);
        var frame = CitySimulation.load(file);
        assertEquals(live.frame().wear(),frame.wear());
        assertTrue(frame.wear().remainder()>0);
        var copy = new CitySimulation(frame.config(),g,g.terrain,frame);
        var a = new Bus(live,false);
        var b = new Bus(copy,false);
        assertEquals(a.fuel(),b.fuel());
        for(int i=0;i<6;i++) assertEquals(a.trip(),b.trip());
        assertEquals(a.fuel(),b.fuel());
        assertEquals(live.frame().wear(),copy.frame().wear());
        var before = live.roadCondition(94,91);
        assertTrue(before.moisture()>.1 && before.trackDepth()>0);
        for (int x=90;x<=120;x++) assertEquals(live.roadCondition(x,91),copy.roadCondition(x,91));
        double budget=live.economy.budget;
        var result = repair(live);
        assertTrue(result.startsWith("Road repaired"),result);
        assertEquals(result,repair(copy));
        assertEquals(live.economy.budget,copy.economy.budget);
        assertTrue(live.economy.budget<budget);
        assertEquals(live.roadCondition(94,91),copy.roadCondition(94,91));
        var fixed = copy.roadCondition(94,91);
        assertEquals(before.moisture(),fixed.moisture());
        assertTrue(fixed.support()>before.support() && fixed.travelCost()<before.travelCost());
        assertEquals(0,fixed.compaction()+fixed.trackDepth()+fixed.slopeMovement());
        assertTrue(repair(copy).startsWith("Road needs no repair"));
        assertEquals(live.economy.budget,copy.economy.budget);
        assertEquals(a.trip(),b.trip());
        System.out.println(result+" | wet before "+before+" after "+fixed);
        // Resume the city and verify that the fractional clock and remaining melt
        // reach the same road after repair, independent of subsequent market trades.
        for (var sim : List.of(live, copy)) {
            sim.advance(.04);
            advance(sim,10);
        }
        assertEquals(63,copy.frame().wear().phase());
        assertTrue(copy.roadCondition(94,91).moisture()>fixed.moisture());
        assertEquals(live.frame().wear(),copy.frame().wear());
    }

    @Test void rejectedRepairAndCrossingRemovalPreserveSurvivingCells() throws Exception {
        var sim = city(new CityTestFixtures.Ground());
        advance(sim,60);
        new Bus(sim,true).trip();
        road(sim,100,80,100,105);
        var shared=sim.roadCondition(100,91);
        assertTrue(shared.trackDepth()>0);
        sim.economy.budget=0;
        var before=sim.frame().wear();
        var spending=sim.economy.roadSpending;
        assertTrue(repair(sim).contains("too low"));
        assertEquals(spending,sim.economy.roadSpending);
        assertEquals(before,sim.frame().wear());
        int id=street(sim);
        assertEquals("Road section deleted",sim.command(new CityCommand(CityCommand.DELETE_ROAD,id,List.of()),1,null));
        assertEquals(shared,sim.roadCondition(100,91));
        assertFalse(sim.frame().wear().cells().containsKey(new Cell(94,91)));
        assertTrue(sim.command(new CityCommand(CityCommand.REPAIR_ROAD,id,List.of()),1,null).contains("no longer"));
        assertThrows(IllegalArgumentException.class,()->new CityCommand(CityCommand.REPAIR_ROAD,0,List.of()));
        var file=dir.resolve("crossing.city");
        sim.save(file);
        assertEquals(sim.frame().wear(),CitySimulation.load(file).wear());
    }

    @Test void fallbackApproachUsesWetCostEvenAtWalkingSpeed() throws Exception {
        float[] progress = new float[2];
        for (int i=0;i<2;i++) {
            var sim=city(new CityTestFixtures.Ground());
            advance(sim,i*63);
            var walker=new Bus(sim,false);
            walker.pos.x=90.5f;
            walker.pos.z=90.5f;
            walker.route.route.clear();
            walker.route.route.add(new Cell(95,90));
            walker.route.accessRoute=true;
            walker.travel.invoke(sim,walker.passenger,walker.pos,walker.household,walker.route,.1f);
            progress[i]=walker.pos.x-90.5f;
            assertTrue(sim.roadCondition(90,90).compaction()>0);
        }
        assertEquals(.22f,progress[0],.001f);
        assertTrue(progress[1]>0 && progress[1]<progress[0]);
    }

    @Test void repairButtonSubmitsSelectedStreetAndShowsOwnerResult() {
        var fixture=new CityToolsTest();
        var tools=new dev.jayms.ui.CityTools();
        tools.selectedStreet=17;
        var commands=new ArrayList<CityCommand>();
        tools.click(100,275,1280,720,fixture.projection,fixture.view,fixture.frame,commands::add);
        assertEquals(List.of(new CityCommand(CityCommand.REPAIR_ROAD,17,List.of())),commands);
        tools.roadResult(commands.get(0),"Road repaired");
        assertTrue(tools.displayingRepair("Road repaired"));
        tools.selectedStreet=19;
        assertFalse(tools.displayingRepair("Road repaired"));
    }

    @Test void boundedDiskStateRejectsBadSamplesAndLeavesWire17Framed() throws Exception {
        var sim=city(new CityTestFixtures.Ground());
        var file=dir.resolve("sample.city");
        sim.save(file);
        assertEquals(0x43495441,ByteBuffer.wrap(Files.readAllBytes(file)).getInt());
        assertTrue(CitySimulation.load(file).wear().cells().isEmpty());
        advance(sim,60);
        sim.save(file);
        var bytes=Files.readAllBytes(file);
        assertEquals(0x43495442,ByteBuffer.wrap(bytes).getInt());
        var frame=sim.frame();
        var wire=new ByteArrayOutputStream();
        var out=new DataOutputStream(wire);
        frame.write(out,17);
        var cmd = new CityCommand(CityCommand.REPAIR_ROAD,street(sim),List.of());
        cmd.write(out);
        var in=new DataInputStream(new ByteArrayInputStream(wire.toByteArray()));
        var read=CityFrame.read(in,17);
        assertEquals(frame.roads(),read.roads());
        assertTrue(read.wear().cells().isEmpty());
        assertEquals(cmd,CityCommand.read(in));
        assertEquals(-1,in.read());
        int start=bytes.length-frame.wear().cells().size()*24;
        for(int offset:new int[]{start-16,start-12,start-4,start,start+8,start+12,start+16,start+20}) {
            var bad=bytes.clone();
            ByteBuffer.wrap(bad).putInt(offset,0x7fffffff);
            Files.write(file,bad);
            assertThrows(IOException.class,()->CitySimulation.load(file));
        }
        System.arraycopy(bytes,start,bytes,start+24,8);
        Files.write(file,bytes);
        assertThrows(IOException.class,()->CitySimulation.load(file));
    }
}
