package dev.jayms.physics;

import dev.jayms.net.Blocks;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.joml.Vector3f;

/** Isolated scene 5 course. Each restart replaces all wheel, collider and solver state. */
public final class TruckRoute {
    public final PhysicsWorld physics = new PhysicsWorld();
    public final TruckController truck;
    public final TrailerRig rig;
    public boolean braking;
    RegionalWeather.Frame weather;
    private final List<RigidBody> roads = new ArrayList<>();

    public TruckRoute(boolean loaded) { this(loaded,false); }

    public TruckRoute(boolean loaded, boolean towing) {
        physics.gravity.set(0, -9.81f, 0);
        road(-12, 0, 0, 16, 0, 0, Blocks.ASPHALT);
        road(16, 0, 0, 34, 0, 0, Blocks.ICE);
        road(34, 0, 0, 44, 0, 0, Blocks.ASPHALT);
        road(44, 0, 0, 50, .9f, 0, Blocks.ASPHALT);
        road(50, .9f, 0, 56, 0, 0, Blocks.ASPHALT);
        road(56, 0, 0, 74, 0, 0, Blocks.ASPHALT);
        float x = 74, z = 0;
        for (int i = 1; i <= 6; i++) {
            double angle = Math.PI * i / 12;
            float nextX = 74 + 22 * (float)Math.sin(angle);
            float nextZ = 22 * ((float)Math.cos(angle) - 1);
            road(x, 0, z, nextX, 0, nextZ, Blocks.ASPHALT);
            x = nextX;
            z = nextZ;
        }
        road(x,0,z,96,0,-60,Blocks.ASPHALT);
        truck = new TruckController(new Vector3f(0, 1, 0), loaded);
        physics.bodies.add(truck.body);
        rig = towing ? new TrailerRig(physics, truck) : null;
    }

    public List<RigidBody> roads() { return Collections.unmodifiableList(roads); }

    private void road(float x, float y, float z, float endX, float endY, float endZ, int material) {
        var delta = new Vector3f(endX-x, endY-y, endZ-z);
        float overlap = x >= 74 ? .85f : 0;
        var road = new RigidBody(new Vector3f(x,y,z).fma(.5f, delta),
                new Vector3f(delta.length()/2 + overlap, .15f, 6), 0);
        road.rotation.rotationY((float)Math.atan2(-delta.z, delta.x))
                .rotateZ((float)Math.asin(delta.y/delta.length()));
        road.position.add(road.rotation.transform(new Vector3f(0,-road.halfSize.y,0)));
        road.material = material;
        road.friction = TruckController.grip(material);
        road.mask = ~TruckController.GROUND;
        roads.add(road);
        physics.bodies.add(road);
    }

    public boolean offRoad() { return truck.body.position.y < -4; }

    public void step(float dt, float throttle, float steer, float brake, PhysicsDiagnostics d, long tick) {
        step(dt,throttle,steer,brake,d,tick,null);
    }

    public void step(float dt,float throttle,float steer,float brake,PhysicsDiagnostics d,long tick,
                     RegionalWeather.Frame weather) {
        this.weather=weather;
        if (offRoad()) return;
        braking = brake > 0;
        truck.apply(physics,dt,throttle,steer,brake,weather);
        if (rig!=null) rig.apply(physics,dt,weather);
        physics.step(dt,d,tick);
        if (rig!=null) rig.record();
    }
}
