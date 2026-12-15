package dev.jayms.physics;

import java.util.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.PhysicsReplay.*;
import static org.junit.jupiter.api.Assertions.*;

class PhysicsReplayTest {
    private static RigidBody box(float x, float mass) {
        return new RigidBody(new Vector3f(x, 10, 0), new Vector3f(.1f), mass);
    }

    private static PhysicsReplay run(PhysicsWorld world, float change, int seed) {
        var replay = new PhysicsReplay(world, 5);
        var commands = new ArrayList<>(List.of(
                new Impulse(0, 2, 0, 1, .1f, 0, 0),
                new Impulse(0, 1, 1, 1, -.2f, 0, 0),
                new Impulse(0, 1, 0, 2, 0, .3f, 0),
                new Impulse(212, 1, 2, 3, change, 0, 0)));
        Collections.shuffle(commands, new Random(seed));
        commands.forEach(replay::submit);
        return replay;
    }

    @Test void replayEveryTickAcrossRenderCadences() {
        for (var world : List.of(PhysicsFixtures.stack(), PhysicsFixtures.bridge())) {
            var sensor = box(0, 0);
            sensor.trigger = true;
            var projectile = box(-1, 1);
            projectile.velocity.x = 240;
            int id = world.bodies.size();
            world.bodies.addAll(List.of(sensor, projectile));
            var reference = run(world, .2f, 0);
            var expected = new ArrayList<Tick>();
            for (int i = 0; i < PhysicsFixtures.TICKS; i++) {
                if (i == 179) reference = reference.snapshot().restore();
                expected.add(reference.step());
            }
            var first = expected.get(0).events();
            assertEquals(List.of(new Impulse(0, 1, 0, 2, 0, .3f, 0),
                    new Impulse(0, 1, 1, 1, -.2f, 0, 0),
                    new Impulse(0, 2, 0, 1, .1f, 0, 0),
                    new Trigger(id, id + 1, true), new Trigger(id, id + 1, false)), first);
            assertThrows(UnsupportedOperationException.class, first::clear);
            for (int fps : new int[]{30, 60, 144}) {
                var replay = run(world, .2f, fps);
                long previous = 0;
                int count = 0;
                for (int frame = 1; frame <= 3 * fps; frame++) {
                    long now = frame * 1_000_000_000L / fps;
                    var result = replay.advance(now - previous);
                    previous = now;
                    assertEquals(0, result.deferredTicks());
                    for (var tick : result.ticks()) assertEquals(expected.get(count++), tick, fps + " FPS");
                    if (frame == fps + 1) replay = replay.snapshot().restore();
                }
                assertEquals(360, count);
            }
            var changed = run(world, -.2f, 42);
            for (int i = 0; i < 212; i++) assertEquals(expected.get(i), changed.step());
            assertNotEquals(expected.get(212).hash(), changed.step().hash());
        }
    }

    @Test void deferredWorkAndFractionSurviveIndependentRestores() {
        var world = PhysicsFixtures.stack();
        var replay = new PhysicsReplay(world, 2);
        var reference = new PhysicsReplay(world, 1);
        world.bodies.clear();
        var frame = replay.advance(50_000_001);
        assertEquals(List.of(reference.step(), reference.step()), frame.ticks());
        assertEquals(4, frame.deferredTicks());
        assertEquals(120, frame.remainderUnits());
        var snapshot = replay.snapshot();
        replay.submit(new Impulse(2, 0, 0, 1, 1, 0, 0));
        var a = snapshot.restore();
        a.copyWorld().bodies.clear();
        var second = a.advance(0);
        assertEquals(2, second.deferredTicks());
        assertEquals(List.of(reference.step(), reference.step()), second.ticks());
        assertEquals(second, snapshot.restore().advance(0));
        assertNotEquals(second, replay.advance(0));
        assertEquals(0, a.advance(0).deferredTicks());
        assertEquals(1, a.advance(8_333_333).ticks().size());
    }

    @Test void restoreOverlapsAndBrokenJoints() {
        var world = new PhysicsWorld();
        world.gravity.zero();
        var sensor = box(0, 0);
        sensor.trigger = true;
        var body = box(0, 1);
        var anchor = box(2, 0);
        world.bodies.addAll(List.of(sensor, body, anchor));
        var d = new Constraints.Distance(body, anchor, 1, 0, true);
        var s = new Constraints.Spring(body, anchor, 1, 2, .2f);
        var h = new Constraints.Hinge(body, anchor, new Vector3f(), new Vector3f(), new Vector3f(1, 2, 3));
        d.breakForce = s.breakForce = h.breakForce = .01f;
        world.joints.addAll(List.of(d, s, h));
        var replay = new PhysicsReplay(world, 1);
        assertEquals(List.of(new Trigger(0, 1, true), new Break(0), new Break(1), new Break(2)),
                replay.step().events());
        var restored = replay.snapshot().restore();
        assertTrue(restored.copyWorld().joints.stream().allMatch(Constraints.Joint::broken));
        var next = restored.step();
        assertEquals(replay.step(), next);
        assertTrue(next.events().isEmpty());
        restored.submit(new Impulse(2, 0, 0, 1, 120, 0, 0));
        assertEquals(new Trigger(0, 1, false), restored.step().events().get(1));
    }

    @Test void liveJointAndLoadedBodyMatchDirectWorldStepping() {
        var world = new PhysicsWorld();
        world.iterations = 3;
        world.gravity.set(.2f, -2, .1f);
        world.wind.set(3, 2, 1);
        var anchor = box(-1, 0);
        var body = box(0, 3.1f);
        world.bodies.addAll(List.of(anchor, body));
        body.force.set(1, 2, 3);
        body.torque.set(.1f, -.1f, 0);
        body.sleeping = true;
        world.joints.add(new Constraints.Hinge(anchor, body, new Vector3f(.5f, 0, 0),
                new Vector3f(-.5f, 0, 0), new Vector3f(1, 2, 3)));
        world.joints.add(new Constraints.Spring(anchor, body, .9f, .1f, .2f));
        var replay = new PhysicsReplay(world, 1);
        for (int i = 0; i < 30; i++) {
            if (i == 12) replay = replay.snapshot().restore();
            world.step(PhysicsFixtures.DT);
            replay.step();
            var copy = replay.copyWorld();
            assertEquals(world.wind, copy.wind);
            assertEquals(body.rotation, copy.bodies.get(1).rotation);
            assertEquals(body.position, copy.bodies.get(1).position);
            assertEquals(body.velocity, copy.bodies.get(1).velocity);
        }
        world.joints.add(world.joints.get(0));
        assertThrows(IllegalArgumentException.class, () -> new PhysicsReplay(world, 1));
    }

    @Test void rejectInvalidInputs() {
        var world = PhysicsFixtures.stack();
        var replay = new PhysicsReplay(world, 2);
        assertThrows(IllegalArgumentException.class, () -> replay.advance(-1));
        assertThrows(ArithmeticException.class, () -> replay.advance(Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> new PhysicsReplay(world, 0));
        assertThrows(IllegalArgumentException.class, () -> new Impulse(1, 0, 0, 1, 0, Float.NaN, 0));
        for (int target : new int[]{-1, 0, 5})
            assertThrows(IllegalArgumentException.class, () -> replay.submit(new Impulse(0, 0, 0, target, 1, 0, 0)));
        var command = new Impulse(0, 0, 0, 1, 1, 0, 0);
        replay.submit(command);
        assertThrows(IllegalArgumentException.class, () -> replay.submit(new Impulse(0, 0, 0, 2, 2, 0, 0)));
        assertEquals(List.of(command), replay.step().events());
        assertThrows(IllegalArgumentException.class, () -> replay.submit(command));
        world.joints.add(new Constraints.Joint() {
            public void solve(float dt) {}
            public boolean broken() { return false; }
        });
        assertThrows(IllegalArgumentException.class, () -> new PhysicsReplay(world, 1));
    }
}
