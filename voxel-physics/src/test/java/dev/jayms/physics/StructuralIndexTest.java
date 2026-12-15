package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.physics.VoxelStructures.Cell;
import java.util.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructuralIndexTest {
    private static Cell at(int x) { return new Cell(x, 7, 7); }

    /** Independent reference: flood out from every foundation, never use the index. */
    private static Set<Cell> supported(Set<Cell> cells, Set<Cell> foundations) {
        var reached = new HashSet<>(foundations);
        var queue = new ArrayDeque<>(reached);
        while (!queue.isEmpty()) {
            var c = queue.remove();
            for (int sign : new int[]{-1, 1}) {
                for (var n : List.of(new Cell(c.x() + sign, c.y(), c.z()),
                        new Cell(c.x(), c.y() + sign, c.z()), new Cell(c.x(), c.y(), c.z() + sign)))
                    if (cells.contains(n) && reached.add(n)) queue.add(n);
            }
        }
        return reached;
    }

    @Test void compareSeededCutsRepairsAndFoundationChangesWithFullScan() throws Exception {
        try (var world = new World()) {
            var scene = new Destruction(world, new PhysicsWorld());
            var cells = new HashSet<Cell>();
            var anchors = new HashSet<Cell>();
            for (int island = 0; island < 8; island++) for (int x = 0; x < 12; x++) {
                var c = at(island * 32 + x - 6);
                cells.add(c);
                if (x == 0 || x == 11) anchors.add(c);
                scene.place(c, Blocks.WOOD, anchors.contains(c));
            }
            assertEquals(0, scene.detach());
            assertEquals(96, scene.lastScan().visited());
            var random = new Random(193);
            int incremental = 0, full = 0, detached = 0;
            for (int edit = 0; edit < 240; edit++) {
                var c = at(random.nextInt(8) * 32 + random.nextInt(12) - 6);
                int count;
                if (!cells.contains(c)) {
                    cells.add(c);
                    if (random.nextBoolean()) anchors.add(c);
                    scene.place(c, Blocks.WOOD, anchors.contains(c));
                    count = scene.detach();
                } else if (random.nextBoolean()) {
                    if (!anchors.remove(c)) anchors.add(c);
                    scene.setFoundation(c, anchors.contains(c));
                    count = scene.detach();
                } else {
                    cells.remove(c);
                    anchors.remove(c);
                    count = scene.destroy(c);
                }
                full += cells.size();
                incremental += scene.lastScan().visited();
                assertTrue(scene.lastScan().visited() <= 12);
                assertEquals(0, scene.lastScan().overruns());
                var expected = supported(cells, anchors);
                assertEquals(cells.size() - expected.size(), count, "edit " + edit);
                detached += count;
                cells.retainAll(expected);
                assertEquals(expected, scene.cells(), "edit " + edit);
            }
            assertTrue(incremental < full);
            System.out.printf("seed=193 edits=240 incremental=%d full=%d detached=%d overruns=%d%n",
                    incremental, full, detached, scene.lastScan().overruns());
        }
    }

    @Test void splitBranchesRejoinAcrossRepairAndIgnoreDiagonals() throws Exception {
        try (var world = new World()) {
            var scene = new Destruction(world, new PhysicsWorld());
            var center = at(0);
            scene.place(center, Blocks.WOOD, true);
            for (var face : VoxelStructures.neighbors(center)) scene.place(face, Blocks.WOOD, false);
            assertEquals(0, scene.detach());
            assertEquals(6, scene.destroy(center));
            assertEquals(6, scene.lastScan().visited());
            scene.place(center, Blocks.WOOD, true);
            scene.place(new Cell(1, 8, 7), Blocks.WOOD, false);
            assertEquals(1, scene.detach());
            scene.place(new Cell(1, 8, 7), Blocks.WOOD, false);
            scene.place(at(1), Blocks.WOOD, false);
            assertEquals(0, scene.detach());
        }
    }

    @Test void budgetPlusOneResumesAndMidScanRepairCancelsRemoval() throws Exception {
        try (var world = new World()) {
            var physics = new PhysicsWorld();
            var scene = new Destruction(world, physics, PhysicalMaterials.DEFAULTS, Destruction.Boundaries.ISOLATED, 4);
            for (int x = 1; x <= 5; x++) scene.place(at(x), Blocks.WOOD, false);
            assertEquals(0, scene.detach());
            assertEquals(4, scene.lastScan().visited());
            assertTrue(scene.lastScan().budgetExhausted());
            assertEquals(5, scene.cells().size());
            assertTrue(physics.bodies.stream().allMatch(b -> b.inverseMass == 0));
            scene.place(at(0), Blocks.STONE, true);
            assertEquals(0, scene.detach());
            assertEquals(0, scene.detach());
            assertEquals(6, scene.cells().size());
            assertEquals(0, scene.lastScan().pendingSeeds());
            assertEquals(0, scene.destroy(at(0)));
            assertEquals(4, scene.lastScan().visited());
            assertEquals(5, scene.detach());
            assertEquals(1, scene.lastScan().visited());
            assertEquals(3, scene.lastScan().overruns());
            assertEquals(1, physics.bodies.size());
            assertEquals(5, physics.bodies.get(0).children.size());
            assertEquals(0, scene.detach());
            assertEquals(0, scene.lastScan().visited());
        }
    }

    @Test void streamedFacesWaitForBothResidencyAndStructuralReadiness() throws Exception {
        for (int axis = 0; axis < 3; axis++) for (int sign : new int[]{-1, 1}) {
            try (var world = new World()) {
                int[] xyz = {7, 7, 7};
                xyz[axis] = sign > 0 ? 15 : 0;
                var edge = new Cell(xyz[0], xyz[1], xyz[2]);
                xyz[axis] += sign;
                var far = new Cell(xyz[0], xyz[1], xyz[2]);
                var origin = new ChunkPos(0, 0, 0);
                var neighbor = ChunkPos.fromBlock(far.x(), far.y(), far.z());
                world.addChunk(origin, new Chunk());
                var scene = new Destruction(world, new PhysicsWorld(), PhysicalMaterials.DEFAULTS,
                        Destruction.Boundaries.STREAMED, 8);
                scene.setStructuralReady(origin, true);
                scene.place(edge, Blocks.WOOD, false);
                assertEquals(0, scene.detach());
                assertEquals(Set.of(neighbor), scene.lastScan().missing());
                assertEquals(1, scene.lastScan().deferredComponents());
                assertThrows(IllegalStateException.class, () -> scene.setStructuralReady(neighbor, true));
                world.addChunk(neighbor, new Chunk());
                assertEquals(0, scene.detach());
                assertEquals(0, scene.lastScan().visited());
                world.setBlock(far.x(), far.y(), far.z(), Blocks.STONE);
                long revision = world.editsVersion();
                scene.registerLoaded(far, true);
                scene.setStructuralReady(neighbor, true);
                assertEquals(0, scene.detach());
                assertTrue(scene.lastScan().missing().isEmpty());
                world.unloadChunk(neighbor);
                assertEquals(0, scene.detach());
                assertEquals(Set.of(neighbor), scene.lastScan().missing());
                assertEquals(2, scene.lastScan().visited());
                world.addChunk(neighbor, new Chunk());
                scene.setFoundation(far, false);
                assertEquals(0, scene.detach());
                assertEquals(revision, world.editsVersion());
                assertEquals(Blocks.STONE, world.getBlock(far.x(), far.y(), far.z()));
                scene.setStructuralReady(neighbor, true);
                assertEquals(2, scene.detach());
                assertTrue(scene.lastScan().missing().isEmpty());
            }
        }
    }

    @Test void replacementChunkRequiresNewAcknowledgmentAndCanReportAnEmptyNeighbor() throws Exception {
        try (var world = new World()) {
            var scene = new Destruction(world, new PhysicsWorld(), PhysicalMaterials.DEFAULTS,
                    Destruction.Boundaries.STREAMED, 8);
            var left = new ChunkPos(-1, 0, 0);
            var right = new ChunkPos(0, 0, 0);
            for (var chunk : List.of(left, right)) {
                world.addChunk(chunk, new Chunk());
                scene.setStructuralReady(chunk, true);
            }
            scene.place(at(-1), Blocks.STONE, true);
            scene.place(at(0), Blocks.WOOD, false);
            assertEquals(0, scene.detach());
            world.unloadChunk(left);
            world.setBlock(-1, 7, 7, Blocks.AIR);
            world.addChunk(left, new Chunk());
            long revision = world.editsVersion();
            assertEquals(0, scene.detach());
            assertEquals(Set.of(left), scene.lastScan().missing());
            scene.registerLoaded(at(-1), false);
            assertEquals(0, scene.detach());
            assertEquals(revision, world.editsVersion());
            scene.setStructuralReady(left, true);
            assertEquals(1, scene.detach());
            assertTrue(scene.cells().isEmpty());
        }
    }

    @Test void batchExplosionDoesNotPublishCutCellsAsDebris() throws Exception {
        try (var world = new World()) {
            var physics = new PhysicsWorld();
            var scene = new Destruction(world, physics);
            for (int x = 1; x <= 9; x++) scene.place(at(x), Blocks.WOOD, x == 1);
            scene.place(at(40), Blocks.STONE, true);
            assertEquals(0, scene.detach());
            assertEquals(3, scene.explosion(at(5).center(), 1.5f, 1));
            assertEquals(6, scene.lastScan().visited());
            assertEquals(Set.of(at(1), at(2), at(3), at(40)), scene.cells());
            assertEquals(1, physics.bodies.stream().filter(b -> b.children.size() == 3).count());
        }
    }

    @Test void cutOnlyWakesItsContactGraphAndBlastLeavesDistantSleepersAlone() throws Exception {
        try (var world = new World()) {
            var physics = new PhysicsWorld();
            var scene = new Destruction(world, physics);
            for (int x : new int[]{0, 30}) scene.place(at(x), Blocks.STONE, true);
            scene.detach();
            var near = new RigidBody(new Vector3f(.5f, 8.5f, 7.5f), new Vector3f(.5f), 1);
            var far = new RigidBody(new Vector3f(30.5f, 8.5f, 7.5f), new Vector3f(.5f), 1);
            physics.bodies.addAll(List.of(near, far));
            for (int i = 0; i < 120; i++) physics.step(1f / 120);
            assertTrue(near.sleeping && far.sleeping);
            scene.destroy(at(0));
            assertFalse(near.sleeping);
            assertTrue(far.sleeping);
            assertEquals(0, scene.lastScan().visited());
            scene.explosion(at(0).center(), 2, 5);
            assertTrue(far.sleeping);
            assertEquals(Set.of(at(30)), scene.cells());
        }
    }
}
