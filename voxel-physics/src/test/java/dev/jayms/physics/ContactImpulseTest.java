package dev.jayms.physics;

import java.util.List;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ContactImpulseTest {
    private static RigidBody box(Vector3f half, float mass) {
        var body = new RigidBody(new Vector3f(), half, mass);
        body.friction = body.restitution = 0;
        return body;
    }

    private record Totals(Vector3f momentum, Vector3f angular, float energy) {}

    private static Totals totals(RigidBody... bodies) {
        var momentum = new Vector3f();
        var angular = new Vector3f();
        float energy = 0;
        for (var body : bodies) {
            var p = new Vector3f(body.velocity).div(body.inverseMass);
            var local = body.rotation.transformInverse(new Vector3f(body.angularVelocity));
            var spin = body.rotation.transform(local.div(body.inverseInertia));
            momentum.add(p);
            angular.add(new Vector3f(body.position).cross(p)).add(spin);
            energy += .5f * (body.velocity.dot(p) + body.angularVelocity.dot(spin));
        }
        return new Totals(momentum, angular, energy);
    }

    private static void conserved(Totals before, Totals after) {
        assertEquals(0, before.momentum.distance(after.momentum), 1e-4);
        assertEquals(0, before.angular.distance(after.angular), 1e-4);
        assertTrue(after.energy < before.energy);
    }

    private static float impact(float height, boolean reverse, boolean overlap) {
        var world = new PhysicsWorld();
        world.gravity.zero();
        var a = box(new Vector3f(.1f), 1);
        var b = box(new Vector3f(.5f), 2);
        a.position.set(overlap ? -.59995f : -.65f, height, 0);
        a.velocity.x = 12;
        world.bodies.addAll(reverse ? List.of(b, a) : List.of(a, b));
        var before = totals(a, b);
        world.step(1f / 120);
        var after = totals(a, b);
        conserved(before, after);
        System.out.printf("impact y=%.2f reverse=%s overlap=%s spinZ=%.6f E=%.6f%n",
                height, reverse, overlap, b.angularVelocity.z, after.energy);
        return b.angularVelocity.z;
    }

    @Test void centeredAndMirroredImpacts() {
        for (boolean overlap : new boolean[]{false, true}) {
            float spin = impact(.35f, false, overlap);
            assertTrue(spin < -1);
            for (boolean reverse : new boolean[]{false, true}) {
                assertEquals(0, impact(0, reverse, overlap), 1e-5);
                assertEquals(spin, impact(.35f, reverse, overlap), .001);
                assertEquals(-spin, impact(-.35f, reverse, overlap), .001);
            }
        }
    }

    @Test void spinningUnequalRotatedBoxesConserveMomentumWithFriction() {
        var a = box(new Vector3f(.3f, .2f, .1f), 2);
        var b = box(new Vector3f(.7f, .4f, .5f), 5);
        a.rotation.rotationX(.6f);
        b.rotation.rotationX(-.2f);
        a.position.set(-1, .15f, 0);
        a.velocity.set(4, 2, .5f);
        a.angularVelocity.set(.1f, .5f, 2);
        b.angularVelocity.z = -.5f;
        a.friction = b.friction = .7f;
        var before = totals(a, b);
        ContactImpulse.resolve(a, b, new Vector3f(-1, 0, 0));
        conserved(before, totals(a, b));
        assertTrue(b.velocity.y > 0);
        assertTrue(Math.abs(b.angularVelocity.y) > .01f);
    }

    @Test void tiltedCornerImpulseMatchesLocalPrincipalMoments() {
        var floor = box(new Vector3f(3, .5f, 3), 0);
        var body = box(new Vector3f(.7f, .4f, .2f), 2);
        body.rotation.rotationXYZ(.4f, .1f, .3f);
        body.velocity.y = -3;
        var up = new Vector3f(0, 1, 0);
        var localUp = body.rotation.transformInverse(new Vector3f(up));
        var corner = new Vector3f(body.halfSize);
        for (int i = 0; i < 3; i++) if (localUp.get(i) > 0) corner.setComponent(i, -corner.get(i));
        body.position.y = .5f - corner.dot(localUp);
        var lever = corner.cross(localUp);
        var delta = new Vector3f(lever).mul(body.inverseInertia);
        float impulse = 3 / (body.inverseMass + lever.dot(delta));
        ContactImpulse.resolve(body, floor, up);
        assertEquals(-3 + impulse / 2, body.velocity.y, 1e-5);
        assertEquals(0, body.rotation.transform(delta.mul(impulse)).distance(body.angularVelocity), 1e-5);
    }

    @Test void skewSupportEdgesMeetAwayFromTheirMidpoints() {
        var a = box(new Vector3f(2, .1f, .1f), 1);
        var b = box(new Vector3f(2, .1f, .1f), 1);
        float angle = (float) Math.PI / 4;
        b.rotation.rotationX(angle).rotateZ(2 * angle).rotateX(angle);
        var normal = new Vector3f(0, -1, 1).normalize();
        a.position.set(normal).mul(.2f * (float) Math.sqrt(2)).add(.5f, .4f, .4f);
        var expected = new Vector3f(0, .3f, .5f);
        assertEquals(0, ContactPatch.points(a, b, normal).get(0).distance(expected), 1e-5);
        assertEquals(0, ContactPatch.points(b, a, normal.negate()).get(0).distance(expected), 1e-5);
    }

    @Test void rotatingSurfaceAndCoulombLimit() {
        for (float friction : new float[]{0, .2f}) {
            var floor = box(new Vector3f(3, .5f, 3), 2);
            floor.kinematic = true;
            floor.angularVelocity.y = 10;
            var body = box(new Vector3f(.5f), 1);
            body.position.set(0, 1, 1);
            body.velocity.y = -1;
            body.friction = floor.friction = friction;
            ContactImpulse.resolve(body, floor, new Vector3f(0, 1, 0));
            assertEquals(10, floor.angularVelocity.y);
            assertEquals(0, floor.velocity.length());
            assertTrue(body.velocity.x <= friction * (body.velocity.y + 1) + 1e-5f);
            if (friction == 0) {
                assertEquals(0, body.velocity.x);
                assertEquals(0, body.angularVelocity.length());
            } else {
                assertTrue(body.velocity.x > .1f);
                assertTrue(body.angularVelocity.z > 0);
            }
        }
    }

    @Test void spinningCornerCanApproachWithoutLinearMotion() {
        var floor = box(new Vector3f(2, .5f, 2), 0);
        var body = box(new Vector3f(.5f), 1);
        body.position.y = .99995f;
        body.angularVelocity.z = 1;
        var world = new PhysicsWorld();
        world.gravity.zero();
        world.bodies.addAll(List.of(body, floor));
        world.step(1f / 120);
        assertTrue(body.velocity.y > 0);
        assertTrue(body.angularVelocity.z < 1);
        assertEquals(0, floor.angularVelocity.length());
    }
}
