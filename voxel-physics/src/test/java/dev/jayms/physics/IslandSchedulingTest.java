package dev.jayms.physics;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assertions.*;

class IslandSchedulingTest {
    private static final float MAX_ERROR = .01f; // metres, including both sides of each transition

    static RigidBody box(float x, float y, float mass) {
        return new RigidBody(new Vector3f(x, y, 0), new Vector3f(.5f), mass);
    }

    static PhysicsDiagnostics.Work tick(PhysicsWorld w) {
        var d = new PhysicsDiagnostics();
        w.step(DT, d, 0);
        return d.latest().work();
    }

    @Test void nearestJointMemberWinsWithHysteresisAndStaticFloorDoesNotBridge() {
        var w = new PhysicsWorld();
        w.gravity.zero();
        var a = box(0, 0, 1);
        var b = box(40, 0, 1);
        var floor = box(0, -1, 0);
        floor.halfSize.x = 60;
        w.bodies.addAll(List.of(floor, a, b, box(50, 0, 1)));
        w.joints.add(new Constraints.Distance(b, a, 40, 0, false));
        float[] distances = {0, 13, 15, 31, 33, 31, 29, 13, 11};
        int[] passes = {10, 10, 7, 7, 4, 4, 7, 7, 10};
        w.focus(new Vector3f());
        w.step(DT);
        for (int i = 0; i < distances.length; i++) {
            w.focus(new Vector3f(-distances[i], 0, 0));
            var work = tick(w);
            assertEquals(2, work.near() + work.middle() + work.far());
            assertEquals(passes[i] + 4, work.passes());
        }
        assertThrows(IllegalArgumentException.class, () -> w.focus(new Vector3f(Float.NaN)));
        w.focus(null);
        assertEquals(0, tick(w).passes());
    }

    @Test void supportChangesAndJointEditsWakeEntireLinkedGroupOnly() {
        List<Consumer<PhysicsWorld>> changes = List.of(
                w -> w.bodies.remove(0),
                w -> w.bodies.get(0).position.y -= 1,
                w -> w.bodies.get(0).halfSize.y *= .5f,
                w -> w.bodies.get(0).mask = 0,
                w -> w.bodies.get(1).force.x = 1,
                w -> w.bodies.get(1).impulse(new Vector3f(.1f, 0, 0)),
                w -> w.bodies.add(box(3, 1.4f, 0)),
                w -> w.joints.clear());
        for (var change : changes) {
            var w = new PhysicsWorld();
            var a = box(0, .5f, 1);
            var b = box(3, .5f, 1);
            var c = box(6, .5f, 1);
            var other = box(9, .5f, 1);
            for (var body : List.of(a,b,c,other))
                w.bodies.addAll(List.of(box(body.position.x, -.5f, 0), body));
            w.joints.add(new Constraints.Distance(a, b, 3, 0, false));
            w.joints.add(new Constraints.Distance(b, c, 3, 0, false));
            w.focus(new Vector3f(-50, 0, 0));
            for (int i = 0; i < 120; i++) w.step(DT);
            assertEquals(2, tick(w).skipped());
            change.accept(w);
            var work = tick(w);
            assertEquals(3, work.wakes());
            assertFalse(a.sleeping || b.sleeping || c.sleeping);
            assertTrue(other.sleeping);
        }
    }

    @Test void remoteSupportsGetFewerPassesAndForcesStillIntegrateEveryTick() {
        var w = new PhysicsWorld();
        var b = box(0, .5f, 1);
        w.bodies.addAll(List.of(box(0, -.5f, 0), b));
        w.focus(new Vector3f(100, 0, 0));
        w.step(DT);
        var d = new PhysicsDiagnostics();
        w.step(DT, d, 1);
        assertEquals(4, d.latest().work().passes());
        assertEquals(4, d.latest().contactVisits() - d.latest().ccdImpacts());
        b.force.y = 36;
        assertEquals(w.iterations, tick(w).passes());
        assertEquals(.1f, b.velocity.y, .0001f);
        assertEquals(0, b.force.length());
    }

    @Test void newObstacleOnEnablingSchedulingWakesExistingSleeper() {
        var w = new PhysicsWorld();
        w.gravity.zero();
        var b = box(0, 0, 1);
        w.bodies.add(b);
        for (int i = 0; i < 100; i++) w.step(DT);
        assertTrue(b.sleeping);
        w.focus(new Vector3f(100, 0, 0));
        w.bodies.add(box(.8f, 0, 0));
        assertEquals(1, tick(w).wakes());
        assertFalse(b.sleeping);
        assertTrue(b.position.x < -.19f);
    }

    @Test void fastDistantImpactAndTriggerAreNeverSkipped() {
        var w = new PhysicsWorld();
        w.gravity.zero();
        w.focus(new Vector3f(100, 0, 0));
        var target = box(0, 0, 1);
        var linked = box(0, 3, 1);
        w.bodies.addAll(List.of(target, linked));
        w.joints.add(new Constraints.Distance(target, linked, 3, 0, false));
        for (int tick = 0; tick < 100; tick++) w.step(DT);
        assertTrue(linked.sleeping);
        var pusher = box(-4, 0, 0);
        pusher.kinematic = true;
        pusher.velocity.x = 720;
        var trigger = box(-2, 0, 0);
        trigger.trigger = true;
        w.bodies.addAll(List.of(pusher, trigger));
        assertEquals(w.iterations, tick(w).passes());
        assertTrue(target.position.x > 0);
        assertFalse(linked.sleeping);
        assertFalse(w.entered().isEmpty());
        assertEquals(w.entered(), w.exited());
    }

    private static PhysicsWorld suspended(boolean hinge) {
        var w = new PhysicsWorld();
        var anchor = box(0, 10, 0);
        var load = box(0, 8, 1);
        w.bodies.addAll(List.of(anchor, load));
        w.joints.add(hinge ? new Constraints.Hinge(anchor, load,
                new Vector3f(0, -1, 0), new Vector3f(0, 1, 0), new Vector3f(0, 0, 1))
                : new Constraints.Distance(anchor, load, 2, 0, true));
        w.focus(new Vector3f(60, 0, 0));
        for (int i = 0; i < 240; i++) w.step(DT);
        assertTrue(load.sleeping);
        assertEquals(1, tick(w).skipped());
        return w;
    }

    @Test void changingSleepingJointStrengthWakesAndBreaksEvenAcrossSnapshot() {
        for (boolean hinge : new boolean[]{false, true}) {
            var w = suspended(hinge);
            var joint = w.joints.get(0);
            if (joint instanceof Constraints.Hinge h) h.breakForce = 1;
            else ((Constraints.Distance) joint).breakForce = 1;
            var replay = new PhysicsReplay(w, 5);
            var restored = replay.snapshot().restore();
            var work = tick(w);
            assertEquals(1, work.wakes());
            assertEquals(w.iterations, work.passes());
            assertTrue(joint.broken());
            assertTrue(w.bodies.get(1).velocity.y < 0);
            var first = replay.step();
            assertEquals(List.of(new PhysicsReplay.Break(0)), first.events());
            assertEquals(first, restored.step());
            for (int i = 0; i < 36; i++) assertEquals(replay.step(), restored.step());
        }
    }

    @Test void disablingSchedulingPreservesWakeOnAnchorEdits() {
        for (boolean remove : new boolean[]{false, true}) {
            var w = suspended(false);
            w.focus(null);
            if (remove) w.joints.clear();
            else w.bodies.get(0).position.y += 2;
            w.step(DT);
            var load = w.bodies.get(1);
            assertFalse(load.sleeping);
            assertTrue(remove ? load.position.y < 8 : load.position.y > 8);
        }
    }

    @Test void changedMotorAndUnknownJointsGetFullWork() {
        var w = new PhysicsWorld();
        w.gravity.zero();
        w.focus(new Vector3f(100, 0, 0));
        var a = box(0, 0, 0);
        var b = box(0, 0, 1);
        a.mask = 0;
        w.bodies.addAll(List.of(a, b));
        var lift = new TravelJoint(TravelJoint.Kind.SLIDER, a, b, new Vector3f(), new Vector3f(),
                new Vector3f(0, 1, 0), -1, 1).motor(100, 1, 100);
        w.joints.add(lift);
        for (int tick = 0; tick < 100; tick++) w.step(DT);
        lift.target(.5f);
        assertEquals(w.iterations, tick(w).passes());
        assertTrue(b.velocity.y > 0);
        w.joints.clear();
        int[] calls = {0};
        w.joints.add(new Constraints.Joint() {
            public void solve(float dt) { calls[0]++; }
            public boolean broken() { return false; }
        });
        assertEquals(w.iterations, tick(w).passes());
        assertEquals(w.iterations, calls[0]);
    }

    static PhysicsWorld route() {
        var w = new PhysicsWorld();
        for (int x : new int[]{-4, 4}) {
            var stack = PhysicsFixtures.stack();
            for (var body : stack.bodies) body.position.x += x;
            w.bodies.addAll(stack.bodies);
        }
        for (int i = 0; i < 600; i++) w.step(DT);
        for (int x : new int[]{-4, 4}) {
            var anchor = box(x, 8, 0);
            var upper = box(x, 6.5f, 1);
            var lower = box(x, 5, 1);
            lower.velocity.x = .35f;
            w.bodies.addAll(List.of(anchor, upper, lower));
            w.joints.add(new Constraints.Distance(anchor, upper, 1.5f, 0, false));
            w.joints.add(new Constraints.Distance(upper, lower, 1.5f, 0, false));
        }
        return w;
    }

    @Test void roundTripRouteStaysWithinOneCentimetreEveryTick() {
        var w = route();
        var full = WorldState.decode(WorldState.encode(w, WorldState.ids(w)));
        float error = 0, jump = 0;
        int passes = 0, changes = 0;
        var d = new PhysicsDiagnostics();
        int previous = 0;
        for (int i = 0; i <= 480; i++) {
            float x = (240 - Math.abs(i - 240)) * .2f;
            w.focus(new Vector3f(x, 4, 0));
            w.step(DT, d, i);
            full.step(DT);
            var work = d.latest().work();
            passes += work.passes();
            assertEquals(2, work.skipped());
            int band = 10 * work.near() + work.middle();
            if (i > 0 && band != previous) changes++;
            previous = band;
            for (int j = 0; j < w.bodies.size(); j++) {
                var a = w.bodies.get(j);
                var b = full.bodies.get(j);
                error = Math.max(error, a.position.distance(b.position));
                jump = Math.max(jump, new Vector3f(a.position).sub(a.previous)
                        .distance(new Vector3f(b.position).sub(b.previous)));
            }
        }
        System.out.printf(Locale.ROOT, "route ticks=481 changes=%d peak_m=%.8f step_delta_m=%.8f passes=%d%n",
                changes, error, jump, passes);
        assertTrue(changes >= 8);
        assertTrue(error < MAX_ERROR && jump < MAX_ERROR);
        assertTrue(passes < 481 * w.iterations * 2);
    }

    @Test void snapshotRestoresHysteresisSleepAndWakeDeterministically() {
        var w = route();
        w.focus(new Vector3f(50, 4, 0));
        for (int i = 0; i < 120; i++) w.step(DT);
        w.focus(new Vector3f(35, 4, 0));
        w.step(DT);
        var replay = new PhysicsReplay(w, 5);
        replay.submit(new PhysicsReplay.Impulse(10, 1, 1, 4, .2f, 0, 0));
        var observer = new PhysicsDiagnostics();
        replay.diagnostics(observer);
        for (int i = 0; i < 5; i++) replay.step();
        assertEquals(4, observer.latest().work().far());
        var restored = replay.snapshot().restore();
        for (int i = 0; i < 60; i++) assertEquals(replay.step(), restored.step());
    }
}
