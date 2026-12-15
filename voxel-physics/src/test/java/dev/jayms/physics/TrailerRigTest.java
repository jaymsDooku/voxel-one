package dev.jayms.physics;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class TrailerRigTest {
    private static final float DT = PhysicsClock.DT;

    @Test void loadedTowAndBrake() {
        var route = new TruckRoute(true,true);
        var rig = route.rig;
        boolean mixed = false, ice = false;
        float gap = 0, start = rig.cargo.position.y, incoming = 0, lift = 0;
        for (int i=0;i<660;i++) {
            if (i==180) rig.toggleLift();
            route.step(DT,i<500 ? 1 : 0,i>=500 && i<555 ? -.6f : 0,i<500 ? 0 : 1,null,i);
            mixed |= route.truck.surface[0]==Blocks.ICE && rig.surface[0]==Blocks.ASPHALT;
            ice |= rig.surface[0]==Blocks.ICE && rig.wheels[0].normalForce>0;
            gap = Math.max(gap,rig.hitch.anchorError());
            assertFalse(rig.hitch.broken(),"hitch at tick "+i);
            assertFalse(rig.lift.broken(),"lift at tick "+i);
            assertTrue(rig.lift.work() <= 3500*DT + 1e-5);
            if (i==499) {
                incoming = route.truck.speed();
                lift = rig.cargo.position.y-start;
            }
        }
        System.out.printf(Locale.ROOT,"tow mixed=%b ice=%b speed=%.3f -> %.3f m/s cargo_dy=%.4f m lift=%.4f m gap=%.7f m work=%.2f J yaw=%.4f rad%n",
                mixed,ice,incoming,route.truck.speed(),lift,rig.lift.position(),gap,rig.workJ,rig.hitch.position());
        assertTrue(mixed && ice);
        assertTrue(incoming > 6 && route.truck.speed()<incoming-1);
        assertTrue(lift>1.25f);
        assertEquals(1.5f,rig.lift.position(),.01f);
        assertTrue(Math.abs(rig.hitch.position())>.01f);
        assertTrue(gap < .002f);
        assertTrue(rig.workJ > 3000);
    }

    @Test void overloadAndReconnectOnlyAtReset() throws Exception {
        try (var scene = new PhysicsScene()) {
            scene.restartTruck(true,true);
            var route = scene.route();
            var rig = route.rig;
            rig.toggleLift();
            for (int i=0;i<90;i++) route.step(DT,1,0,0,null,i);
            double work = rig.workJ;
            assertTrue(work>0);
            rig.overload();
            route.step(DT,0,0,0,null,90);
            assertTrue(rig.hitch.broken());
            rig.toggleLift();
            for (int i=91;i<150;i++) route.step(DT,0,0,0,null,i);
            assertTrue(rig.hitch.broken());
            assertEquals(work,rig.workJ);
            scene.restartTruck(true);
            var fresh = scene.route().rig;
            assertNotSame(rig,fresh);
            assertFalse(fresh.hitch.broken() || fresh.lift.broken());
            assertEquals(0,fresh.hitch.anchorError(),1e-6);
            assertEquals(0,fresh.workJ);
            assertEquals(0,fresh.lift.target());
            assertEquals(0,fresh.lift.position(),1e-6);
            for (var body : scene.route().physics.bodies) {
                assertEquals(0,body.velocity.length());
                assertEquals(0,body.angularVelocity.length());
            }
            fresh.toggleLift();
            for (int i=0;i<90;i++) scene.route().step(DT,0,0,0,null,i);
            assertTrue(fresh.lift.position()>.3f);
            scene.restartTruck(true,false);
            assertNull(scene.route().rig);
            assertTrue(scene.route().physics.joints.isEmpty());
        }
    }
}
