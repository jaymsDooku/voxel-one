package dev.jayms.physics;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import java.util.Arrays;
import java.util.Locale;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class TruckControllerTest {
    private static final float DT = PhysicsClock.DT;

    private static class Track {
        final PhysicsWorld world = new PhysicsWorld();
        final TruckController truck;

        Track(boolean loaded, int material) {
            truck = new TruckController(new Vector3f(0,1,0),loaded);
            world.gravity.set(0,-9.81f,0);
            var road = new RigidBody(new Vector3f(20,-.5f,0),new Vector3f(28,.5f,7),0);
            road.material = material;
            world.bodies.add(road);
            world.bodies.add(truck.body);
        }

        void tick(float drive, float steer, float brake) {
            truck.apply(world, DT, drive, steer, brake);
            world.step(DT);
        }

        void settle(float speed) {
            for (int i=0;i<360;i++) tick(0,0,1);
            assertTrue(Math.abs(truck.body.velocity.y) < .001f);
            for (var wheel : truck.wheels) {
                assertTrue(wheel.normalForce > 0);
                wheel.angularSpeed = speed / wheel.radius;
            }
            truck.body.velocity.set(speed,0,0);
        }
    }

    private float stop(int material) {
        var track = new Track(false, material);
        track.settle(8);
        var truck = track.truck;
        float start = truck.body.position.x;
        for (int i=0;i<1200;i++) {
            track.tick(0,0,1);
            if (Math.abs(truck.speed()) < .1f) return truck.body.position.x - start;
        }
        throw new AssertionError("Failed to stop");
    }

    @Test void stoppingFromMatchedSpeedAndWheelSpin() {
        float dry = stop(Blocks.ASPHALT), ice = stop(Blocks.ICE);
        System.out.printf(Locale.ROOT,"braking initial_mps=8 dry_m=%.3f ice_m=%.3f%n",dry,ice);
        assertTrue(dry > 2 && dry < 6);
        assertTrue(ice > 4*dry && ice < 40);
    }

    private record Corner(float lateral, float yaw, float peakRoll, float peakSlip) {}

    private Corner corner(boolean loaded) {
        var track = new Track(loaded,Blocks.ASPHALT);
        track.settle(9);
        var truck = track.truck;
        float roll=0, slip=0;
        for (int i=0;i<120;i++) {
            track.tick(0,.55f,0);
            var rotation = truck.body.rotation;
            float up = rotation.transformPositiveY(new Vector3f()).y;
            float right = rotation.transformPositiveZ(new Vector3f()).y;
            roll = Math.max(roll, (float)Math.abs(Math.atan2(right,up)));
            for (var wheel : truck.wheels) {
                slip = Math.max(slip,Math.abs(wheel.sideSpeed));
                assertTrue(Math.hypot(wheel.traction,wheel.lateralForce) <= wheel.grip + .01);
            }
        }
        var f = truck.body.rotation.transformPositiveX(new Vector3f());
        return new Corner(truck.body.position.z,(float)Math.atan2(f.z,f.x),roll,slip);
    }

    @Test void loadedCornerChangesMassBalanceAndResponse() {
        var empty = new TruckController(new Vector3f(0,1,0),false);
        var loaded = new TruckController(new Vector3f(0,1,0),true);
        assertEquals(1200,1/empty.body.inverseMass,.01);
        assertEquals(2000,1/loaded.body.inverseMass,.01);
        assertTrue(loaded.centerOffset().x < empty.centerOffset().x);
        assertTrue(loaded.centerOffset().y > empty.centerOffset().y);
        assertTrue(loaded.body.inverseInertia.y < empty.body.inverseInertia.y);
        assertEquals(0,loaded.rearHitch().distance(empty.rearHitch()),1e-5);
        for (int i=0;i<4;i++) assertEquals(0,loaded.mount(i).distance(empty.mount(i)),1e-5);
        var a = corner(false);
        var b = corner(true);
        System.out.println("empty="+a+" loaded="+b);
        assertTrue(a.yaw > .1 && b.yaw > .1);
        assertTrue(b.peakRoll > a.peakRoll);
        assertTrue(b.peakSlip > a.peakSlip);
    }

    @Test void mixedSurfacesAndAirborneRecontact() {
        var t = new TruckController(new Vector3f(0,.9f,0),true);
        var w = new PhysicsWorld();
        w.bodies.add(t.body);
        for (int i=0;i<2;i++) {
            var road = new RigidBody(new Vector3f(0,-.5f,i==0?-1:1),new Vector3f(3,.5f,1),0);
            road.material = i==0 ? Blocks.ASPHALT : Blocks.ICE;
            w.bodies.add(road);
        }
        t.apply(w,DT,1,0,0);
        assertArrayEquals(new int[]{Blocks.ASPHALT, Blocks.ICE, Blocks.ASPHALT, Blocks.ICE},t.surface);
        assertTrue(t.wheels[0].grip > 6 * t.wheels[1].grip);
        w.step(DT);
        t.body.position.y += 2;
        t.body.velocity.zero();
        t.body.angularVelocity.zero();
        float previous = t.wheels[0].angularSpeed;
        t.apply(w,DT,1,.6f,0);
        for (var wheel : t.wheels) {
            assertEquals(0,wheel.normalForce);
            assertEquals(0,Math.abs(wheel.traction));
            assertEquals(0,Math.abs(wheel.lateralForce));
        }
        assertTrue(t.wheels[0].angularSpeed > previous);
        assertEquals(0,t.body.force.length());
        assertEquals(0,t.body.torque.length());
        for (int i=0;i<180;i++) {
            w.step(DT);
            t.apply(w,DT,0,0,1);
        }
        assertTrue(Arrays.stream(t.wheels).allMatch(wheel -> wheel.normalForce>0));
    }

    @Test void productionRouteCrossesBothSurfacesAndCrestAndRestarts() throws Exception {
        try (var scene = new PhysicsScene()) {
            scene.scene=5;
            boolean dry=false, ice=false;
            float maxY=0;
            var route = scene.route();
            for(int i=0;i<1000 && route.truck.body.position.x < 62;i++) {
                scene.step(DT,1,new Vector3f(),false);
                dry |= route.truck.surface[0]==Blocks.ASPHALT;
                ice |= route.truck.surface[0]==Blocks.ICE;
                maxY = Math.max(maxY,route.truck.body.position.y);
            }
            System.out.printf(Locale.ROOT,"route x=%.3f maxY=%.3f%n",route.truck.body.position.x,maxY);
            assertTrue(dry && ice && maxY > 1.75 && !route.offRoad());
            assertTrue(route.truck.body.position.x >= 62);
            scene.restartTruck(true);
            assertTrue(scene.route().truck.loaded);
            assertNotSame(route.physics,scene.activeWorld());
            assertEquals(0,scene.route().truck.speed());
            for(var wheel : scene.route().truck.wheels) assertEquals(0,wheel.angularSpeed);
            scene.paused = true;
            scene.step(DT,1,new Vector3f(),false);
            assertEquals(0,scene.route().truck.speed());
            scene.scene=1;
            assertSame(scene.physics,scene.activeWorld());
        }
    }

    @Test void loadedTruckCanFollowTheBendToTheFinish() {
        var route = new TruckRoute(true);
        var t = route.truck;
        for (int i=0;i<3000 && t.body.position.z > -49;i++) {
            var p = t.body.position;
            var f = t.body.rotation.transformPositiveX(new Vector3f());
            double yaw = Math.atan2(f.z,f.x);
            double steer = 0;
            if (p.z < -22) steer = 1.5*(-Math.PI/2 - yaw) - .1*(p.x - 96);
            else if (p.x > 72) {
                double target = -Math.atan2(p.x-74,p.z+22);
                steer = -.38 + 1.5*(target - yaw) - .1*(Math.hypot(p.x-74,p.z+22) - 22);
            }
            float throttle = Math.min(1, Math.max(0,(8-t.speed())*.7f));
            route.step(DT,throttle,(float)Math.max(-1,Math.min(1,steer)),0,null,i);
            assertFalse(route.offRoad(), () -> "Lost road at " + p);
        }
        System.out.printf(Locale.ROOT,"finish x=%.2f z=%.2f%n",t.body.position.x,t.body.position.z);
        assertTrue(t.body.position.z <= -49);
        assertEquals(96,t.body.position.x,4);
    }
}
