package dev.jayms.physics;

import org.joml.Vector3f;

/** Passive axle and a powered carriage with a strapped load. Reconnect only via route reset. */
public final class TrailerRig {
    public final RigidBody trailer, cargo;
    public final TravelJoint hitch, lift;
    public final VehicleForces.Wheel[] wheels = new VehicleForces.Wheel[2];
    public final int[] surface = new int[2];
    public double workJ;

    TrailerRig(PhysicsWorld world, TruckController truck) {
        var tongue = new Vector3f(2.65f,0,0);
        trailer = new RigidBody(truck.rearHitch().sub(tongue),new Vector3f(1.5f,.19f,.92f),600);
        trailer.layer = 16;
        var base = new Vector3f(0,.75f,0);
        cargo = new RigidBody(trailer.anchor(base),new Vector3f(.9f,.48f,.78f),250);
        cargo.layer = 32;
        var up = new Vector3f(0,1,0);
        float limit = (float)Math.PI/3;
        hitch = new TravelJoint(TravelJoint.Kind.HINGE, truck.body, trailer,
                new Vector3f(-2.1f,-.12f,0).sub(truck.centerOffset()), tongue, up, -limit,limit)
                .releaseAt(50_000,50_000);
        lift = new TravelJoint(TravelJoint.Kind.SLIDER, trailer, cargo, base,
                new Vector3f(), up, 0,1.5f).motor(7_000,.75f,3_500).releaseAt(18_000,18_000);
        for (int i=0;i<2;i++) {
            var wheel = wheels[i] = new VehicleForces.Wheel();
            wheel.radius = .38f;
            wheel.restLength = .61f;
            wheel.stiffness = 35_000;
            wheel.damping = 3_500;
        }
        world.bodies.add(trailer);
        world.bodies.add(cargo);
        world.joints.add(hitch);
        world.joints.add(lift);
    }

    public void toggleLift() {
        if (!hitch.broken() && !lift.broken()) lift.target(lift.target()==0 ? lift.max : 0);
    }

    public void overload() {
        if (hitch.broken()) return;
        lift.motor(0,0,0);
        trailer.impulse(trailer.rotation.transform(new Vector3f(-1_200,0,0)));
    }

    private Vector3f mount(int i) { return trailer.anchor(new Vector3f(-.35f,0,i==0 ? -.98f : .98f)); }

    public Vector3f wheelCenter(int i) {
        return mount(i).fma(wheels[i].compression - wheels[i].restLength,
                trailer.rotation.transformPositiveY(new Vector3f()));
    }

    void apply(PhysicsWorld world, float dt, RegionalWeather.Frame weather) {
        var up = trailer.rotation.transformPositiveY(new Vector3f());
        var down = new Vector3f(up).negate();
        for (int i=0;i<2;i++)
            surface[i] = TruckController.applyWheel(world,trailer,wheels[i],mount(i),up,down,0,0,0,dt,weather);
    }

    void record() {
        workJ += lift.work();
        if (hitch.broken()) lift.motor(0,0,0);
    }
}
