package dev.jayms.physics;

import java.util.List;
import org.joml.Vector3f;
import org.joml.Matrix3f;
import org.joml.Quaternionf;

/** Single box or rigid assembly with body-space inverse inertia. */
public final class RigidBody {
    public final Vector3f position,halfSize,velocity=new Vector3f(),force=new Vector3f(),angularVelocity=new Vector3f(),torque=new Vector3f();
    public final Quaternionf rotation=new Quaternionf();
    public final Vector3f inverseInertia=new Vector3f(),previous=new Vector3f();
    // Symmetric inverse tensor entries xy, xz and yz. Diagonal lives in inverseInertia.
    final Vector3f inverseProducts = new Vector3f();
    public final float inverseMass;
    public final List<VoxelCompound.Child> children;
    private final RigidBody[] views;
    public enum Shape { BOX, CAPSULE, TRIANGULAR_PRISM }
    public final Shape shape;
    public float friction=.6f,restitution=.1f,quietTime;
    /** Static override (negative inherits sliding friction), rolling resistance length in metres. */
    public float staticFriction = -1, rollingResistance;
    public int layer=1,mask=-1,material=3;
    public boolean trigger,sleeping,kinematic;
    public RigidBody(Vector3f position,Vector3f halfSize,float mass) {
        this(position, halfSize, mass, Shape.BOX);
    }

    private RigidBody(Vector3f position, Vector3f halfSize, float mass, Shape shape) {
        this.shape = shape;
        if(!position.isFinite()||!halfSize.isFinite()||halfSize.x<=0||halfSize.y<=0||halfSize.z<=0||!Float.isFinite(mass)||mass<0)throw new IllegalArgumentException("Invalid body");
        children = List.of();
        views = null;
        this.position=new Vector3f(position);this.halfSize=new Vector3f(halfSize);inverseMass=mass==0?0:1/mass;
        if(mass>0)inverseInertia.set(3/(mass*(halfSize.y*halfSize.y+halfSize.z*halfSize.z)),3/(mass*(halfSize.x*halfSize.x+halfSize.z*halfSize.z)),3/(mass*(halfSize.x*halfSize.x+halfSize.y*halfSize.y)));
    }
    /** Local Y segment swept by a sphere. A zero half segment is a sphere. */
    public static RigidBody capsule(Vector3f center, float radius, float halfSegment, float mass) {
        if (halfSegment < 0 || !Float.isFinite(halfSegment)) throw new IllegalArgumentException("Capsule length");
        var b = new RigidBody(center, new Vector3f(radius, radius + halfSegment, radius), mass, Shape.CAPSULE);
        if (!Float.isFinite(b.halfSize.lengthSquared()) || halfSegment > 0 && radius + halfSegment == radius)
            throw new IllegalArgumentException("Unrepresentable capsule dimensions");
        if (mass > 0) {
            // Cylinder and two hemispheres, including their first moments about the centre.
            float r2 = radius * radius, h = halfSegment;
            float cylinder = mass * h / (h + 2 * radius / 3);
            float caps = mass - cylinder;
            float axial = (.5f * cylinder + .4f * caps) * r2;
            float transverse = cylinder * (.25f * r2 + h * h / 3)
                    + caps * (.4f * r2 + h * h + .75f * radius * h);
            b.inverseInertia.set(1 / transverse, 1 / axial, 1 / transverse);
            b.checkInertia();
        }
        return b;
    }

    /** Solid isosceles triangle extruded along local Z. Position is the centroid. */
    public static RigidBody triangularPrism(Vector3f center, float halfWidth, float height, float halfDepth, float mass) {
        var b = new RigidBody(center, new Vector3f(halfWidth, height / 3, halfDepth), mass, Shape.TRIANGULAR_PRISM);
        if (!Float.isFinite(b.halfSize.lengthSquared()) || !Float.isFinite(height * height))
            throw new IllegalArgumentException("Unrepresentable prism dimensions");
        if (mass > 0) {
            float x = halfWidth * halfWidth / 6, y = height * height / 18, z = halfDepth * halfDepth / 3;
            b.inverseInertia.set(1 / (mass * (y + z)), 1 / (mass * (x + z)), 1 / (mass * (x + y)));
            b.checkInertia();
        }
        return b;
    }

    private void checkInertia() {
        if (!Float.isFinite(inverseMass) || !inverseInertia.isFinite()
                || inverseInertia.x <= 0 || inverseInertia.y <= 0 || inverseInertia.z <= 0)
            throw new IllegalArgumentException("Unrepresentable inertia");
    }

    // Preserve the exact reciprocal. Reconstructing mass can lose a bit on replay.
    RigidBody(float inverseMass, List<VoxelCompound.Child> children) {
        this(inverseMass, children, Shape.BOX);
    }

    RigidBody(float inverseMass, List<VoxelCompound.Child> children, Shape shape) {
        this.shape = shape;
        this.children = List.copyOf(children);
        views = children.isEmpty() ? null : new RigidBody[children.size()];
        position = new Vector3f();
        halfSize = new Vector3f();
        this.inverseMass = inverseMass;
    }

    int boxCount() { return Math.max(1, children.size()); }

    /** Geometry-only scratch view. Dynamics and persistent identities belong to the parent. */
    RigidBody box(int index) {
        if (views == null) return this;
        var child = children.get(index);
        if (views[index] == null) {
            var box = new RigidBody(new Vector3f(), new Vector3f(child.halfSide() * .98f), 0);
            box.material = child.material();
            box.friction = child.friction();
            box.restitution = child.restitution();
            views[index] = box;
        }
        var box = views[index];
        box.position.set(child.x(), child.y(), child.z()).rotate(rotation).add(position);
        box.rotation.set(rotation);
        return box;
    }

    public Aabb bounds() {
        if (views != null) {
            var union = box(0).bounds();
            for (int i = 1; i < views.length; i++) {
                var next = box(i).bounds();
                union = new Aabb(Math.min(union.x0(), next.x0()), Math.min(union.y0(), next.y0()),
                        Math.min(union.z0(), next.z0()), Math.max(union.x1(), next.x1()),
                        Math.max(union.y1(), next.y1()), Math.max(union.z1(), next.z1()));
            }
            return union;
        }
        if (shape != Shape.BOX) return ShapeGeometry.bounds(this);
        if (rotation.x == 0 && rotation.y == 0 && rotation.z == 0 && Math.abs(rotation.w) == 1) {
            return new Aabb(position.x-halfSize.x, position.y-halfSize.y, position.z-halfSize.z,
                    position.x+halfSize.x, position.y+halfSize.y, position.z+halfSize.z);
        }
        Matrix3f m=new Matrix3f().set(rotation);
        float x=Math.abs(m.m00())*halfSize.x+Math.abs(m.m10())*halfSize.y+Math.abs(m.m20())*halfSize.z;
        float y=Math.abs(m.m01())*halfSize.x+Math.abs(m.m11())*halfSize.y+Math.abs(m.m21())*halfSize.z;
        float z=Math.abs(m.m02())*halfSize.x+Math.abs(m.m12())*halfSize.y+Math.abs(m.m22())*halfSize.z;
        return new Aabb(position.x-x,position.y-y,position.z-z,position.x+x,position.y+y,position.z+z);
    }
    Aabb.Hit ray(Vector3f origin, Vector3f direction, float distance) {
        if (shape != Shape.BOX) return ShapeGeometry.ray(this, origin, direction, distance);
        var local = rotation.transformInverse(new Vector3f(origin).sub(position));
        var delta = rotation.transformInverse(new Vector3f(direction));
        var h = halfSize;
        var hit = new Aabb(-h.x, -h.y, -h.z, h.x, h.y, h.z).ray(local, delta, distance);
        return hit == null ? null : new Aabb.Hit(hit.time(), rotation.transform(hit.normal()));
    }

    public boolean interacts(RigidBody b){return (mask&b.layer)!=0&&(b.mask&layer)!=0;}
    public void wake(){sleeping=false;quietTime=0;}
    public void impulse(Vector3f impulse){if(inverseMass>0&&!kinematic){velocity.fma(inverseMass,impulse);wake();}}
    /** Apply R * I_local^-1 * R^T to a world-space torque or angular impulse. */
    public Vector3f inverseInertiaWorld(Vector3f worldVector) {
        Vector3f local=rotation.transformInverse(new Vector3f(worldVector));
        float x = local.x, y = local.y, z = local.z;
        local.mul(inverseInertia);
        if (!children.isEmpty()) local.add(inverseProducts.x * y + inverseProducts.y * z,
                inverseProducts.x * x + inverseProducts.z * z, inverseProducts.y * x + inverseProducts.z * y);
        return rotation.transform(local);
    }
    public void impulseAt(Vector3f impulse,Vector3f point){impulse(impulse);if(inverseMass>0&&!kinematic)angularVelocity.add(inverseInertiaWorld(new Vector3f(point).sub(position).cross(impulse)));}
    public Vector3f anchor(Vector3f local){return rotation.transform(new Vector3f(local)).add(position);}
}
