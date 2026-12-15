package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.physics.VoxelStructures.Cell;
import java.util.List;
import java.util.function.Consumer;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assertions.*;

class LoadedColliderTest {
    private final World world = new World();
    private final PhysicsWorld physics = new PhysicsWorld();
    private final Destruction scene = new Destruction(world, physics);
    private final Chunk chunk = new Chunk();
    private final Cell cell = new Cell(2, 3, 4);

    LoadedColliderTest() {
        world.addChunk(new ChunkPos(0, 0, 0), chunk);
        load(Blocks.STONE);
    }

    private void load(int type) {
        chunk.setBlock(2, 3, 4, type);
        scene.registerLoaded(cell, true);
    }

    @AfterEach void close() throws Exception { world.close(); }

    @Test void unchangedSkipsScanButFoundationChangesReachDetach() {
        var body = physics.bodies.get(0);
        long version = world.editsVersion();
        assertEquals(0, scene.detach());
        physics.step(DT);
        scene.registerLoaded(new Cell(2, 3, 4), true);
        assertEquals(0, scene.detach());
        assertEquals(0, scene.lastScan().visited());
        scene.registerLoaded(cell, false);
        scene.registerLoaded(cell, true);
        assertEquals(0, scene.detach());
        assertEquals(1, scene.lastScan().visited());
        scene.registerLoaded(cell, false);
        assertEquals(List.of(body), physics.bodies);
        assertEquals(version, world.editsVersion());
        assertEquals(1, scene.detach());
        assertEquals(Blocks.AIR, world.getBlock(2, 3, 4));
    }

    @Test void explicitPlaceStillEditsAndReplaces() {
        var body = physics.bodies.get(0);
        long version = world.editsVersion();
        scene.place(cell, Blocks.STONE, true);
        assertEquals(version + 1, world.editsVersion());
        assertNotSame(body, physics.bodies.get(0));
    }

    @Test void changedDepthAndNonSolids() {
        for (int empty : new int[]{Blocks.AIR, Blocks.WATER}) {
            load(Blocks.STONE);
            var full = physics.bodies.get(0);
            load(Blocks.piece(Blocks.STONE, 1));
            var piece = physics.bodies.get(0);
            assertNotSame(full, piece);
            assertEquals(new Vector3f(.25f), piece.halfSize);
            assertEquals(new Vector3f(2.25f, 3.25f, 4.25f), piece.position);
            scene.registerLoaded(cell, true);
            assertEquals(List.of(piece), physics.bodies);
            load(empty);
            assertTrue(physics.bodies.isEmpty());
            assertTrue(scene.cells().isEmpty());
            assertEquals(empty, world.getBlock(2, 3, 4));
        }
    }

    @Test void staleBodiesAreReplaced() {
        List<Consumer<RigidBody>> edits = List.of(
                b -> b.position.x++, b -> b.halfSize.y++, b -> b.rotation.rotateX(.1f),
                b -> b.material++, b -> b.friction++, b -> b.restitution++, b -> b.staticFriction++,
                b -> b.rollingResistance++, b -> b.layer++, b -> b.mask++, b -> b.trigger = true,
                b -> b.kinematic = true, b -> b.velocity.x++, b -> b.angularVelocity.z++,
                b -> b.force.y++, b -> b.torque.z++, b -> b.inverseInertia.x++, physics.bodies::remove);
        for (var edit : edits) {
            var old = physics.bodies.get(0);
            edit.accept(old);
            scene.registerLoaded(cell, true);
            assertEquals(1, physics.bodies.size());
            assertNotSame(old, physics.bodies.get(0));
        }
    }

    @Test void onlyRealChangesWakeRestingContacts() {
        var support = physics.bodies.get(0);
        var box = new RigidBody(new Vector3f(2.5f, 4.5f, 4.5f), new Vector3f(.5f), 1);
        physics.bodies.add(box);
        for (int i = 0; i < 120; i++) physics.step(DT);
        assertTrue(box.sleeping);
        var patch = physics.contacts.patches.values().iterator().next();
        scene.registerLoaded(cell, true);
        assertEquals(List.of(support, box), physics.bodies);
        assertSame(patch, physics.contacts.patches.values().iterator().next());
        assertTrue(box.sleeping);
        load(Blocks.WOOD);
        assertFalse(physics.bodies.contains(support));
        assertEquals(Blocks.WOOD, physics.bodies.get(1).material);
        assertFalse(box.sleeping);
        assertTrue(physics.contacts.patches.isEmpty());
    }
}
