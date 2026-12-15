package dev.jayms.physics;

import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3f;

/** Separating axes for two boxes with fixed orientation during relative translation. */
final class BoxContact {
    private BoxContact() {}

    /** Normal points from B toward A. Depth is zero at first impact. */
    record Hit(float time, Vector3f normal, float depth) {}

    static boolean boxes(RigidBody a, RigidBody b) {
        return a.shape == RigidBody.Shape.BOX && b.shape == RigidBody.Shape.BOX;
    }

    static Hit separation(RigidBody a, RigidBody b) {
        if (!boxes(a, b)) return ShapeGeometry.separation(a, b);
        var test = new Interval(a, b, new Vector3f());
        test.measure = true;
        intersect(test);
        return new Hit(0, test.shallowNormal, (float) test.depth);
    }

    static boolean aligned(RigidBody a, RigidBody b) {
        return boxes(a, b) && a.rotation.x == 0 && a.rotation.y == 0 && a.rotation.z == 0
                && b.rotation.x == 0 && b.rotation.y == 0 && b.rotation.z == 0;
    }

    static Hit contact(RigidBody a, RigidBody b) {
        if (!boxes(a, b)) {
            var hit = separation(a, b);
            return hit.depth >= -2e-6f ? hit : null;
        }
        if (aligned(a, b)) {
            var box = a.bounds();
            var other = b.bounds();
            if (!box.expanded(.002f).overlaps(other)) return null;
            var normal = box.penetrationNormal(other);
            return new Hit(0, normal, box.penetration(other, normal));
        }
        return sweep(a, b, new Vector3f());
    }

    /** Permit the CCD clearance on a previously established contact only. */
    static Hit persistent(RigidBody a, RigidBody b) {
        if (!boxes(a, b)) {
            var hit = separation(a, b);
            return hit.depth >= -.002f ? hit : null;
        }
        if (aligned(a, b)) return contact(a, b);
        var interval = new Interval(a, b, new Vector3f());
        interval.margin = .002;
        if (intersect(interval) == null) return null;
        return new Hit(0, interval.shallowNormal, (float) interval.depth);
    }

    static Hit sweep(RigidBody a, RigidBody b, Vector3f motion) {
        if (!boxes(a, b)) return ShapeSweep.linear(a, b, motion);
        if (aligned(a, b)) {
            var hit = a.bounds().sweep(b.bounds(), motion);
            return hit == null ? null : new Hit(hit.time(), hit.normal(), 0);
        }
        var interval = intersect(a, b, motion);
        if (interval == null) return null;
        if (interval.depth > 0)
            return new Hit(0, interval.shallowNormal, (float) interval.depth);
        if (interval.enter < 0 || interval.enter > 1 || interval.enter >= interval.exit) return null;
        return new Hit((float) interval.enter, interval.enterNormal, 0);
    }

    static boolean overlaps(RigidBody a, RigidBody b) {
        if (!a.bounds().overlaps(b.bounds())) return false;
        if (!boxes(a,b)) return separation(a,b).depth > 0;
        return aligned(a, b) || intersect(a, b, new Vector3f()) != null;
    }

    record Passage(double enter, double exit) {}

    /** A nonempty open interval is required, including for a complete crossing. */
    static Passage passage(RigidBody a, RigidBody b, Vector3f motion) {
        if (!a.bounds().swept(motion).overlaps(b.bounds())) return null;
        if (!boxes(a,b)) return ShapeSweep.passage(a,b,motion);
        var interval = intersect(a, b, motion);
        if (interval == null || Math.max(0, interval.enter) >= Math.min(1, interval.exit)) return null;
        return new Passage(interval.enter, interval.exit);
    }

    private static final Vector3d[] WORLD_AXES = {
            new Vector3d(1, 0, 0), new Vector3d(0, 1, 0), new Vector3d(0, 0, 1)
    };

    private static Vector3d[] axes(RigidBody body) {
        if (body.rotation.x == 0 && body.rotation.y == 0 && body.rotation.z == 0) return WORLD_AXES;
        var q = new Quaterniond(body.rotation).normalize();
        return new Vector3d[]{q.transform(new Vector3d(1, 0, 0)),
                q.transform(new Vector3d(0, 1, 0)), q.transform(new Vector3d(0, 0, 1))};
    }

    private static Interval intersect(RigidBody a, RigidBody b, Vector3f motion) {
        return intersect(new Interval(a, b, motion));
    }

    private static Interval intersect(Interval interval) {
        for (var axis : interval.u) if (!interval.clip(axis)) return null;
        if (interval.u != interval.v) {
            for (var axis : interval.v) if (!interval.clip(axis)) return null;
            var cross = new Vector3d();
            for (var u : interval.u) for (var v : interval.v) {
                u.cross(v, cross);
                if (cross.lengthSquared() > 1e-24 && !interval.clip(cross.normalize())) return null;
            }
        }
        return interval;
    }

    private static final class Interval {
        private final Vector3d[] u, v;
        private final Vector3f halfA, halfB;
        private final Vector3d offset, motion;
        private double enter = Double.NEGATIVE_INFINITY, exit = Double.POSITIVE_INFINITY;
        private double margin;
        private boolean measure;
        private double depth = Double.POSITIVE_INFINITY;
        private final Vector3f shallowNormal = new Vector3f(), enterNormal = new Vector3f();

        Interval(RigidBody a, RigidBody b, Vector3f displacement) {
            u = axes(a);
            v = axes(b);
            halfA = a.halfSize;
            halfB = b.halfSize;
            offset = new Vector3d(a.position).sub(new Vector3d(b.position));
            motion = new Vector3d(displacement);
        }

        private static double radius(Vector3d n, Vector3d[] basis, Vector3f half) {
            return Math.abs(n.dot(basis[0])) * half.x + Math.abs(n.dot(basis[1])) * half.y
                    + Math.abs(n.dot(basis[2])) * half.z;
        }

        // Prefer the most X-aligned axis, then Y, for equal depths or times.
        private static boolean prefer(Vector3d axis, Vector3f current) {
            float x = Math.abs((float) axis.x), y = Math.abs((float) axis.y);
            if (x != Math.abs(current.x)) return x > Math.abs(current.x);
            if (y != Math.abs(current.y)) return y > Math.abs(current.y);
            // Resolve mirrored-axis ties independently of axis sign.
            float xy = (float) axis.x * (float) axis.y;
            if (xy != current.x * current.y) return xy > current.x * current.y;
            return ((float) axis.x + (float) axis.y) * (float) axis.z > (current.x + current.y) * current.z;
        }

        /** Intersect |distance + t * speed| < radius on this unit axis. */
        boolean clip(Vector3d axis) {
            double radius = radius(axis, u, halfA) + radius(axis, v, halfB);
            double distance = axis.dot(offset);
            double speed = axis.dot(motion);
            double penetration = radius - Math.abs(distance);
            // The inputs are float poses. A shared tilted face can project a
            // fraction of an ulp inside even during exactly tangential travel.
            if (!measure && margin == 0 && u != v && Math.abs(penetration) <= Math.ulp((float) radius)
                    && Math.abs(speed) <= Math.ulp((float) motion.length())) return false;
            if (penetration < depth || penetration == depth && prefer(axis, shallowNormal)) {
                depth = penetration;
                shallowNormal.set(axis).mul(distance < 0 ? -1 : 1);
            }
            if (measure) return true;
            if (Math.abs(speed) < 1e-12) return penetration > -margin;
            double t0 = (-radius - distance) / speed;
            double t1 = (radius - distance) / speed;
            double near = Math.min(t0, t1);
            if (near > enter || near == enter && prefer(axis, enterNormal)) {
                enter = near;
                enterNormal.set(axis).mul(speed > 0 ? -1 : 1);
            }
            exit = Math.min(exit, Math.max(t0, t1));
            return enter < exit && exit > 0 && enter <= 1;
        }
    }
}
