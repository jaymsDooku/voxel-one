package dev.jayms.physics;

import java.util.List;
import java.util.function.Consumer;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assertions.*;

class ContactCacheTest {
    private static PhysicsWorld resting() {
        var world = new PhysicsWorld();
        var floor = new RigidBody(new Vector3f(0, -.5f, 0), new Vector3f(2, .5f, 2), 0);
        var box = new RigidBody(new Vector3f(0, .5f, 0), new Vector3f(.5f), 1);
        world.bodies.addAll(List.of(floor, box));
        world.step(DT);
        assertEquals(1, world.contacts.patches.size());
        assertEquals(0, world.contacts.reused);
        return world;
    }

    private static ContactImpulse.Point loaded(PhysicsWorld world) {
        return world.contacts.patches.values().stream().flatMap(p -> p.points().stream())
                .filter(p -> p.load > 0).findFirst().orElseThrow();
    }

    @Test void reusesAndReducesExcessLoadWithoutLaunchingTheBox() {
        var world = resting();
        assertEquals(.2f, loaded(world).load, 1e-5);
        world.gravity.y = -6;
        world.step(DT);
        assertEquals(1, world.contacts.reused);
        assertEquals(.05f, loaded(world).load, 1e-5);
        assertEquals(0, world.bodies.get(1).velocity.length(), 1e-5);
    }

    @Test void evictsInvalidPairsAndNeverTransfersAcrossIdenticalReplacements() {
        List<Consumer<PhysicsWorld>> edits = List.of(
                w -> w.bodies.get(1).position.y += 3,
                w -> w.bodies.remove(0),
                w -> w.bodies.get(0).halfSize.y = .3f,
                w -> w.bodies.get(1).mask = 0,
                w -> w.bodies.get(1).trigger = true);
        for (var edit : edits) {
            var world = resting();
            edit.accept(world);
            world.step(DT);
            assertTrue(world.contacts.patches.isEmpty());
            assertEquals(0, world.contacts.reused);
        }
        var world = resting();
        world.bodies.get(0).halfSize.x = 3;
        world.step(DT);
        assertEquals(0, world.contacts.reused);
        world.bodies.set(1, new RigidBody(new Vector3f(0, .5f, 0), new Vector3f(.5f), 1));
        world.step(DT);
        assertEquals(0, world.contacts.reused);
    }

    @Test void firstKinematicContactWakesSleepingTargetInEitherOrder() {
        for (boolean reverse : new boolean[]{false, true}) {
            for (boolean rotating : new boolean[]{false, true}) {
                var world = new PhysicsWorld();
                world.gravity.zero();
                var pusher = new RigidBody(new Vector3f(-2, 0, 0), new Vector3f(.5f), 0);
                pusher.kinematic = true;
                var target = new RigidBody(new Vector3f(), new Vector3f(.5f), 1);
                world.bodies.addAll(reverse ? List.of(target, pusher) : List.of(pusher, target));
                for (int tick = 0; tick < 120; tick++) world.step(DT);
                assertTrue(target.sleeping);
                assertTrue(world.contacts.patches.isEmpty());

                if (rotating) {
                    pusher.position.x = -1;
                    pusher.angularVelocity.z = 2;
                } else {
                    pusher.velocity.x = 480;
                }
                world.step(DT);
                assertFalse(target.sleeping);
                assertTrue(target.velocity.x > 0);
                if (!rotating) {
                    assertEquals(528, target.velocity.x, .001);
                    assertEquals(3.3, target.position.x, .001);
                    assertEquals(2, pusher.position.x, .001);
                }
            }
        }
    }

    @Test void sleepingStackWakesThroughPreviousContactsBeforeGravity() {
        for (boolean remove : new boolean[]{false, true}) {
            var world = PhysicsFixtures.stack();
            for (int i = 0; i < 360; i++) world.step(DT);
            var boxes = List.copyOf(world.bodies.subList(1, 5));
            assertTrue(boxes.stream().allMatch(b -> b.sleeping));
            assertEquals(4, world.contacts.patches.size());
            if (remove) world.bodies.remove(0);
            else world.bodies.get(0).position.x += 6;
            world.step(DT);
            for (var b : boxes) {
                assertFalse(b.sleeping);
                assertTrue(b.velocity.y < -.15f);
            }
        }
    }

    @Test void restorePreservesNonzeroFrictionAndNormalLoadsAndTheirDigest() {
        var world = resting();
        world.bodies.get(1).velocity.x = .3f;
        world.step(DT);
        assertTrue(loaded(world).tangent.lengthSquared() > 0);
        var bytes = WorldState.encode(world, WorldState.ids(world));
        var restored = WorldState.decode(bytes);
        assertArrayEquals(bytes, WorldState.encode(restored, WorldState.ids(restored)));
        var altered = WorldState.decode(bytes);
        loaded(altered).load += 1;
        assertFalse(java.util.Arrays.equals(bytes, WorldState.encode(altered, WorldState.ids(altered))));
        for (int tick = 0; tick < 90; tick++) {
            world.step(DT);
            restored.step(DT);
            assertArrayEquals(WorldState.encode(world, WorldState.ids(world)),
                    WorldState.encode(restored, WorldState.ids(restored)));
        }
    }
}
