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

    static void resolve(RigidBody a, RigidBody b, Vector3f normal) {
        for (var point : ContactPatch.points(a, b, normal)) {
            var ra = new Vector3f(point).sub(a.position);
            var rb = new Vector3f(point).sub(b.position);
            float vn = velocity(a, ra).sub(velocity(b, rb)).dot(normal);
            if (vn >= -1e-7f) continue;
            float restitution = vn > -.5f ? 0 : Math.max(a.restitution, b.restitution);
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
            float friction = magnitude * (float) Math.sqrt(a.friction * b.friction);
            float stop = speed / (response(a, ra, tangent) + response(b, rb, tangent));
            impulse.set(tangent).mul(-Math.min(stop, friction));
            apply(a, ra, impulse);
            apply(b, rb, impulse.negate());
        }
    }
}
