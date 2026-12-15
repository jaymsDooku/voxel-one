package dev.jayms.physics;

import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.physics.VoxelStructures.Cell;
import java.io.StringReader;
import java.util.List;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VoxelCompoundTest {
    private static final float DT = 1f / 120;
    private static final Cell O = new Cell(0, 0, 0), X = new Cell(1, 0, 0), Y = new Cell(0, 1, 0);

    private static RigidBody shape(boolean reverse, boolean mixed) throws Exception {
        var registry = PhysicalMaterials.withOverrides(new StringReader(
                "material.timber.density=1 kg/m3\nmaterial.stone.density=2 kg/m3"));
        try (var world = new World()) {
            var physics = new PhysicsWorld();
            var scene = new Destruction(world, physics, registry);
            for (var cell : reverse ? List.of(Y, X, O) : List.of(O, X, Y))
                scene.place(cell, mixed && cell.equals(X) ? Blocks.STONE : Blocks.WOOD, false);
            assertEquals(3, scene.detach());
            assertEquals(1, physics.bodies.size());
            assertEquals(0, scene.detach());
            return physics.bodies.get(0);
        }
    }

    private static void close(Vector3f expected, Vector3f actual) {
        assertEquals(0, expected.distance(actual), 1e-5);
    }

    @Test void massCenterAndFullTensorFromPhysicalVolumes() throws Exception {
        var body = shape(false, false);
        assertEquals(3, 1 / body.inverseMass, 1e-5);
        close(new Vector3f(5f / 6, 5f / 6, .5f), body.position);
        // Multiply the analytic inertia columns by I^-1. Ixy is positive.
        close(new Vector3f(1, 0, 0), body.inverseInertiaWorld(new Vector3f(7f / 6, 1f / 3, 0)));
        close(new Vector3f(0, 1, 0), body.inverseInertiaWorld(new Vector3f(1f / 3, 7f / 6, 0)));
        close(new Vector3f(0, 0, 1), body.inverseInertiaWorld(new Vector3f(0, 0, 11f / 6)));
        var mixed = shape(false, true);
        assertEquals(4, 1 / mixed.inverseMass);
        close(new Vector3f(1, .75f, .5f), mixed.position);
        assertEquals(2, mixed.children.get(2).massKg());
        assertThrows(UnsupportedOperationException.class, mixed.children::clear);
    }

    @Test void rotatedPointImpulseUsesCrossTerms() throws Exception {
        var body = shape(false, false);
        body.rotation.rotationXYZ(.27f, -.43f, .56f);
        var impulse = new Vector3f(1, 0, 0).rotate(body.rotation);
        body.impulseAt(impulse, body.anchor(new Vector3f(0, 0, 1)));
        close(new Vector3f(impulse).div(3), body.velocity);
        close(new Vector3f(-4f / 15, 14f / 15, 0).rotate(body.rotation), body.angularVelocity);
    }

    @Test void fastProbeRayAndTriggerDistinguishGapFromArm() throws Exception {
        for (float angle : new float[]{0, .73f}) for (boolean gap : new boolean[]{true, false})
            for (boolean sensor : new boolean[]{true, false}) {
                var body = shape(false, false);
                body.rotation.rotationZ(angle);
                body.kinematic = true;
                body.trigger = sensor;
                var start = body.anchor(new Vector3f(gap ? 2f / 3 : -1f / 3, 2f / 3, -2));
                var probe = new RigidBody(start, new Vector3f(.05f), 1);
                probe.velocity.z = 480;
                var world = new PhysicsWorld();
                world.gravity.zero();
                world.bodies.addAll(List.of(probe, body));
                assertTrue(body.bounds().ray(start, new Vector3f(0, 0, 1), 4) != null);
                probe.layer = 2;
                var ray = world.raycast(start, new Vector3f(0, 0, 1), 4, 1);
                if (gap) assertNull(ray);
                else assertSame(body, ray.body());
                world.step(DT);
                assertEquals(sensor && !gap, !world.entered().isEmpty());
                assertEquals(world.entered(), world.exited());
                if (gap || sensor) assertEquals(start.z + 4, probe.position.z, 1e-5);
                else assertTrue(probe.velocity.z < 0);
            }
    }

    @Test void characterAndDiscreteProbeCanOccupyRotatedGap() throws Exception {
        var body = shape(false, false);
        body.rotation.rotationZ(.41f);
        body.kinematic = true;
        var gap = body.anchor(new Vector3f(2f / 3, 2f / 3, 0));
        var probe = new RigidBody(gap, new Vector3f(.1f), 1);
        var world = new PhysicsWorld();
        world.gravity.zero();
        world.bodies.addAll(List.of(body, probe));
        world.step(DT);
        assertTrue(world.contacts.patches.isEmpty());
        close(gap, probe.position);
        world.bodies.remove(probe);
        var character = new CharacterController(new Vector3f(gap).add(0, -.1f, -1));
        character.height = character.radius = .2f;
        character.step(world, .1f, new Vector3f(0, 0, 20), false);
        assertTrue(character.position.z > gap.z + .6f);
    }

    @Test void offsetChildImpactTransfersMomentumToWholeAssembly() throws Exception {
        for (boolean reverse : new boolean[]{false, true}) {
            var body = shape(false, false);
            var probe = new RigidBody(new Vector3f(1.5f, .5f, -1), new Vector3f(.05f), 1);
            probe.velocity.z = 240;
            probe.friction = 0;
            var world = new PhysicsWorld();
            world.gravity.zero();
            world.bodies.addAll(reverse ? List.of(probe, body) : List.of(body, probe));
            world.step(DT);
            assertTrue(body.velocity.z > 0);
            assertTrue(body.angularVelocity.length() > 1);
            assertEquals(240, probe.velocity.z + body.velocity.z / body.inverseMass, 1e-3);
            world.step(DT);
            assertEquals(1, body.box(0).position.distance(body.box(1).position), 1e-5);
        }
    }

    @Test void twoCompoundsCanShareBoundsUntilArmsTouch() throws Exception {
        var a = shape(false, false);
        var b = shape(false, true);
        b.position.add(1.05f, 1.05f, 0);
        var world = new PhysicsWorld();
        world.gravity.zero();
        world.bodies.addAll(List.of(a, b));
        assertTrue(a.bounds().overlaps(b.bounds()));
        world.step(DT);
        assertTrue(world.contacts.patches.isEmpty());
        b.position.x -= .1f;
        world.step(DT);
        assertFalse(world.contacts.patches.isEmpty());
        assertTrue(a.velocity.isFinite() && b.velocity.isFinite());
    }

    @Test void snapshotImmediatelyAfterDetachingOccupiedSupports() throws Exception {
        try (var voxels = new World()) {
            var world = new PhysicsWorld();
            var scene = new Destruction(voxels, world);
            scene.place(O, Blocks.WOOD, false);
            scene.place(X, Blocks.WOOD, false);
            scene.place(new Cell(5, 0, 0), Blocks.STONE, true);
            for (int x : new int[]{0, 5}) {
                world.bodies.add(new RigidBody(new Vector3f(x + .5f, 1.5f, .5f), new Vector3f(.4f, .5f, .4f), 1));
                var sensor = new RigidBody(new Vector3f(x + .5f, .5f, .5f), new Vector3f(.1f), 0);
                sensor.trigger = true;
                world.bodies.add(sensor);
            }
            world.step(DT);
            assertEquals(2, world.contacts.patches.size());
            assertEquals(2, world.overlaps().size());
            assertEquals(2, scene.detach());
            var replay = new PhysicsReplay(world, 4);
            var restored = replay.snapshot().restore();
            var copy = restored.copyWorld();
            assertEquals(1, copy.contacts.patches.size());
            assertEquals(1, copy.overlaps().size());
            assertEquals(1, world.overlaps().size());
            assertEquals(replay.step(), restored.step());
        }
    }

    @Test void triggerTracksGapsButNotContinuousChildHandoffs() throws Exception {
        for (boolean gap : new boolean[]{true, false}) try (var voxels = new World()) {
            var world = new PhysicsWorld();
            world.gravity.zero();
            var scene = new Destruction(voxels, world);
            for (int x = 0; x < 3; x++) {
                scene.place(new Cell(x, 0, 0), Blocks.WOOD, false);
                if (x != 1) scene.place(new Cell(x, 1, 0), Blocks.WOOD, false);
            }
            assertEquals(5, scene.detach());
            var sensor = world.bodies.get(0);
            sensor.trigger = sensor.kinematic = true;
            var probe = new RigidBody(new Vector3f(.5f, gap ? 1.5f : .5f, .5f), new Vector3f(.05f), 1);
            world.bodies.add(probe);
            world.step(DT);
            assertEquals(1, world.overlaps().size());
            probe.velocity.x = 240;
            world.step(DT);
            assertEquals(2.5f, probe.position.x, 1e-5);
            assertEquals(1, world.overlaps().size());
            assertEquals(gap ? 1 : 0, world.entered().size());
            assertEquals(gap ? 1 : 0, world.exited().size());
        }
    }

    private static byte[] encode(PhysicsWorld world) {
        return WorldState.encode(world, WorldState.ids(world));
    }

    private static PhysicsWorld supported(boolean reverse) throws Exception {
        var world = new PhysicsWorld();
        var body = shape(reverse, true);
        body.rotation.rotationY(.46f);
        body.position.y -= .01f;
        world.bodies.add(new RigidBody(new Vector3f(0, -.5f, 0), new Vector3f(4, .5f, 4), 0));
        world.bodies.add(body);
        for (int i = 0; i < 20; i++) world.step(DT);
        return world;
    }

    @Test void stableChildIdsAndReplayThroughRotatedContacts() throws Exception {
        var world = supported(false);
        assertEquals(2, world.contacts.patches.size());
        var bytes = encode(world);
        assertArrayEquals(bytes, encode(supported(true)));
        var restored = WorldState.decode(bytes);
        assertArrayEquals(bytes, encode(restored));
        var first = new PhysicsReplay(world, 4);
        var second = new PhysicsReplay(restored, 4).snapshot().restore();
        for (int tick = 0; tick < 120; tick++) {
            if (tick == 30) {
                var command = new PhysicsReplay.Impulse(30, 0, 0, 1, .1f, 2, .2f);
                first.submit(command);
                second.submit(command);
            }
            assertEquals(first.step(), second.step());
        }
    }
}
