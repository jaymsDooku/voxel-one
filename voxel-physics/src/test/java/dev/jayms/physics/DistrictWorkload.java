package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.net.Blocks;
import java.util.*;
import org.joml.Vector3f;

import static dev.jayms.physics.IndependentIslands.*;
import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic city block repeated along Z. Each copy crosses all three work bands. */
final class DistrictWorkload implements AutoCloseable {
    private final PhysicsWorld physics = new PhysicsWorld();
    private final World terrain = new World(ScalingReport.SEED);
    private final Chunk chunk = new Chunk();
    private final Destruction colliders = new Destruction(terrain, physics);
    private final WaterCoupler[] water;
    private final float[] particles;
    private final List<VoxelStructures.Cell> edits = new ArrayList<>();

    DistrictWorkload(int districts, boolean scheduled) {
        terrain.addChunk(new ChunkPos(0,0,0), chunk);
        for (int i = 0; i < districts; i++) {
            float z = 4*i-6;
            physics.bodies.add(box(9, 0, z, 0));
            physics.bodies.add(box(9, .9f, z, 1));
        }
        for (int i = 0; i < 120; i++) physics.step(DT);
        if (scheduled) physics.focus(new Vector3f(0,3,0));
        for (int i = 0; i < districts; i++) {
            for (int x : new int[]{2,20,40}) load(physics, x, 4*i-6, .35f);
            var cell = new VoxelStructures.Cell(3*i, 1, 13);
            edits.add(cell);
            update(cell, Blocks.STONE);
        }
        water = channels(districts);
        particles = ParticleComparison.initial(districts * 1024);
    }

    static WaterCoupler[] channels(int count) {
        var water = new WaterCoupler[count];
        for (int i = 0; i < count; i++) {
            var grid = new FluidGrid(8, 2, 8);
            var channel = new ShallowWater(8,8);
            Arrays.fill(channel.depth, .8f);
            var basin = new WaterCoupler.Origin(8,0,8*i);
            var bank = new WaterCoupler.Origin(16,0,8*i);
            var flow = new WaterCoupler(grid, basin, channel, bank, chunk -> true);
            flow.outlet(0,8*i+3);
            flow.open = true;
            water[i] = flow;
        }
        return water;
    }

    private void update(VoxelStructures.Cell cell, int type) {
        chunk.setBlock(cell.x(), cell.y(), cell.z(), type);
        colliders.registerLoaded(cell, true);
    }

    void step(int tick, PhysicsDiagnostics diagnostics) {
        for (var cell : edits) update(cell, tick%2 == 0 ? Blocks.PLANKS : Blocks.STONE);
        if (colliders.detach() != 0) throw new AssertionError("Lost a foundation");
        physics.step(DT, diagnostics, tick);
        for (var flow : water) flow.step(DT, null, 1000, 24);
        ComputeParticles.cpu(particles, DT, -24);
    }

    static String verify(int count) throws Exception {
        try (var full = new DistrictWorkload(count, false);
             var scheduled = new DistrictWorkload(count, true)) {
            var d = new PhysicsDiagnostics();
            int passes = 0, skipped = 0, visits = 0, impacts = 0;
            double error = 0, waterError = 0;
            int ticks = ScalingReport.WARMUP + ScalingReport.SAMPLES;
            for (int t = 0; t < ticks; t++) {
                full.step(t, null);
                scheduled.step(t, d);
                var work = d.latest().work();
                assertEquals(2 * count, work.near());
                assertEquals(count, work.middle());
                assertEquals(count, work.far());
                assertEquals(count, work.skipped());
                assertTrue(work.passes() <= 3 * count * scheduled.physics.iterations);
                passes += work.passes();
                skipped += work.skipped();
                impacts += d.latest().ccdImpacts();
                assertEquals(0, d.latest().ccdUnservedSeconds());
                var scan = scheduled.colliders.lastScan();
                assertEquals(count, scan.visited());
                assertFalse(scan.budgetExhausted());
                visits += scan.visited();
                assertEquals(12 * count, scheduled.physics.bodies.size());
                for (int i = 0; i < scheduled.physics.bodies.size(); i++)
                    error = Math.max(error, full.physics.bodies.get(i).position
                            .distance(scheduled.physics.bodies.get(i).position));
                for (var flow : scheduled.water) {
                    waterError = Math.max(waterError, Math.abs(flow.error()));
                    assertTrue(Math.abs(flow.error()) <= flow.tolerance());
                }
            }
            assertTrue(error < .01, "Mixed route error " + error);
            assertTrue(scheduled.water[0].totals().basin() > 0);
            assertArrayEquals(full.particles, scheduled.particles);
            return """
                    {"districts":%d,"ticks":%d,"nearPerTick":%d,"middlePerTick":%d,"farPerTick":%d,
                    "passes":%d,"skipped":%d,"colliderVisits":%d,"ccdImpacts":%d,"exhaustions":0,
                    "peakPositionM":%s,"peakWaterM3":%s}"""
                    .formatted(count, ticks, 2*count, count, count, passes, skipped, visits, impacts, error, waterError);
        }
    }

    @Override public void close() throws Exception { terrain.close(); }
}
