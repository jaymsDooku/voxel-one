package dev.jayms.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class ShapeSweepTest {
    private static final float DT = 1f / 120;
    private static PhysicsWorld pair(RigidBody a, RigidBody b, boolean reverse) {
        var w = new PhysicsWorld();
        w.gravity.zero();
        w.bodies.addAll(reverse ? List.of(b,a) : List.of(a,b));
        a.restitution = b.restitution = 0;
        a.friction = b.friction = 0;
        return w;
    }

    @Test void capsuleAndPrismAreNotTheirBoundingBoxes() {
        var origin = new Vector3f();
        assertThrows(IllegalArgumentException.class, () -> RigidBody.capsule(origin, .2f, -.1f, 1));
        assertThrows(IllegalArgumentException.class, () -> RigidBody.capsule(origin, Float.NaN, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> RigidBody.triangularPrism(origin, 1, 0, 1, 1));
        var capsule = RigidBody.capsule(origin, .5f, .5f, 1);
        var prism = RigidBody.triangularPrism(origin, .5f, 1.5f, .5f, 1);
        var probe = new RigidBody(new Vector3f(.47f,.95f,0), new Vector3f(.02f), 0);
        for (var body : List.of(capsule, prism)) {
            assertTrue(body.bounds().overlaps(probe.bounds()));
            assertFalse(BoxContact.overlaps(probe,body));
            var world = new PhysicsWorld();
            world.bodies.add(body);
            assertNull(world.raycast(new Vector3f(.47f,.95f,-2), new Vector3f(0,0,1), 4,-1));
            assertEquals(1.5, world.raycast(new Vector3f(0,0,-2), new Vector3f(0,0,1),4,-1).distance(),1e-5);
        }
        assertEquals(10, RigidBody.capsule(origin,.5f,0,1).inverseInertia.x,1e-5);
        assertEquals(6, prism.inverseInertia.z,1e-5);
    }

    @Test void roundedAndPolyhedralContactsAreSymmetric() {
        for (var a : List.of(RigidBody.capsule(new Vector3f(),.3f,.5f,1),
                RigidBody.triangularPrism(new Vector3f(),.5f,.9f,.5f,1))) {
            for (var b : List.of(RigidBody.capsule(new Vector3f(),.25f,.2f,1),
                    RigidBody.triangularPrism(new Vector3f(),.3f,.9f,.2f,1),
                    new RigidBody(new Vector3f(),new Vector3f(.2f),1))) {
                b.position.set(.36f,-.14f,.05f);
                b.rotation.rotationXYZ(.13f,.24f,.31f);
                var ab = BoxContact.contact(a,b);
                var ba = BoxContact.contact(b,a);
                assertNotNull(ab);
                assertTrue(ab.depth()>0);
                assertEquals(ab.depth(),ba.depth(),1e-5);
                assertEquals(-1,ab.normal().dot(ba.normal()),1e-5);
                assertTrue(ContactPatch.points(a,b,ab.normal()).get(0).isFinite());
            }
        }
    }

    @Test void fastCapsuleStopsOnThinWallButClearsRoundedCorner() {
        for (boolean reverse : new boolean[]{false,true}) for (boolean miss : new boolean[]{false,true}) {
            var body = RigidBody.capsule(new Vector3f(-2,0,0),.25f,.5f,1);
            var wall = new RigidBody(miss ? new Vector3f(0,.79f,.27f) : new Vector3f(),
                    miss ? new Vector3f(.005f,.1f,.1f) : new Vector3f(.005f,2,2),0);
            var w = pair(body,wall,reverse);
            body.velocity.x = 480;
            var d = new PhysicsDiagnostics();
            w.step(DT,d,0);
            assertEquals(0,d.latest().ccdUnservedSeconds());
            if (miss) {
                assertEquals(2,body.position.x,1e-4);
                assertEquals(0,d.latest().ccdImpacts());
            } else {
                assertEquals(-.255f,body.position.x,1e-4);
                assertEquals(0,body.velocity.x,1e-4);
                assertTrue(d.latest().ccdImpacts()>0);
            }
        }
    }

    @Test void exactlyTangentialCapsuleDoesNotSnagTheLeadingCorner() {
        var body = RigidBody.capsule(new Vector3f(-2,0,0),.25f,.5f,1);
        var wall = new RigidBody(new Vector3f(0,1,0),new Vector3f(.005f,.25f,1),0);
        var w = pair(body,wall,false);
        body.velocity.x = 480;
        w.step(DT);
        assertEquals(new Vector3f(480,0,0),body.velocity);
        assertEquals(2,body.position.x,1e-5);
    }

    @Test void collinearCapsulesResolveByTheShortestTranslation() {
        var a = RigidBody.capsule(new Vector3f(),.25f,.5f,1);
        var b = RigidBody.capsule(new Vector3f(0,.1f,0),.25f,.5f,1);
        var hit = BoxContact.contact(a,b);
        assertEquals(.5f,hit.depth(),1e-6);
        assertEquals(0,hit.normal().y,1e-6);
    }

    @Test void endpointClearHalfTurnHitsThinObstacle() {
        for (boolean reverse : new boolean[]{false,true}) for (boolean miss : new boolean[]{false,true}) {
            var beam = new RigidBody(new Vector3f(),new Vector3f(2,.05f,.05f),1);
            var wall = new RigidBody(new Vector3f(0,miss ? 2.1f : 1.5f,0),new Vector3f(.05f,.005f,.5f),0);
            var w = pair(beam,wall,reverse);
            assertFalse(beam.bounds().overlaps(wall.bounds()));
            beam.rotation.rotationZ((float)Math.PI);
            assertFalse(beam.bounds().overlaps(wall.bounds()));
            beam.rotation.identity();
            beam.angularVelocity.z = (float)Math.PI / DT;
            var d = new PhysicsDiagnostics();
            w.step(DT,d,0);
            assertEquals(0,d.latest().ccdUnservedSeconds());
            if (miss) {
                assertEquals(0,d.latest().ccdImpacts());
                assertEquals(1,Math.abs(beam.rotation.z),1e-5);
            } else {
                assertTrue(d.latest().ccdImpacts()>0);
                assertTrue(beam.velocity.x>0);
                assertTrue(beam.angularVelocity.z<200);
                assertFalse(BoxContact.overlaps(beam,wall));
            }
        }
    }

    @Test void advancementExhaustionHoldsCommonPose() {
        var beam = new RigidBody(new Vector3f(),new Vector3f(2,.05f,.05f),1);
        var wall = new RigidBody(new Vector3f(0,2.1f,0),new Vector3f(.05f,.005f,.5f),0);
        var w = pair(beam,wall,false);
        var witness = new RigidBody(new Vector3f(0,5,0),new Vector3f(.1f),1);
        witness.velocity.x = 120;
        w.bodies.add(witness);
        beam.angularVelocity.z = 12000;
        var d = new PhysicsDiagnostics();
        w.step(DT,d,0);
        assertTrue(d.latest().ccdUnservedSeconds() > 0);
        assertEquals(0,d.latest().ccdImpacts());
        float served = DT - d.latest().ccdUnservedSeconds();
        assertEquals(120*served,witness.position.x,1e-5);
        assertEquals(Math.sin(6000*served),beam.rotation.z,1e-4);
        assertFalse(BoxContact.overlaps(beam,wall));
    }

    @Test void snapshotsRestoreShapesResistanceAndSupportContacts() {
        var capsule = RigidBody.capsule(new Vector3f(-1,.75f,0),.25f,.5f,1);
        var prism = RigidBody.triangularPrism(new Vector3f(1,.3f,0),.5f,.9f,.5f,1);
        var w = new PhysicsWorld();
        w.bodies.add(new RigidBody(new Vector3f(0,-.5f,0),new Vector3f(3,.5f,3),0));
        w.bodies.addAll(List.of(capsule,prism));
        capsule.staticFriction = 1;
        prism.rollingResistance = .05f;
        for (int i=0;i<20;i++) w.step(DT);
        assertFalse(w.contacts.patches.isEmpty());
        var r = new PhysicsReplay(w,5);
        var copy = r.copyWorld();
        assertEquals(capsule.shape,copy.bodies.get(1).shape);
        assertEquals(prism.shape,copy.bodies.get(2).shape);
        assertEquals(1,copy.bodies.get(1).staticFriction);
        assertEquals(.05f,copy.bodies.get(2).rollingResistance);
        r.submit(new PhysicsReplay.Impulse(5,0,0,2,.1f,0,0));
        var restored = r.snapshot().restore();
        for (int i=0;i<120;i++) assertEquals(r.step(),restored.step());
    }
}
