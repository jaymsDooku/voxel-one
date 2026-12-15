package dev.jayms.physics;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BoxContactTest {
    private static final float ANGLE = (float) Math.PI / 4;
    private static final Vector3f NORMAL = new Vector3f(-1, 1, 0).normalize();

    private static RigidBody box(float x, float y, float z, float mass) {
        var body = new RigidBody(new Vector3f(), new Vector3f(x, y, z), mass);
        body.friction = body.restitution = 0;
        return body;
    }

    private static void check(BoxContact.Hit hit, Vector3f normal, float depth, float time) {
        assertNotNull(hit);
        assertTrue(hit.normal().isFinite());
        assertEquals(1, hit.normal().length(), 1e-6);
        assertEquals(1, hit.normal().dot(normal), 1e-5);
        assertEquals(depth, hit.depth(), 1e-5);
        assertEquals(time, hit.time(), 1e-5);
    }

    private static void contact(RigidBody a, RigidBody b, Vector3f normal, float depth) {
        check(BoxContact.contact(a, b), normal, depth, 0);
        check(BoxContact.contact(b, a), new Vector3f(normal).negate(), depth, 0);
    }

    private static void sweep(RigidBody a, RigidBody b, Vector3f motion, Vector3f normal, float time) {
        check(BoxContact.sweep(a, b, motion), normal, 0, time);
        check(BoxContact.sweep(b, a, new Vector3f(motion).negate()), new Vector3f(normal).negate(), 0, time);
    }

    private static PhysicsWorld scene(RigidBody a, RigidBody b, boolean reverse) {
        var world = new PhysicsWorld();
        world.gravity.zero();
        world.bodies.add(reverse ? b : a);
        world.bodies.add(reverse ? a : b);
        return world;
    }

    @Test void tiltedFaceAndNearlyParallelBoxes() {
        var a = box(2, .1f, .2f, 1);
        var b = box(2, .1f, .2f, 0);
        b.rotation.rotationZ(ANGLE);
        for (float angle : new float[]{ANGLE, ANGLE + 1e-6f}) {
            a.rotation.rotationZ(angle);
            a.position.set(NORMAL).mul(.15f);
            contact(a, b, NORMAL, .05f);
            a.position.set(NORMAL).mul(.7f);
            assertTrue(a.bounds().overlaps(b.bounds()));
            assertNull(BoxContact.contact(a, b));
            assertNull(BoxContact.contact(b, a));
            sweep(a, b, new Vector3f(NORMAL).negate(), NORMAL, .5f);
        }
    }

    @Test void skewEdgesRequireAnEdgeCrossAxis() {
        // A runs along X, B along (0,1,1). All six face projections
        // overlap because each face normal sees the other rod's length.
        var a = box(2, .1f, .1f, 1);
        var b = box(2, .1f, .1f, 0);
        b.rotation.rotationX(ANGLE).rotateZ(2 * ANGLE).rotateX(ANGLE);
        var n = new Vector3f(0, -1, 1).normalize();
        float width = .2f * (float) Math.sqrt(2);
        a.position.set(n).mul(.32f);
        assertTrue(a.bounds().overlaps(b.bounds()));
        assertNull(BoxContact.contact(a, b));
        assertNull(BoxContact.contact(b, a));
        sweep(a, b, new Vector3f(n).negate(), n, .32f - width);
        a.position.set(n).mul(.25f);
        contact(a, b, n, width - .25f);
    }

    @Test void grazingAlongACommonFaceIsNotAPassage() {
        var a = box(.125f, .125f, .125f, 1);
        var b = box(2, .2f, .125f, 0);
        b.rotation.rotationZ(ANGLE);
        a.position.set(-2, 0, .25f);
        var motion = new Vector3f(4, 0, 0);
        assertNull(BoxContact.sweep(a, b, motion));
        assertNull(BoxContact.passage(a, b, motion));
        assertNull(BoxContact.sweep(b, a, motion.negate()));
        assertNull(BoxContact.passage(b, a, motion));
    }

    @Test void grazingAlongTiltedFaceIgnoresFloatRoundoff() {
        var a = box(.125f, .125f, .125f, 1);
        var b = box(2, .125f, .125f, 0);
        a.rotation.rotationZ(ANGLE);
        b.rotation.rotationZ(ANGLE);
        a.position.set(NORMAL).mul(.25f);
        var motion = new Vector3f(1, 1, 0);
        assertNull(BoxContact.contact(a, b));
        assertNull(BoxContact.contact(b, a));
        assertNull(BoxContact.passage(a, b, motion));
        assertNull(BoxContact.passage(b, a, motion.negate()));
    }

    @Test void thinWallStopsNormalMotionAndPreservesSlide() {
        for (boolean reverse : new boolean[]{false, true}) {
            var wall = box(3, .01f, 2, 0);
            wall.rotation.rotationZ(ANGLE);
            var body = box(.1f, .1f, .1f, 1);
            body.position.set(NORMAL).mul(2);
            body.velocity.set(NORMAL).mul(-480).add(0, 0, 120);
            scene(body, wall, reverse).step(1f / 120);
            assertEquals(.01 + Math.sqrt(2) * .1, body.position.dot(NORMAL), 1e-5);
            assertEquals(0, body.velocity.dot(NORMAL), 1e-4);
            assertEquals(1, body.position.z, 1e-5);
        }
    }

    @Test void emptyBoundsCornerAllowsTravelAndRejectsRestingContacts() {
        for (boolean reverse : new boolean[]{false, true}) {
            var wall = box(2, .1f, .1f, 0);
            wall.rotation.rotationZ(ANGLE);
            var body = box(.1f, .1f, .1f, 1);
            body.position.set(-1, 1, 0);
            assertTrue(wall.bounds().overlaps(body.bounds()));
            var world = scene(body, wall, reverse);
            world.step(1f / 120);
            assertEquals(new Vector3f(-1, 1, 0), body.position);
            body.position.z = -2;
            body.velocity.z = 480;
            world.step(1f / 120);
            assertEquals(2, body.position.z, 1e-5);
        }
    }

    @Test void orientedTriggersUseActualGeometryForSweepAndFinalPose() {
        for (boolean reverse : new boolean[]{false, true}) {
            var sensor = box(2, .1f, .1f, 0);
            sensor.rotation.rotationZ(ANGLE);
            sensor.trigger = true;
            var body = box(.1f, .1f, .1f, 1);
            var world = scene(body, sensor, reverse);
            body.position.set(-1, 1, -2);
            body.velocity.z = 480;
            world.step(1f / 120);
            assertTrue(world.entered().isEmpty());
            assertTrue(world.exited().isEmpty());
            body.position.set(1, 1, -2);
            world.step(1f / 120);
            assertEquals(1, world.entered().size());
            assertEquals(1, world.exited().size());
            assertTrue(world.overlaps().isEmpty());
            body.velocity.zero();
            body.position.set(-1, 1, 0);
            world.step(1f / 120);
            assertTrue(world.overlaps().isEmpty());
            body.position.x = 1;
            world.step(1f / 120);
            assertEquals(1, world.overlaps().size());
        }
    }
}
