package dev.jayms.physics;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** One free coordinate between matching local frames. Hinge limits use signed radians. */
public final class TravelJoint implements Constraints.Joint {
    public enum Kind { HINGE, SLIDER }
    public final Kind kind;
    public final RigidBody a, b;
    public final float min, max;
    private final Vector3f anchorA, anchorB, axis;
    private final Vector3f reaction = new Vector3f(), couple = new Vector3f();
    private float effort, speed, watts, target;
    private float forceLimit = Float.POSITIVE_INFINITY, torqueLimit = Float.POSITIVE_INFINITY;
    private boolean broken;
    private double work, impulse;

    public TravelJoint(Kind kind, RigidBody a, RigidBody b, Vector3f anchorA, Vector3f anchorB,
                       Vector3f axis, float min, float max) {
        if (kind == null || a == null || b == null || a == b || !anchorA.isFinite() || !anchorB.isFinite()
                || !(axis.lengthSquared() > 1e-12f) || !Float.isFinite(axis.lengthSquared())
                || !(min < max) || !Float.isFinite(max-min)
                || (kind == Kind.HINGE && (min <= -Math.PI || max >= Math.PI)))
            throw new IllegalArgumentException("Invalid joint frame or travel");
        this.kind = kind;
        this.a = a;
        this.b = b;
        this.anchorA = new Vector3f(anchorA);
        this.anchorB = new Vector3f(anchorB);
        this.axis = new Vector3f(axis).normalize();
        this.min = min;
        this.max = max;
        target(0);
    }

    /** N or Nm, m/s or rad/s, and W. Defaults to an unpowered joint. */
    public TravelJoint motor(float effort, float speed, float watts) {
        if (!(effort >= 0 && speed >= 0 && watts >= 0) || !Float.isFinite(effort + speed + watts))
            throw new IllegalArgumentException("Invalid motor rating");
        this.effort = effort;
        this.speed = speed;
        this.watts = watts;
        return this;
    }

    public TravelJoint releaseAt(float newtons, float newtonMetres) {
        if (!(newtons > 0 && newtonMetres > 0)) throw new IllegalArgumentException("Invalid release limits");
        forceLimit = newtons;
        torqueLimit = newtonMetres;
        return this;
    }

    public void target(float value) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException("Invalid target");
        target = Math.max(min, Math.min(max, value));
    }

    public float target() { return target; }
    public boolean broken() { return broken; }
    public double work() { return work; }
    public double motorImpulse() { return impulse; }
    public float anchorError() { return a.anchor(anchorA).distance(b.anchor(anchorB)); }

    public float position() {
        if (kind == Kind.SLIDER)
            return b.anchor(anchorB).sub(a.anchor(anchorA)).dot(a.rotation.transform(new Vector3f(axis)));
        var q = new Quaternionf(a.rotation).conjugate().mul(b.rotation);
        double twist = 2 * Math.atan2(axis.dot(q.x, q.y, q.z), q.w);
        return (float)Math.atan2(Math.sin(twist), Math.cos(twist));
    }

    public void beginStep() {
        reaction.zero();
        couple.zero();
        work = impulse = 0;
    }

    public void solve(float dt) {
        if (broken) return;
        var n = a.rotation.transform(new Vector3f(axis));
        var u = new Vector3f(n).cross(Math.abs(n.x)<.8f ? new Vector3f(1,0,0) : new Vector3f(0,1,0)).normalize();
        var v = new Vector3f(n).cross(u);
        boolean hinge = kind == Kind.HINGE;
        var ra = a.rotation.transform(new Vector3f(anchorA));
        var rb = b.rotation.transform(new Vector3f(anchorB));
        var gap = new Vector3f(b.position).sub(a.position).add(rb).sub(ra);
        // The slider's guide rotates with A, including the extended part.
        if (!hinge) ra.fma(gap.dot(n), n);
        row(u, ra, rb, gap.dot(u), false, dt);
        row(v, ra, rb, gap.dot(v), false, dt);
        if (hinge) row(n, ra, rb, gap.dot(n), false, dt);

        Vector3f angle;
        if (hinge) {
            var other = b.rotation.transform(new Vector3f(axis));
            angle = new Vector3f(n).cross(other);
            float sine = angle.length();
            if (sine > 1e-6f) angle.mul((float)Math.atan2(sine, n.dot(other))/sine);
            else if (n.dot(other)<0) angle.set(u).mul((float)Math.PI);
        } else {
            var q = new Quaternionf(b.rotation).mul(new Quaternionf(a.rotation).conjugate());
            angle = new Vector3f(q.x,q.y,q.z);
            if (q.w<0) angle.negate();
            float sine = angle.length();
            if (sine>1e-6f) angle.mul(2*(float)Math.atan2(sine,Math.abs(q.w))/sine);
            else angle.mul(2);
            row(n, null, null, angle.dot(n), false, dt);
        }
        row(u, null, null, angle.dot(u), false, dt);
        row(v, null, null, angle.dot(v), false, dt);
        row(n, hinge ? null : ra, hinge ? null : rb, position(), true, dt);
    }

    // J = [-n, -ra x n, n, rb x n] for translation, [0, -n, 0, n] for rotation.
    private void row(Vector3f n, Vector3f ra, Vector3f rb, float coordinate, boolean travel, float dt) {
        if (broken) return;
        boolean angular = ra == null;
        var ca = angular ? n : new Vector3f(ra).cross(n);
        var cb = angular ? n : new Vector3f(rb).cross(n);
        float wa = a.kinematic ? 0 : a.inverseMass, wb = b.kinematic ? 0 : b.inverseMass;
        var ia = wa == 0 ? new Vector3f() : a.inverseInertiaWorld(ca);
        var ib = wb == 0 ? new Vector3f() : b.inverseInertiaWorld(cb);
        float k = (angular ? 0 : wa+wb) + ca.dot(ia) + cb.dot(ib);
        if (!(k>0)) return;
        float va = a.angularVelocity.dot(ca) + (angular ? 0 : a.velocity.dot(n));
        float vb = b.angularVelocity.dot(cb) + (angular ? 0 : b.velocity.dot(n));
        float velocity = vb-va;
        float error = travel ? coordinate - Math.max(min, Math.min(max,coordinate)) : coordinate;
        boolean stop = !travel || (coordinate <= min && velocity < 0) || (coordinate >= max && velocity > 0);
        float passive = stop ? -velocity/k : 0;
        float drive = 0;
        double energy = 0;
        if (travel && watts>0 && effort>0 && speed>0) {
            float desired = Math.max(-speed, Math.min(speed,(target-(coordinate-error))/dt));
            float request = (desired-velocity)/k - passive;
            // Actual kinetic energy change of dynamic bodies after the passive impulse.
            double before = (wb>0 ? vb : 0) - (wa>0 ? va : 0) + passive*k;
            double remaining = Math.max(0, (double)watts*dt-work);
            double available = Math.max(0, (double)effort*dt-impulse);
            double u = Math.signum(request)*before;
            // Braking to zero supplies no credit for acceleration in reverse.
            double bound = u<0 ? (Math.sqrt(2*k*remaining)-u)/k
                    : remaining==0 ? 0 : 2*remaining/(Math.sqrt(u*u+2*k*remaining)+u);
            double cap = Math.min(available,bound);
            drive = Math.copySign((float)Math.min(Math.abs(request),cap), request);
            if (Math.abs(drive)>cap) drive = Math.nextAfter(drive,0);
            double after = Math.max(0,u+(double)k*Math.abs(drive));
            energy = u<0 ? after*after/(2*k) : drive*(before+.5*k*drive);
        }
        float change = passive+drive;
        var total = angular ? couple : reaction;
        if (total.fma(change,n).length() > dt*(angular ? torqueLimit : forceLimit)) {
            broken = true;
            return;
        }
        impulse += Math.abs(drive);
        work += energy;
        // Split pose projection from the velocity impulse. Stops never motor back into range.
        if (error==0 && change==0) return;
        apply(a, wa, angular, n, ia, error/k, -change);
        apply(b, wb, angular, n, ib, -error/k, change);
    }

    private static void apply(RigidBody body, float w, boolean angular, Vector3f n, Vector3f spin,
                              float correction, float impulse) {
        if (w==0) return;
        if (!angular) {
            body.position.fma(correction*w,n);
            body.velocity.fma(impulse*w,n);
        }
        if (correction!=0)
            body.rotation.integrate(correction,spin.x,spin.y,spin.z).normalize();
        body.angularVelocity.fma(impulse,spin);
        if (body.sleeping) body.wake();
    }

    void write(DataOutput out) throws IOException {
        out.writeByte(kind.ordinal());
        WorldState.writeVector(out,anchorA);
        WorldState.writeVector(out,anchorB);
        WorldState.writeVector(out,axis);
        for (float f : new float[]{min,max,effort,speed,watts,target,forceLimit,torqueLimit}) out.writeFloat(f);
    }

    static TravelJoint read(DataInput in, RigidBody a, RigidBody b) throws IOException {
        var kind = Kind.values()[in.readByte()];
        var aa = WorldState.readVector(in);
        var ab = WorldState.readVector(in);
        var axis = WorldState.readVector(in);
        var joint = new TravelJoint(kind,a,b,aa,ab,axis,in.readFloat(),in.readFloat());
        joint.axis.set(axis);
        joint.motor(in.readFloat(),in.readFloat(),in.readFloat());
        joint.target(in.readFloat());
        joint.releaseAt(in.readFloat(),in.readFloat());
        joint.broken = in.readBoolean();
        return joint;
    }
}
