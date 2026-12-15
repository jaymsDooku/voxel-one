package dev.jayms.physics;

import org.joml.Vector3f;

/** Sequential impulses at a common point conserve both linear and angular momentum. */
final class ContactImpulse {
    private ContactImpulse() {}

    private static Vector3f velocity(RigidBody b, Vector3f arm) {
        return new Vector3f(b.angularVelocity).cross(arm).add(b.velocity);
    }

    private static float response(RigidBody b, Vector3f arm, Vector3f axis) {
        if (b.kinematic || b.inverseMass == 0) return 0;
        var torque = new Vector3f(arm).cross(axis);
        return b.inverseMass + torque.dot(b.inverseInertiaWorld(torque));
    }

    private static void apply(RigidBody b, Vector3f arm, Vector3f impulse) {
        if (b.kinematic || b.inverseMass == 0) return;
        if (b.sleeping && impulse.length() * b.inverseMass > 1e-7f) b.wake();
        b.velocity.fma(b.inverseMass, impulse);
        b.angularVelocity.add(b.inverseInertiaWorld(new Vector3f(arm).cross(impulse)));
    }

    static boolean impact(RigidBody a, RigidBody b, java.util.List<Vector3f> points, Vector3f normal) {
        for (var point : points) {
            var va = velocity(a, new Vector3f(point).sub(a.position));
            var vb = velocity(b, new Vector3f(point).sub(b.position));
            if (va.sub(vb).dot(normal) <= -.5f) return true;
        }
        return false;
    }

    static final class Point {
        final Vector3f localA, localB, tangent = new Vector3f();
        float load;

        Point(Vector3f localA, Vector3f localB) {
            this.localA = localA;
            this.localB = localB;
        }

        static Point at(RigidBody a, RigidBody b, Vector3f position) {
            return new Point(a.rotation.transformInverse(new Vector3f(position).sub(a.position)),
                    b.rotation.transformInverse(new Vector3f(position).sub(b.position)));
        }

        void solve(RigidBody a, RigidBody b, Vector3f normal, boolean warm, float friction) {
            var point = a.anchor(localA).lerp(b.anchor(localB), .5f);
            var ra = new Vector3f(point).sub(a.position);
            var rb = new Vector3f(point).sub(b.position);
            if (warm) {
                var seed = new Vector3f(tangent).fma(load, normal);
                apply(a, ra, seed);
                apply(b, rb, seed.negate());
            }
            float vn = velocity(a, ra).sub(velocity(b, rb)).dot(normal);
            float next = Math.max(0, load - vn / (response(a, ra, normal) + response(b, rb, normal)));
            var delta = new Vector3f(normal).mul(next - load);
            load = next;
            apply(a, ra, delta);
            apply(b, rb, delta.negate());

            var slip = velocity(a, ra).sub(velocity(b, rb));
            slip.fma(-slip.dot(normal), normal);
            float speed = slip.length();
            var previous = new Vector3f(tangent);
            if (speed > 1e-6f) {
                slip.div(speed);
                tangent.fma(-speed / (response(a, ra, slip) + response(b, rb, slip)), slip);
            }
            float limit = load * friction;
            if (tangent.lengthSquared() > limit * limit) tangent.normalize(limit);
            delta.set(tangent).sub(previous);
            apply(a, ra, delta);
            apply(b, rb, delta.negate());
        }
    }

    static void resolve(RigidBody a, RigidBody b, Vector3f normal) {
        resolve(a, b, normal, ContactPatch.points(a, b, normal), (float) Math.sqrt(a.friction * b.friction),
                Math.max(a.restitution, b.restitution));
    }

    static void resolve(RigidBody a, RigidBody b, Vector3f normal, java.util.List<Vector3f> points,
                        float coefficient, float bounce) {
        for (var point : points) {
            var ra = new Vector3f(point).sub(a.position);
            var rb = new Vector3f(point).sub(b.position);
            float vn = velocity(a, ra).sub(velocity(b, rb)).dot(normal);
            if (vn >= -1e-7f) continue;
            float restitution = vn > -.5f ? 0 : bounce;
            float massInv = response(a, ra, normal) + response(b, rb, normal);
            float magnitude = -(1 + restitution) * vn / massInv;
            var impulse = new Vector3f(normal).mul(magnitude);
            apply(a, ra, impulse);
            apply(b, rb, impulse.negate());

            var slip = velocity(a, ra).sub(velocity(b, rb));
            slip.fma(-slip.dot(normal), normal);
            float speed = slip.length();
            if (speed < 1e-6f) continue;
            var tangent = slip.div(speed);
            float friction = magnitude * coefficient;
            float stop = speed / (response(a, ra, tangent) + response(b, rb, tangent));
            impulse.set(tangent).mul(-Math.min(stop, friction));
            apply(a, ra, impulse);
            apply(b, rb, impulse.negate());
        }
    }
}
