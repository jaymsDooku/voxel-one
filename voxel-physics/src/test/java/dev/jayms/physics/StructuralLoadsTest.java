package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.physics.StructuralLoads.Mode;
import dev.jayms.physics.VoxelStructures.Cell;
import java.io.StringReader;
import java.util.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructuralLoadsTest {
    private static Cell at(int x) { return new Cell(x, 4, 4); }

    private static PhysicalMaterials materials(String config) throws Exception {
        return PhysicalMaterials.withOverrides(new StringReader(config));
    }

    private static Map<Cell, Vector3f> down(Cell cell, float load) {
        return Map.of(cell, new Vector3f(0, -load, 0));
    }

    private static double stress(StructuralLoads.Report report, Cell cell, Mode mode) {
        return report.demands().stream().filter(d -> d.cell().equals(cell) && d.mode() == mode)
                .findFirst().orElseThrow().stressPa();
    }

    @Test void limitsInheritStrengthAndRequireFinitePascals() throws Exception {
        var registry = materials("material.timber.strength=500 Pa\nmaterial.timber.tension=200 Pa");
        var timber = registry.resolve(Blocks.PLANKS, null).material();
        assertEquals(500, timber.compressionPa());
        assertEquals(200, timber.tensionPa());
        assertEquals(500, timber.shearPa());
        assertEquals(500, timber.bendingPa());
        for (var property : List.of("compression", "tension", "shear", "bending"))
            for (String value : List.of("NaN Pa", "Infinity Pa", "0 Pa", "1 N", "100"))
                assertThrows(IllegalArgumentException.class,
                        () -> materials("material.timber." + property + "=" + value));
    }

    @Test void weightCompressionAndReversedTensionOnColumn() throws Exception {
        try (var world = new World()) {
            var physics = new PhysicsWorld();
            physics.gravity.set(0, -10, 0);
            var scene = new Destruction(world, physics, materials("""
                    material.timber.compression=11000 Pa
                    material.timber.tension=20000 Pa
                    """));
            var base = new Cell(0, 2, 4);
            var column = new Cell(0, 3, 4);
            scene.place(base, Blocks.STONE, true);
            scene.place(column, Blocks.WOOD, false);
            scene.place(at(0), Blocks.WOOD, false);
            var report = scene.analyzeLoads(Map.of());
            assertEquals(12000, stress(report, column, Mode.COMPRESSION));
            assertEquals(0, stress(report, column, Mode.TENSION));
            assertEquals(Mode.COMPRESSION, report.failure().orElseThrow().mode());
            assertEquals(38000, report.reactions().get(base).yN());
            var tension = scene.analyzeLoads(down(at(0), -36000));
            assertEquals(24000, stress(tension, column, Mode.TENSION));
            assertEquals(Mode.TENSION, tension.failure().orElseThrow().mode());
            assertEquals(0, stress(tension, column, Mode.COMPRESSION));
            assertThrows(IllegalArgumentException.class, () -> scene.analyzeLoads(down(at(1), 5)));
            assertThrows(IllegalArgumentException.class, () -> scene.analyzeLoads(down(column, Float.NaN)));
        }
    }

    @Test void shearAndSectionScalingAndDeterministicTie() throws Exception {
        try (var world = new World()) {
            var physics = new PhysicsWorld();
            physics.gravity.zero();
            var scene = new Destruction(world, physics, materials("material.timber.shear=10 Pa"));
            for (int x : new int[]{2, 1, 0}) scene.place(at(x), Blocks.piece(Blocks.WOOD, 1), x == 0);
            var report = scene.analyzeLoads(down(at(2), 2));
            var failure = report.failure().orElseThrow();
            assertEquals(Mode.SHEAR, failure.mode());
            assertEquals(at(1), failure.cell());
            assertEquals(12, failure.stressPa());
            assertEquals(1.2, failure.utilization(), 1e-8);
            assertEquals(192, stress(report, at(1), Mode.BENDING));
        }
    }

    @Test void cantileverAndBridgeLoadSweeps() throws Exception {
        var registry = materials("material.timber.bending=120 Pa\nmaterial.stone.bending=180 Pa");
        for (boolean bridge : new boolean[]{false, true}) try (var world = new World()) {
            var physics = new PhysicsWorld();
            physics.gravity.zero();
            var scene = new Destruction(world, physics, registry);
            for (int x = 0; x <= 4; x++) scene.place(at(x), Blocks.WOOD, x == 0 || bridge && x == 4);
            scene.place(at(10), Blocks.WOOD, true);
            scene.place(at(11), Blocks.WOOD, false);
            var load = at(bridge ? 2 : 4);
            var critical = at(bridge ? 2 : 1);
            long revision = world.editsVersion();
            var light = scene.analyzeLoads(down(load, 4));
            assertTrue(light.failure().isEmpty());
            assertEquals(bridge ? 2 : 4, light.reactions().get(at(0)).yN());
            if (bridge) assertEquals(2, light.reactions().get(at(4)).yN());
            // P L / 4 for the bridge, P L for the cantilever. Both have Z = 1/6.
            assertEquals(bridge ? 24 : 96, stress(light, critical, Mode.BENDING), 1e-8);
            int first = firstFailure(scene, load);
            assertEquals(bridge ? 21 : 6, first);
            assertEquals(revision, world.editsVersion());
            var heavy = scene.analyzeLoads(down(load, first));
            assertEquals(critical, heavy.failure().orElseThrow().cell());
            assertEquals(Mode.BENDING, heavy.failure().orElseThrow().mode());

            scene.place(critical, Blocks.STONE, false);
            assertTrue(scene.analyzeLoads(down(load, first)).failure().isEmpty());
            int reinforced = firstFailure(scene, load);
            assertEquals(bridge ? 31 : 7, reinforced);
            System.out.printf("bridge=%s firstFailureN=%d reinforcedN=%d%n", bridge, first, reinforced);
            scene.place(critical, Blocks.WOOD, false);
            var result = scene.fracture(down(load, first));
            assertEquals(bridge ? 0 : 3, result.detached());
            assertEquals(Blocks.AIR, world.sample(critical.x(), critical.y(), critical.z()));
            assertTrue(scene.cells().containsAll(List.of(at(0), at(10), at(11))));
            if (bridge) assertTrue(scene.cells().containsAll(List.of(at(1), at(3), at(4))));
        }
    }

    private static int firstFailure(Destruction scene, Cell load) {
        for (int n = 1; n <= 40; n++) if (scene.analyzeLoads(down(load, n)).failure().isPresent()) return n;
        throw new AssertionError("No failure through 40 N");
    }

    @Test void offCentreBridgeBalancesReactions() throws Exception {
        try (var world = new World()) {
            var physics = new PhysicsWorld();
            physics.gravity.zero();
            var scene = new Destruction(world, physics);
            for (int x = 0; x <= 4; x++) scene.place(at(x), Blocks.WOOD, x == 0 || x == 4);
            var report = scene.analyzeLoads(down(at(1), 8));
            assertEquals(6, report.reactions().get(at(0)).yN());
            assertEquals(2, report.reactions().get(at(4)).yN());
            assertEquals(36, stress(report, at(1), Mode.BENDING));
            assertEquals(24, stress(report, at(2), Mode.BENDING));
        }
    }

    @Test void unloadedNeighborDefersPhysicalFailureWithoutEditing() throws Exception {
        try (var world = new World()) {
            var scene = new Destruction(world, new PhysicsWorld(), PhysicalMaterials.DEFAULTS,
                    Destruction.Boundaries.STREAMED, 100);
            var base = new ChunkPos(0, 0, 0);
            var neighbor = new ChunkPos(1, 0, 0);
            world.addChunk(base, new Chunk());
            scene.place(at(14), Blocks.WOOD, true);
            scene.place(at(15), Blocks.WOOD, false);
            scene.setStructuralReady(base, true);
            var load = down(at(15), 1e7f);
            var revision = world.editsVersion();
            var result = scene.fracture(load);
            assertEquals(Set.of(at(14), at(15)), result.report().deferred());
            assertTrue(result.report().failure().isEmpty());
            assertEquals(revision, world.editsVersion());
            world.addChunk(neighbor, new Chunk());
            scene.setStructuralReady(neighbor, true);
            assertTrue(scene.analyzeLoads(load).failure().isPresent());
            world.unloadChunk(neighbor);
            assertTrue(scene.fracture(load).report().failure().isEmpty());
            assertEquals(revision, world.editsVersion());
        }
    }

    @Test void labMarksTheBrokenColumnAndKeepsTheOtherTower() throws Exception {
        try (var scene = new PhysicsScene()) {
            assertNull(scene.lastFailure);
            scene.fracture();
            assertEquals(new Cell(7, 2, 7), scene.lastFailure.cell());
            assertEquals(Mode.COMPRESSION, scene.lastFailure.mode());
            assertEquals(33_123_200, scene.lastFailure.stressPa());
            assertEquals(27, scene.detached);
            assertEquals(Blocks.STONE, scene.voxels.sample(12, 2, 12));
        }
    }
}
