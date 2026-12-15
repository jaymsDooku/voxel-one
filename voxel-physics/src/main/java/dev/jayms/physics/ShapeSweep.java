package dev.jayms.physics;

import org.joml.Vector3f;

/** Conservative advance over one common relative trajectory. Null normal denotes a safe stop. */
final class ShapeSweep {
    private static final float EPS = 1e-6f;
    static final int LIMIT = 64;

    record Result(float time, Vector3f normal) {}

    /** Scratch geometry never changes the live parent or its cached child views. */
    private static final class Path {
        final RigidBody parent, pose;
        final int index;
        final Vector3f delta, spin;
        final float speed;

        Path(RigidBody body, int child, Vector3f displacement, Vector3f angle) {
            parent = body;
            index = child;
            pose = new RigidBody(body.inverseMass, body.children, body.shape);
            pose.halfSize.set(body.halfSize);
            delta = displacement;
            spin = angle;
            speed = angle.length() * radius(body);
        }

        RigidBody at(float t) {
            pose.position.set(parent.position).fma(t, delta);
            pose.rotation.set(parent.rotation);
            if (spin.lengthSquared() > 0) pose.rotation.integrate(t, spin.x, spin.y, spin.z).normalize();
            return pose.box(index);
        }
    }

    static float radius(RigidBody b) {
        if (b.shape == RigidBody.Shape.CAPSULE) return b.halfSize.y - b.halfSize.x;
        if (b.shape == RigidBody.Shape.TRIANGULAR_PRISM)
            return new Vector3f(b.halfSize).mul(1,2,1).length();
        if (b.children.isEmpty()) return b.halfSize.length();
        float r = 0;
        for (var c : b.children)
            r = Math.max(r, new Vector3f(c.x(),c.y(),c.z()).length() + c.halfSide() * 1.733f);
        return r;
    }

    static Result cast(ContactCache.Pair pair, Vector3f displacement, Vector3f spinA, Vector3f spinB) {
        var a = new Path(pair.a(), pair.i(), displacement, spinA);
        var b = new Path(pair.b(), pair.j(), new Vector3f(), spinB);
        // Strict open bounds discard axis-aligned tangential passes before
        // the distance tolerance can turn a near-corner graze into an impulse.
        if (a.speed + b.speed == 0 && !a.at(0).bounds().swept(displacement).overlaps(b.at(0).bounds()))
            return null;
        float t = 0;
        for (int i = 0; i < LIMIT; i++) {
            var x = a.at(t);
            var y = b.at(t);
            var hit = BoxContact.separation(x, y);
            float gap = -hit.depth();
            var n = hit.normal();
            float closing = -displacement.dot(n);
            float bound = closing + a.speed + b.speed;
            if (bound <= 0) return null;
            float dt;
            if (a.speed + b.speed == 0) {
                if (gap <= EPS) return new Result(t, n);
                dt = gap / bound;
            } else if (gap > .005f) {
                dt = gap / bound;
            } else {
                // Near a separating/tangential contact the speed bound alone tends
                // to zero progress. Bound the curved motion of every vertex instead.
                dt = interval(a, x, b, y, n, gap, closing);
                if (dt == 0) return new Result(t, n);
            }
            if (dt > 1 - t) return null;
            if (!(t + dt > t)) return new Result(t, null);
            t += dt;
        }
        return new Result(t, null);
    }

    /** For each core-vertex pair the gap along a fixed world normal is at least
     * g + v*t - k*t²/2, with k bounding both centripetal accelerations.
     * Capsule radii are constant offsets. Only tolerate initial penetration. */
    private static float interval(Path a, RigidBody x, Path b, RigidBody y, Vector3f n, float gap, float closing) {
        var left = new ShapeGeometry(x);
        var right = new ShapeGeometry(y);
        float safe = safeAlong(a, left, b, right, n, gap, closing, null);
        // A supporting face can rotate with either body. Its plane remains a
        // valid separator, and avoids false stalls when two bodies roll together.
        if (safe < 1 && a.speed > 0)
            safe = Math.max(safe, safeAlong(a, left, b, right, n, gap, closing, a.spin));
        if (safe < 1 && b.speed > 0)
            safe = Math.max(safe, safeAlong(a, left, b, right, n, gap, closing, b.spin));
        return safe;
    }

    private static float safeAlong(Path a, ShapeGeometry left, Path b, ShapeGeometry right, Vector3f n,
                                   float gap, float closing, Vector3f frame) {
        float dt = Float.POSITIVE_INFINITY;
        var arm = new Vector3f();
        var velocity = new Vector3f();
        var dn = frame == null ? new Vector3f() : new Vector3f(frame).cross(n);
        float rate = frame == null ? 0 : frame.length();
        float maxSpeed = a.delta.length() + a.speed + b.speed;
        for (var p : left.vertices) {
            a.spin.cross(arm.set(p).sub(a.pose.position), velocity);
            float vx = velocity.dot(n);
            float ax = velocity.length() * a.spin.length();
            for (var q : right.vertices) {
                b.spin.cross(arm.set(q).sub(b.pose.position), velocity);
                float v = vx - velocity.dot(n) - closing;
                float k = ax + velocity.length() * b.spin.length();
                arm.set(p).sub(q);
                if (frame != null) {
                    v += dn.dot(arm);
                    k += rate * (2 * maxSpeed + rate * (arm.length() + maxSpeed));
                }
                float g = arm.dot(n) - left.radius - right.radius - Math.min(0, gap);
                if (g <= EPS && v < -1e-7f) return 0;
                if (k == 0 && v >= 0) continue;
                double distance = Math.max(g, EPS * .25f);
                double root = Math.sqrt(v * (double)v + 2 * k * distance);
                double safe = v <= 0 ? 2 * distance / (root - v) : (root + v) / k;
                dt = Math.min(dt, (float)safe);
            }
        }
        return dt;
    }

    static BoxContact.Hit linear(RigidBody a, RigidBody b, Vector3f motion) {
        var h = cast(new ContactCache.Pair(a, 0, b, 0), motion, new Vector3f(), new Vector3f());
        if (h == null) return null;
        if (h.normal == null) return new BoxContact.Hit(h.time, new Vector3f(motion).normalize().negate(), 0);
        return new BoxContact.Hit(h.time, h.normal, 0);
    }

    static BoxContact.Passage passage(RigidBody a, RigidBody b, Vector3f motion) {
        var end = new Path(a, 0, motion, new Vector3f()).at(1);
        var entry = BoxContact.overlaps(a,b) ? null : linear(a,b,motion);
        var exit = BoxContact.overlaps(end,b) ? null : linear(end,b,new Vector3f(motion).negate());
        double lo = entry == null ? -1 : entry.time();
        double hi = exit == null ? 2 : 1 - exit.time();
        if (lo >= hi) return null;
        float middle = (float) ((Math.max(0,lo) + Math.min(1,hi)) / 2);
        if (!BoxContact.overlaps(new Path(a, 0, motion, new Vector3f()).at(middle), b)) return null;
        return new BoxContact.Passage(lo, hi);
    }
}
