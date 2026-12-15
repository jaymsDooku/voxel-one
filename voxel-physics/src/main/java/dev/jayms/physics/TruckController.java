package dev.jayms.physics;

import dev.jayms.net.Blocks;
import java.util.ArrayList;
import org.joml.Vector3f;

/** Four driven wheels, front steering. Local +X is forward and +Z is right. */
public final class TruckController {
    public static final int GROUND = 1;
    public static final float EMPTY_KG = 1200, PAYLOAD_KG = 800;
    public final RigidBody body;
    public final boolean loaded;
    public final VehicleForces.Wheel[] wheels = new VehicleForces.Wheel[4];
    public final int[] surface = new int[4];
    private final Vector3f center;
    private float steering;

    public TruckController(Vector3f chassisCenter, boolean loaded) {
        this.loaded = loaded;
        // Build in chassis space so adding cargo changes the parent COM and
        // inertia tensor without changing the wheelbase or hitch location.
        var pieces = new ArrayList<VoxelCompound.Cell>();
        for (int i = 0; i < 4; i++) for (float z : new float[]{-.5f,.5f}) {
            float x = i - 1.5f;
            pieces.add(cell(x, 0, z, EMPTY_KG / 10, Blocks.STONE));
            if (i == 2) pieces.add(cell(x, 1, z, EMPTY_KG / 10, Blocks.STONE));
            if (loaded && i < 2) pieces.add(cell(x, 1, z, PAYLOAD_KG / 4, Blocks.PLANKS));
        }
        body = VoxelCompound.build(pieces);
        center = new Vector3f(body.position);
        body.position.add(chassisCenter);
        body.layer = 8;
        for (int i = 0; i < wheels.length; i++) {
            var wheel = wheels[i] = new VehicleForces.Wheel();
            wheel.radius = .43f;
            wheel.restLength = .6f;
            wheel.stiffness = 40_000;
            wheel.damping = 4_000;
        }
    }

    private static VoxelCompound.Cell cell(float x, float y, float z, float mass, int type) {
        var box = new RigidBody(new Vector3f(x,y,z), new Vector3f(.5f), 0);
        box.material = type;
        var material = new PhysicalMaterials.Material("truck", mass, .6f, 0, 1e6f, 500, 0);
        return new VoxelCompound.Cell(box, new PhysicalMaterials.Solid(material, 1));
    }

    public Vector3f centerOffset() { return new Vector3f(center); }

    public Vector3f chassisPoint(float x, float y, float z) {
        return body.anchor(new Vector3f(x,y,z).sub(center));
    }

    public Vector3f rearHitch() { return chassisPoint(-2.1f, -.12f, 0); }

    public Vector3f mount(int i) {
        return chassisPoint(i < 2 ? 1.36f : -1.36f, 0, (i & 1) == 0 ? -1.02f : 1.02f);
    }

    public Vector3f wheelCenter(int i) {
        return mount(i).fma(wheels[i].compression - wheels[i].restLength,
                body.rotation.transformPositiveY(new Vector3f()));
    }

    public float steering() { return steering; }

    public float speed() { return body.velocity.dot(body.rotation.transformPositiveX(new Vector3f())); }

    public static float grip(int material) {
        return switch (material) {
            case Blocks.ASPHALT -> .95f;
            case Blocks.ICE -> .12f;
            default -> .55f;
        };
    }

    private static Vector3f velocityAt(RigidBody b, Vector3f p) {
        return new Vector3f(b.angularVelocity).cross(new Vector3f(p).sub(b.position)).add(b.velocity);
    }

    /** Apply once immediately before stepping the world. Road surfaces use layer 1. */
    public void apply(PhysicsWorld world, float dt, float throttle, float steer, float brake) {
        apply(world,dt,throttle,steer,brake,null);
    }

    public void apply(PhysicsWorld world,float dt,float throttle,float steer,float brake,RegionalWeather.Frame weather) {
        if (!(dt > 0 && dt <= 1f/30) || !(Math.abs(throttle) <= 1 && Math.abs(steer) <= 1
                && brake >= 0 && brake <= 1)) throw new IllegalArgumentException("Invalid driving inputs");
        var up = body.rotation.transformPositiveY(new Vector3f());
        var down = new Vector3f(up).negate();
        float speed = speed();
        float target = steer * .48f / (1 + .006f * speed * speed);
        steering += Math.max(-1.6f*dt, Math.min(1.6f*dt, target - steering));
        float drive = throttle * (1 - brake) * 980;
        body.force.add(VehicleForces.dragLift(body.velocity, world.wind, 1.2f, 4, .8f, 0, up));
        for (int i = 0; i < wheels.length; i++) {
            var wheel = wheels[i];
            float rpmFactor = Math.max(0, 1 - Math.max(0, Math.signum(drive) * wheel.angularSpeed) / 60);
            float torque = drive * rpmFactor;
            surface[i] = applyWheel(world,body,wheel,mount(i),up,down,i<2 ? steering : 0,torque,brake*2600,dt,weather);
        }
    }

    static int applyWheel(PhysicsWorld world, RigidBody body, VehicleForces.Wheel wheel, Vector3f mount,
                          Vector3f up, Vector3f down, float angle, float torque, float brakeTorque, float dt,
                          RegionalWeather.Frame weather) {
        var hit = world.raycast(mount, down, wheel.restLength + wheel.radius, GROUND);
        if (hit == null || hit.body().trigger || hit.normal().dot(up) < .35f) {
            wheel.drive(Float.POSITIVE_INFINITY, 0, 0, 0, torque, brakeTorque, 0, dt);
            return Blocks.AIR;
        }
        int material = hit.body().material;
        var n = hit.normal();
        var contact = mount.fma(hit.distance(), down);
        var v = velocityAt(body, contact).sub(velocityAt(hit.body(), contact));
        var forward = body.rotation.transform(new Vector3f((float)Math.cos(angle), 0, (float)Math.sin(angle)));
        forward.fma(-forward.dot(n), n).normalize();
        var right = new Vector3f(forward).cross(n);
        float mu=grip(material);
        if (weather!=null) mu*=weather.surface(contact.x,contact.z).traction();
        wheel.drive(hit.distance(), v.dot(n), v.dot(forward), v.dot(right),
                torque, brakeTorque, mu, dt);
        var force = new Vector3f(n).mul(wheel.normalForce)
                .fma(wheel.traction, forward).fma(wheel.lateralForce, right);
        body.force.add(force);
        body.torque.add(new Vector3f(contact).sub(body.position).cross(force));
        return material;
    }
}
