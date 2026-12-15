package dev.jayms.physics;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.LongConsumer;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class WeatherTest {
    private static final float DT=PhysicsClock.DT;
    private final RegionalWeather weather=new RegionalWeather(RegionalWeather.LAB_SEED);

    private static void put(ByteBuffer bytes,Vector3f v) {
        bytes.putFloat(v.x).putFloat(v.y).putFloat(v.z);
    }

    private List<byte[]> replay(int fps,long seed) throws Exception {
        var rig=new WindRig();
        var field=new RegionalWeather(seed);
        var clock=new PhysicsClock();
        var route=new TruckRoute(true,true);
        var hashes=new ArrayList<byte[]>();
        var digest=MessageDigest.getInstance("SHA-256");
        var buffer=ByteBuffer.allocate(4096);
        LongConsumer simulate=tick->{
            var f=field.frame(tick+1);
            rig.step(DT,true,f);
            // Fixed poses on a loaded suspension rig. Query all real tyre contacts.
            route.truck.body.force.zero();
            route.truck.body.torque.zero();
            route.rig.trailer.force.zero();
            route.rig.trailer.torque.zero();
            route.truck.apply(route.physics,DT,.5f,0,0,f);
            route.rig.apply(route.physics,DT,f);
            buffer.clear();
            buffer.putLong(f.tick);
            for(var point:List.of(new Vector3f(3,4,2),new Vector3f(-17,0,12))) {
                put(buffer,f.wind(point));
                var s=f.surface(point.x,point.z);
                buffer.putFloat(s.kelvin()).putFloat(s.snow()).putFloat(s.ice()).putFloat(s.traction());
            }
            for(var d:List.of(rig.cloth,rig.cable,rig.plants)) for(var p:d.particles) {
                put(buffer,p.position);
                put(buffer,p.velocity);
            }
            for(var wheels:List.of(route.truck.wheels,route.rig.wheels)) for(var wheel:wheels)
                buffer.putFloat(wheel.grip).putFloat(wheel.angularSpeed).putFloat(wheel.traction);
            buffer.flip();
            digest.update(buffer);
            hashes.add(digest.digest());
        };
        if(fps==0) for(int tick=0;tick<1080;tick++) simulate.accept(tick);
        else {
            long last=0;
            for(int frame=1;frame<=9*fps;frame++) {
                long now=frame*1_000_000_000L/fps;
                clock.advance(now-last,false,simulate);
                last=now;
            }
        }
        assertEquals(1080,hashes.size());
        return hashes;
    }

    @Test void fixedTickReplay() throws Exception {
        var headless=replay(0,203);
        for (int fps:new int[]{30,60,144}) {
            var framed=replay(fps,203);
            for(int i=0;i<headless.size();i++) assertArrayEquals(headless.get(i),framed.get(i));
        }
        assertFalse(Arrays.equals(headless.get(180),replay(60,204).get(180)));
        System.out.println("weather tick 540 SHA256 "+HexFormat.of().formatHex(headless.get(539)));
    }

    @Test void windBendsAllThreeAndPinsStayExact() {
        for(boolean xpbd:new boolean[]{false,true}) {
            var rig=new WindRig();
            var calm=new WindRig();
            float[] peak=new float[3];
            var probes=List.of(rig.cloth,rig.cable,rig.plants);
            var control=List.of(calm.cloth,calm.cable,calm.plants);
            var pinned=new IdentityHashMap<Deformable.Particle,Vector3f>();
            for(var d:probes) for(var p:d.particles) if(p.inverseMass==0) pinned.put(p,new Vector3f(p.position));
            for(int tick=1;tick<=RegionalWeather.TICKS;tick++) {
                rig.step(DT,xpbd,weather.frame(tick));
                calm.step(DT,xpbd,null);
                for(var entry:pinned.entrySet()) {
                    assertEquals(entry.getValue(),entry.getKey().position);
                    assertEquals(0,entry.getKey().velocity.length());
                }
                for(int i=0;i<3;i++) for(int j=0;j<probes.get(i).particles.size();j++) {
                    var node=probes.get(i).particles.get(j);
                    assertTrue(node.position.isFinite() && node.velocity.isFinite());
                    var dry=control.get(i).particles.get(j);
                    peak[i]=Math.max(peak[i],node.position.z-dry.position.z);
                }
            }
            System.out.printf(Locale.ROOT,"xpbd=%b peak_delta_z_m=%.4f %.4f %.4f%n",xpbd,peak[0],peak[1],peak[2]);
            assertTrue(peak[0]>1 && peak[1]>.45f && peak[2]>.25f);
            assertEquals(10,rig.plants.particles.get(6).position.z,.01);
        }
    }

    @Test void smoothRegionalFrontAndThaw() {
        var a=new Vector3f(-16.0001f,1,3);
        var b=new Vector3f(-15.9999f,1,3);
        for (int i=0;i<=RegionalWeather.TICKS;i++) {
            var f=weather.frame(i);
            assertTrue(f.wind(a).distance(f.wind(b))<.001f);
            var s=f.surface(a.x,a.z);
            assertEquals(s.traction(),f.surface(b.x,b.z).traction(),.0001f);
            assertTrue(s.ice()>=0 && s.ice()<=1 && s.snow()>=0 && s.snow()<=1);
            if(s.ice()>0 && s.ice()<1) assertEquals(273.15,s.kelvin(),.5);
        }
        assertNotEquals(weather.frame(360).surface(-16,3),weather.frame(360).surface(16,3));
        assertEquals(1,weather.frame(0).surface(0,0).traction());
        assertTrue(weather.frame(240).surface(0,0).snow()>.6);
        assertEquals(0,weather.frame(240).surface(0,0).ice());
        assertEquals(1,weather.frame(720).surface(0,0).ice());
        assertEquals(0,weather.frame(720).surface(0,0).snow());
        assertEquals(weather.frame(0).surface(0,0),weather.frame(RegionalWeather.TICKS).surface(0,0));
    }

    private PhysicsWorld track() {
        var world=new PhysicsWorld();
        world.gravity.set(0,-9.81f,0);
        var road=new RigidBody(new Vector3f(10,-.5f,0),new Vector3f(20,.5f,7),0);
        road.material=Blocks.ASPHALT;
        world.bodies.add(road);
        return world;
    }

    private float stop(RegionalWeather.Frame f) {
        var world=track();
        var truck=new TruckController(new Vector3f(0,1,0),false);
        world.bodies.add(truck.body);
        for (int i=0;i<360;i++) {
            truck.apply(world,DT,0,0,1);
            world.step(DT);
        }
        float start=truck.body.position.x;
        truck.body.velocity.set(6,0,0);
        for (var wheel:truck.wheels) wheel.angularSpeed=6/wheel.radius;
        for (int i=0;i<1200;i++) {
            truck.apply(world,DT,0,0,1,f);
            world.step(DT);
            if(Math.abs(truck.speed())<.1f) return truck.body.position.x-start;
        }
        throw new AssertionError("Truck did not stop");
    }

    @Test void brakingAtMatchedPhase() {
        float dry=stop(null), snow=stop(weather.frame(240)), ice=stop(weather.frame(720)), thaw=stop(weather.frame(1020));
        System.out.printf(Locale.ROOT,"weather braking dry=%.4f snow=%.4f ice=%.4f thaw=%.4f%n",dry,snow,ice,thaw);
        assertTrue(snow>dry*1.1f && ice>snow*1.5f);
        assertEquals(dry,thaw);
    }

    @Test void perWheelGripAndAirborne() {
        var f=weather.frame(360);
        var route=new TruckRoute(true,true);
        var truck=route.truck;
        truck.apply(route.physics,DT,1,0,0,f);
        route.rig.apply(route.physics,DT,f);
        for (int i=0;i<4;i++) {
            var p=truck.mount(i);
            var wheel=truck.wheels[i];
            assertEquals(.95*f.surface(p.x,p.z).traction(),wheel.grip/wheel.normalForce,1e-5);
        }
        for (int i=0;i<2;i++) {
            var p=route.rig.wheelCenter(i);
            var wheel=route.rig.wheels[i];
            assertEquals(.95*f.surface(p.x,p.z).traction(),wheel.grip/wheel.normalForce,1e-5);
        }
        assertNotEquals(truck.wheels[0].grip,truck.wheels[3].grip);
        truck.body.position.y+=3;
        truck.apply(route.physics,DT,1,0,0,f);
        for (var w:truck.wheels) {
            assertEquals(0,w.grip);
            assertEquals(0,w.traction);
        }
    }

    @Test void footingRespondsOnlyWhenGrounded() {
        var world=track();
        for(boolean grounded:new boolean[]{true,false}) {
            var p=new Vector3f(0,grounded ? 0 : 4,0);
            var dry=new CharacterController(p);
            var frozen=new CharacterController(p);
            for(var c:List.of(dry,frozen)) c.step(world,DT,new Vector3f(),false);
            assertEquals(grounded,dry.grounded);
            var move=new Vector3f(3,0,0);
            frozen.step(world,DT,move,false,weather.frame(720));
            dry.step(world,DT,move,false);
            if(grounded) assertTrue(frozen.velocity.x<dry.velocity.x*.4f);
            else assertEquals(dry.velocity,frozen.velocity);
        }
    }

    @Test void pauseSwitchAndClear() throws Exception {
        try (var scene=new PhysicsScene()) {
            scene.scene=4;
            scene.toggleWeather();
            scene.paused=true;
            scene.step(DT,0,new Vector3f(),false);
            assertEquals(0,scene.front.tick);
            scene.paused=false;
            scene.step(DT,0,new Vector3f(),false);
            assertEquals(1,scene.front.tick);
            scene.scene=5;
            scene.step(DT,0,new Vector3f(),false);
            assertEquals(2,scene.front.tick);
            assertSame(scene.front,scene.route().weather);
            scene.toggleWeather();
            scene.step(DT,0,new Vector3f(),false);
            assertNull(scene.front);
            assertNull(scene.route().weather);
        }
    }

    @Test void sceneStepsAllWindProbesThroughTheGust() throws Exception {
        try(var scene=new PhysicsScene()) {
            scene.scene=4;
            scene.toggleWeather();
            for(int i=0;i<225;i++) scene.step(DT,0,new Vector3f(),false);
            var rig=scene.windRig;
            assertTrue(rig.cloth.particles.get(44).position.z>4.4f);
            assertTrue(rig.cable.particles.get(8).position.z>3.2f);
            assertTrue(rig.plants.particles.get(6).position.z>10.12f);
            var p=scene.character.position;
            var cover=scene.front.surface(p.x,p.z);
            assertTrue(cover.snow()>.6 && cover.ice()==0 && cover.traction()<.8);
        }
    }

    @Test void clearingRegionalWeatherCannotRestoreLegacyWind() throws Exception {
        try (var scene=new PhysicsScene()) {
            scene.scene=2;
            scene.physics.wind.x=6;
            var point=new Vector3f(3,5,4);
            assertEquals(6,scene.windAt(point).x);
            scene.scene=4;
            var reference=new WindRig();
            for(int tick=0;tick<240;tick++) {
                if (tick==10 || tick==145) scene.toggleWeather();
                scene.step(DT,0,new Vector3f(),false);
                reference.step(DT,true,scene.front);
                if (tick<10 || tick>=145) {
                    assertNull(scene.front);
                    assertEquals(new Vector3f(),scene.windAt(point));
                }
                for (int i=0;i<scene.cloth.particles.size();i++)
                    assertEquals(reference.cloth.particles.get(i).position,scene.cloth.particles.get(i).position);
            }
            scene.scene=2;
            assertEquals(6,scene.windAt(point).x);
        }
    }
}
