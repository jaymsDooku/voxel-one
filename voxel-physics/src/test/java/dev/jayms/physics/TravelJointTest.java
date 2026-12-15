package dev.jayms.physics;

import static dev.jayms.physics.TravelJoint.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class TravelJointTest {
    private static final float DT = PhysicsClock.DT;
    private final PhysicsWorld world = new PhysicsWorld();
    private final RigidBody base = new RigidBody(new Vector3f(),new Vector3f(.5f),0);
    private final RigidBody load = new RigidBody(new Vector3f(),new Vector3f(.5f),250);

    private TravelJoint make(TravelJoint.Kind kind) {
        world.gravity.zero();
        base.mask = 0;
        world.bodies.add(base);
        world.bodies.add(load);
        var joint = new TravelJoint(kind,base,load,new Vector3f(),new Vector3f(),
                new Vector3f(0,1,0),-1,1);
        world.joints.add(joint);
        return joint;
    }

    @Test void sliderStopsOnlyOutwardMotionAndLocksRotationInLocalFrame() {
        var joint = make(SLIDER);
        base.rotation.rotateZ(.7f);
        load.rotation.set(base.rotation).rotateX(.3f);
        var axis = base.rotation.transformPositiveY(new Vector3f());
        load.velocity.set(axis).mul(18);
        load.angularVelocity.set(3,-4,5);
        load.position.set(axis).mul(.95f).add(0,0,.2f);
        world.step(DT);
        assertEquals(1,joint.position(),.0001f);
        assertEquals(0,load.velocity.length(),.0001f);
        assertEquals(0,load.angularVelocity.length(),.0001f);
        assertEquals(1,Math.abs(load.rotation.dot(base.rotation)),.0001f);
        assertEquals(0,load.position.z,.0001f);
        load.velocity.set(axis).mul(-18);
        world.step(DT);
        assertTrue(joint.position()<.9f);
        for (int i=0;i<20;i++) world.step(DT);
        assertEquals(-1,joint.position(),.0001f);
        assertEquals(0,load.velocity.length(),.0001f);
        assertEquals(0,joint.motorImpulse());
    }

    @Test void hingeResistsMomentumInBothDirectionsAndCanMotorAwayFromStop() {
        var joint = make(HINGE);
        load.rotation.rotateY(.94f);
        load.angularVelocity.set(2,12,3);
        world.step(DT);
        assertEquals(1,joint.position(),.0001f);
        assertEquals(0,load.angularVelocity.length(),.0001f);
        load.angularVelocity.set(0,-12,0);
        for (int i=0;i<24;i++) world.step(DT);
        assertEquals(-1,joint.position(),.0001f);
        assertEquals(0,load.angularVelocity.length(),.0001f);
        joint.motor(400,2,180).target(2);
        assertEquals(1,joint.target());
        for (int i=0;i<200;i++) {
            world.step(DT);
            assertTrue(joint.work()<=180*DT+1e-6);
            assertTrue(joint.motorImpulse()<=400*DT+1e-6);
            assertTrue(Math.abs(load.angularVelocity.y)<=2.001f);
        }
        assertEquals(1,joint.position(),.0001f);
    }

    @Test void ratedLoadHoldsAgainstGravityAndOverloadReleasesPermanently() {
        var lift = make(SLIDER).motor(7000,.75f,3500).releaseAt(18_000,18_000);
        world.gravity.set(0,-9.81f,0);
        lift.target(.6f);
        for (int i=0;i<600;i++) {
            world.step(DT);
            if (i>160) assertEquals(.6f,lift.position(),.002f);
            assertFalse(lift.broken());
        }
        // A transverse impact exceeds the guide rating, independent of drive effort.
        load.impulse(new Vector3f(500,0,0));
        world.step(DT);
        assertTrue(lift.broken());
        lift.target(-4);
        assertEquals(-1,lift.target());
        world.step(DT);
        assertEquals(0,lift.motorImpulse());
        assertTrue(load.velocity.x>1.9f && load.velocity.y<0);
    }

    @Test void zeroPowerHasNoDriveAndReverseAccelerationGetsNoBrakingCredit() {
        var joint = make(SLIDER).motor(1e6f,10,0);
        joint.target(1);
        world.step(DT);
        assertEquals(0,load.velocity.length());
        load.velocity.y = -3;
        joint.motor(1e6f,10,120);
        world.step(DT);
        assertTrue(load.velocity.y>0);
        assertEquals(120*DT,joint.work(),.0001);
        assertEquals(joint.work(),125*load.velocity.y*load.velocity.y,.0001);
    }

    @Test void workAndEffortAreSharedAcrossIterationsAtDifferentTickSizes() {
        var joint = make(SLIDER);
        for (float dt : new float[]{DT,DT/2,DT/4}) for (int iterations : new int[]{1,10,40}) {
            world.iterations = iterations;
            load.position.zero();
            load.velocity.zero();
            joint.motor(1e6f,4,300);
            joint.target(.8f);
            world.step(dt);
            assertEquals(300*dt,joint.work(),1e-6);
            assertEquals(joint.work(),125*load.velocity.y*load.velocity.y,.00001);
            load.velocity.zero();
            joint.motor(1200,4,1e6f);
            world.step(dt);
            assertEquals(1200*dt,joint.motorImpulse(),1e-6);
            assertEquals(1200*dt,250*load.velocity.y,.00001);
        }
    }

    private static byte[] encode(PhysicsWorld world) {
        return WorldState.encode(world,WorldState.ids(world));
    }

    @Test void snapshotRetainsTravelTargetsLimitsAndRelease() {
        var route = new TruckRoute(true,true);
        route.rig.toggleLift();
        for (int i=0;i<30;i++) route.step(DT,1,0,0,null,i);
        var restored = WorldState.decode(encode(route.physics));
        assertArrayEquals(encode(route.physics),encode(restored));
        for (int i=0;i<8;i++) {
            route.physics.step(DT);
            restored.step(DT);
            assertArrayEquals(encode(route.physics),encode(restored));
        }
        route.rig.overload();
        route.physics.step(DT);
        restored = WorldState.decode(encode(route.physics));
        assertTrue(restored.joints.get(0).broken());
        assertArrayEquals(encode(route.physics),encode(restored));
    }
}
