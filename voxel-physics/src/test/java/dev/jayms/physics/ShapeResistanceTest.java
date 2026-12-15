package dev.jayms.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class ShapeResistanceTest {
    private static final float DT = 1f / 120;

    private PhysicsWorld floor(RigidBody body) {
        var world = new PhysicsWorld();
        var floor = new RigidBody(new Vector3f(0,-.5f,0),new Vector3f(8,.5f,3),0);
        body.friction = floor.friction = .2f;
        body.staticFriction = floor.staticFriction = .8f;
        body.restitution = floor.restitution = 0;
        world.bodies.addAll(List.of(floor,body));
        return world;
    }

    @Test void staticGripBreaksAwayToLowerSlidingResistance() {
        for (float force : new float[]{10,30}) {
            var prism = RigidBody.triangularPrism(new Vector3f(0,.2f,0),1,.6f,.5f,1);
            var w = floor(prism);
            for (int i=0;i<30;i++) {
                prism.force.x = force;
                w.step(DT);
            }
            if (force == 10) {
                assertEquals(0,prism.velocity.x,.01);
                assertEquals(0,prism.position.x,.01);
            } else {
                assertEquals((force - 24*.2f)*30*DT,prism.velocity.x,.12);
                assertTrue(prism.position.x > .65f);
            }
        }
    }

    @Test void rollingResistanceRemovesEnergyWithoutReversal() {
        for (float resistance : new float[]{0,.08f}) {
            var capsule = RigidBody.capsule(new Vector3f(0,.5f,0),.5f,.3f,1);
            capsule.rotation.rotationX((float)Math.PI/2);
            capsule.velocity.x = 2;
            capsule.angularVelocity.z = -4;
            capsule.rollingResistance = resistance;
            var w = floor(capsule);
            for (int i=0;i<300;i++) {
                w.step(DT);
                assertTrue(capsule.velocity.x >= -.01f);
                assertTrue(capsule.angularVelocity.z <= .01f);
            }
            if (resistance == 0) {
                assertEquals(5,capsule.position.x,.02);
                assertEquals(-4,capsule.angularVelocity.z,.02);
            } else {
                assertTrue(capsule.position.x < 2);
                assertTrue(capsule.sleeping);
            }
        }
    }

    @Test void asymmetricLoadTipsAndSettlesBesideStableStack() {
        var load = RigidBody.triangularPrism(new Vector3f(0,.46f,0),.55f,1.35f,.4f,1);
        load.angularVelocity.z = -13;
        load.velocity.x = 5;
        load.rollingResistance = .02f;
        var world = floor(load);
        var stack = new ArrayList<RigidBody>();
        for (int i=0;i<3;i++) {
            var box = new RigidBody(new Vector3f(-3,i+.5f,0),new Vector3f(.5f),1);
            stack.add(box);
            world.bodies.add(box);
        }
        float tip = 0, drift = 0;
        var d = new PhysicsDiagnostics();
        int held = 0;
        for (int i=0;i<720;i++) {
            world.step(DT,d,i);
            if (d.latest().ccdUnservedSeconds()>0) held++;
            tip = Math.max(tip,load.rotation.angle());
            for (int j=0;j<3;j++) drift = Math.max(drift,stack.get(j).position.distance(-3,j+.5f,0));
        }
        System.out.printf(Locale.ROOT,"prism x=%.5f y=%.5f tip=%.5f asleep=%b stackDrift=%.7f stalled=%d%n",
                load.position.x,load.position.y,tip,load.sleeping,drift,held);
        assertTrue(tip > Math.PI/2);
        assertTrue(load.position.x > .5f);
        assertTrue(load.sleeping);
        assertTrue(stack.stream().allMatch(b -> b.sleeping));
        assertTrue(drift < .005f);
        assertEquals(0,held);
    }
}
