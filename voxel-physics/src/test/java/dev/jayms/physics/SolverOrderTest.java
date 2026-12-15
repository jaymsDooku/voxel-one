package dev.jayms.physics;

import java.util.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assertions.*;

class SolverOrderTest {
    private final PhysicsWorld world = new PhysicsWorld();

    private RigidBody box(float x, float mass) {
        var b = new RigidBody(new Vector3f(x, 0, 0), new Vector3f(.5f), mass);
        b.restitution = 0;
        world.bodies.add(b);
        return b;
    }

    @Test void equalTimeImpactsKeepLaterPairFirstAcrossStaticPrefix() {
        world.gravity.zero();
        box(0, 0);
        box(0, 0);
        var mover = box(1.5f, 1);
        mover.velocity.x = -120;
        var diagnostics = new PhysicsDiagnostics();
        world.step(DT, diagnostics, 0);
        var first = diagnostics.latest().samples().get(0);
        assertEquals(1, first.a());
        assertEquals(2, first.b());
        assertEquals(1, diagnostics.latest().ccdImpacts());
        assertEquals(1, mover.position.x, .0001);
    }

    @Test void sleepingBodyWakesBetweenKinematicAndLaterStatic() {
        world.gravity.zero();
        var driver = box(-1.5f, 1);
        driver.kinematic = true;
        driver.velocity.x = 120;
        var sleeper = box(0, 1);
        sleeper.sleeping = true;
        box(1.4f, 0);
        var diagnostics = new PhysicsDiagnostics();
        world.step(DT, diagnostics, 0);
        assertFalse(sleeper.sleeping);
        assertTrue(diagnostics.latest().samples().stream().anyMatch(c -> c.a() == 0 && c.b() == 1));
        assertTrue(diagnostics.latest().samples().stream().anyMatch(c -> c.a() == 1 && c.b() == 2));
    }

    @Test void jointCanChangeOrderAndWeightsBetweenPasses() {
        world.gravity.zero();
        var wall = box(0, 0);
        var moving = box(.8f, 1);
        moving.kinematic = true;
        world.joints.add(new Constraints.Joint() {
            int passes;
            public boolean broken() { return false; }
            public void beginStep() { Collections.reverse(world.bodies); }
            public void solve(float dt) {
                if (passes++ == 0) {
                    Collections.reverse(world.bodies);
                    moving.kinematic = false;
                }
            }
        });
        var diagnostics = new PhysicsDiagnostics();
        world.step(DT, diagnostics, 0);
        assertEquals(List.of(wall, moving), world.bodies);
        assertTrue(moving.position.x > .99f);
        assertEquals(0, diagnostics.latest().samples().get(0).a());
    }

    @Test void triggerPairsAreUniqueAndRemovingLastTriggersEmitsExits() {
        for (int i = 0; i < 12; i++) box(0, 0).trigger = (i % 2 == 1);
        world.bodies.get(2).mask = 0;
        var expected = new HashSet<PhysicsWorld.Overlap>();
        for (int i = 0; i < 12; i++) for (int j = i+1; j < 12; j++) {
            var a = world.bodies.get(i);
            var b = world.bodies.get(j);
            if ((a.trigger || b.trigger) && a.interacts(b)) expected.add(new PhysicsWorld.Overlap(a, b));
        }
        world.step(DT);
        assertEquals(expected, world.overlaps());
        assertEquals(expected, world.entered());
        world.bodies.removeIf(b -> b.trigger);
        world.step(DT);
        assertEquals(expected, world.exited());
        assertTrue(world.overlaps().isEmpty());
        world.step(DT);
        assertTrue(world.exited().isEmpty());
    }

    @Test void invalidStaticPrefixStillFailsBeforeMotion() {
        box(0, 0).halfSize.x = 1e7f;
        var moving = box(0, 1);
        moving.velocity.x = 5;
        assertThrows(IllegalArgumentException.class, () -> world.step(DT));
        assertEquals(0, moving.position.x);
    }
}
