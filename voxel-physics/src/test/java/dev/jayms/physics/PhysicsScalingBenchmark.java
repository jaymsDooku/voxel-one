package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.net.model.SparseVoxelOctree;
import java.util.*;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit headless profile. No driver or GLFW initialization required. */
class PhysicsScalingBenchmark {
    private final ScalingReport report = new ScalingReport();
    private final List<String> checks = new ArrayList<>();

    @Test void record() throws Exception {
        new PhysicsScalingBenchmark().run(); // Discard a complete pass to prime small cases.
        run();
        report.write("physics-scaling", "no context", checks);
    }

    private void run() throws Exception {
        checks.addAll(ParticleComparison.profile(report, false));
        for (int n : new int[]{64, 256, 1024}) {
            sparse(n);
            colliders(n);
        }
        for (int n : new int[]{4, 8, 16}) for (int width : new int[]{1, 2, 4}) {
            try (var islands = new IndependentIslands(n, width)) {
                islands.profile(report);
                if (width != 1) checks.add(islands.compare());
            }
        }
        for (int n : new int[]{1, 2, 4}) {
            var water = DistrictWorkload.channels(n);
            report.measure("water", n, tick -> {
                for (var flow : water) flow.step(DT, null, 1000, 24);
            });
            for (boolean scheduled : new boolean[]{false, true}) {
                try (var scene = new DistrictWorkload(n, scheduled)) {
                    report.measure(scheduled ? "mixed-bands" : "mixed-full", n, t -> scene.step(t, null));
                }
            }
            checks.add(DistrictWorkload.verify(n));
        }
    }

    private void sparse(int n) {
        var tree = new SparseVoxelOctree(256);
        var cells = new ArrayList<VoxelStructures.Cell>();
        for (int i = 0; i < n; i++) {
            int coord = i * 0x5bd1e995 + ScalingReport.SEED;
            cells.add(new VoxelStructures.Cell(coord & 255, coord >>> 8 & 255, coord >>> 16 & 255));
        }
        report.measure("sparse", n, tick -> {
            int color = 0xff123400 | (tick & 1);
            for (var c : cells) tree.set(c.x(), c.y(), c.z(), color);
            for (var c : cells) if (tree.get(c.x(), c.y(), c.z()) != color
                    || tree.get(c.x() ^ 1, c.y(), c.z()) != 0) throw new AssertionError("Sparse cell error");
        });
    }

    private void colliders(int n) throws Exception {
        try (var terrain = new World(ScalingReport.SEED)) {
            var chunk = new Chunk();
            var cells = new ArrayList<VoxelStructures.Cell>();
            for (int i = 0; i < n; i++) {
                int packed = (i * 4051 + ScalingReport.SEED) & 4095;
                var c = new VoxelStructures.Cell(packed & 15, packed >>> 8, packed >>> 4 & 15);
                cells.add(c);
                chunk.setBlock(c.x(), c.y(), c.z(), Blocks.STONE);
            }
            terrain.addChunk(new ChunkPos(0,0,0), chunk);
            var world = new PhysicsWorld();
            var edits = new Destruction(terrain, world);
            report.measure("collider", n, tick -> {
                for (var c : cells) edits.registerLoaded(c, true);
            });
            assertEquals(n, world.bodies.size());
            assertEquals(n, edits.cells().size());
            int fresh = grid(world.bodies, false);
            int reused = grid(world.bodies, true);
            assertEquals(fresh, reused);
            checks.add("{\"cells\":" + n + ",\"candidates\":" + fresh + "}");
        }
    }

    private int grid(List<RigidBody> bodies, boolean reuse) {
        var retained = new SpatialGrid<RigidBody>(2);
        var scratch = new LinkedHashSet<RigidBody>();
        int[] visits = new int[1];
        report.measure(reuse ? "grid-reused" : "grid-fresh", bodies.size(), tick -> {
            var grid = reuse ? retained : new SpatialGrid<RigidBody>(2);
            grid.rebuild(bodies, RigidBody::bounds);
            int count = 0;
            for (var b : bodies) {
                var hits = reuse ? grid.query(b.bounds(), scratch) : grid.query(b.bounds());
                if (!hits.contains(b)) throw new AssertionError("Missing collider");
                count += hits.size();
            }
            visits[0] = count;
        });
        return visits[0];
    }
}
