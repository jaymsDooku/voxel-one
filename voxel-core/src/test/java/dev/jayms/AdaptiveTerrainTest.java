package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;
import java.util.HashSet;
import java.util.List;
import java.util.function.ToDoubleFunction;
import org.junit.jupiter.api.Test;

class AdaptiveTerrainTest {
    private static DistantTerrainPlan plan(ToDoubleFunction<Tile> errors) {
        return new DistantTerrainPlan(0,0,.006f,800,true,0,1024,12,errors);
    }

    private static int stepAt(DistantTerrainPlan plan, int x) {
        return plan.select(new HashSet<>(plan.tiles())).stream()
                .filter(t -> t.x() <= x && x < t.x()+t.size() && t.z() == 0)
                .findFirst().orElseThrow().step();
    }

    @Test
    void adjustsOneLevelOnlyAndPreservesNearMaskAndOffscreenLimit() {
        var baseline = plan(t -> Double.NaN);
        var flat = plan(t -> 0);
        var ridge = plan(t -> 20);
        assertEquals(4, stepAt(baseline, 256));
        assertEquals(8, stepAt(flat, 256));
        assertEquals(2, stepAt(ridge, 256));
        assertEquals(1, stepAt(flat, 95));
        assertEquals(1, stepAt(flat, -95));
        assertEquals(stepAt(baseline, 900), stepAt(ridge, 900));
        assertEquals(baseline.bounds(), flat.bounds());
        assertTrue(flat.coarsened() > 0 && ridge.refined() > 0);
        assertEquals(baseline.tiles(), plan(Tile::step).tiles());
        assertEquals(new DistantTerrainPlan(0,0).tiles(),
                new DistantTerrainPlan(0,0,0,0,false,0,2048,12,t -> 0).tiles());
    }

    @Test
    void perspectiveUsesProjectedResidualAndIgnoresInvalidValues() {
        var plan = new DistantTerrainPlan(0,0,1,768,false,0);
        assertTrue(plan.changesSplit(new Tile(256,0,128), 16));
        assertFalse(plan.changesSplit(new Tile(256,0,128), 9));
        assertFalse(plan.changesSplit(new Tile(256,0,128), -1));
        assertFalse(plan.changesSplit(new Tile(256,0,128), Float.NaN));
    }

    private static float error(int version, boolean coast, boolean ridge) {
        Terrain terrain = new Terrain(1234, version);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x, int z) { return !ridge || x < 30; }
            public int grade() { return 90; }
            public int surface(int x, int z) { return coast && x < 32 ? Blocks.WATER : Blocks.GRASS; }
        });
        return new DistantTerrainMesher(terrain,List.of()).prepare(new Tile(0,0,64)).error();
    }

    @Test
    void measuresFlatGroundCliffsAndShorelinesOnWorker() {
        for (int version : new int[]{Terrain.CURRENT_VERSION, Terrain.DETAIL_VERSION}) {
            assertEquals(0, error(version,false,false));
            assertTrue(error(version,true,false) >= 4);
            assertTrue(error(version,false,true) > 6);
        }
    }

    private static Terrain plateau(int edge) {
        var terrain = new Terrain(748291, Terrain.DETAIL_VERSION);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x, int z) { return x < edge; }
            public int grade() { return 190; }
            public int surface(int x, int z) { return Blocks.GRASS; }
        });
        return terrain;
    }

    @Test void alignedCliffAndNegativeHaloAffectSelectionAndFamilyPriority() {
        var tile = new Tile(-320,0,64);
        var flat = new Tile(256,0,64);
        var plan = plan(t -> Double.NaN);
        float level = new DistantTerrainMesher(plateau(324),List.of()).prepare(flat).error();
        assertEquals(0,level);
        for (int edge : new int[]{-288,-256}) {
            var terrain = plateau(edge);
            float cliff = new DistantTerrainMesher(terrain,List.of()).prepare(tile).error();
            assertTrue(cliff > 10);
            assertTrue(plan.priority(tile,cliff,0,0,0) > plan.priority(flat,level,0,0,0));
            var adjusted = plan(t -> t.equals(tile) ? cliff : Double.NaN);
            assertEquals(2, stepAt(adjusted,-300));
            assertEquals(1, stepAt(adjusted,-95));
        }
    }

    @Test
    void feedbackWaitsForDrainAndOnlyReplansForNewDecisions() {
        var measurements = new TerrainMeasurements();
        var baseline = plan(measurements::error);
        measurements.planned(baseline, 0, false);
        var tile = new Tile(256,0,128);
        measurements.measure(baseline, tile, 0);
        assertFalse(measurements.due(249_999_999L, true, false));
        assertFalse(measurements.due(250_000_000L, false, false));
        assertTrue(measurements.due(250_000_000L, true, false));
        var adjusted = plan(measurements::error);
        assertEquals(8, stepAt(adjusted, 256));
        measurements.planned(adjusted, 250_000_000L, true);
        measurements.measure(adjusted, tile, 0);
        assertFalse(measurements.due(500_000_000L, true, false));
        measurements.reset();
        assertTrue(Double.isNaN(measurements.error(tile)));
    }

    @Test
    void settledAdmittedTilesAllowOneFeedbackPassUnderPressure() {
        var measurements = new TerrainMeasurements();
        var baseline = plan(measurements::error);
        measurements.planned(baseline, 0, false);
        var cache = new DistantTerrainCache(64);
        cache.replan(baseline,0,0,64);
        var resident = new HashSet<Tile>();
        long tileBytes=(cache.maxBytes()-TerrainBuildQueue.RESULT)/(cache.limit()-4);
        for (int i=0;i<cache.limit();i++) {
            var tile = cache.tile(i);
            cache.measure(tile,tileBytes);
            resident.add(tile);
        }
        resident.removeIf(t -> !cache.admitted(t));
        assertTrue(cache.deferred()>0);
        assertEquals(cache.limit(),resident.size());
        assertEquals(cache.limit(),cache.firstMissing(resident));
        assertTrue(cache.reservedBytes()<=cache.maxBytes());
        var first=resident.stream().filter(t -> baseline.changesSplit(t,100)).findFirst().orElseThrow();
        measurements.measure(baseline,first,100);
        assertFalse(measurements.due(249_999_999L,true,true));
        assertFalse(measurements.due(250_000_000L,false,true));
        assertTrue(measurements.due(250_000_000L,true,true));
        var adjusted=plan(measurements::error);
        assertTrue(adjusted.refined()>0);
        measurements.planned(adjusted,250_000_000L,true);
        var next=adjusted.tiles().stream().filter(t -> !t.equals(first) && adjusted.changesSplit(t,100))
                .findFirst().orElseThrow();
        measurements.measure(adjusted,next,100);
        assertFalse(measurements.due(500_000_000L,true,true));
        assertFalse(measurements.due(Long.MAX_VALUE,true,true));
        assertTrue(measurements.due(500_000_000L,true,false));
    }

    @Test
    void feedbackStopsAfterSixPassesAndDropsObsoleteMeasurements() {
        var measurements = new TerrainMeasurements();
        var baseline = plan(measurements::error);
        long now = 0;
        measurements.planned(baseline, now, false);
        for (int i = 0; i <= 6; i++) {
            measurements.measure(baseline, new Tile(256,i*64,64), 100);
            now += 250_000_000L;
            assertEquals(i < 6, measurements.due(now,true, false));
            if (i < 6) measurements.planned(baseline, now, true);
        }
        measurements.planned(new DistantTerrainPlan(-8192,0), now, false);
        assertTrue(Double.isNaN(measurements.error(new Tile(256,0,64))));
    }
}
