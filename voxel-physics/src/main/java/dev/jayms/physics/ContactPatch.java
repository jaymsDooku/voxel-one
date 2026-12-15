package dev.jayms.physics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.joml.Vector3f;

/** Shared world points at the current poses. The normal points from B to A. */
final class ContactPatch {
    private ContactPatch() {}

    private record Box(RigidBody body, Vector3f[] axes) {
        Box(RigidBody body) {
            this(body, new Vector3f[]{body.rotation.transformPositiveX(new Vector3f()),
                    body.rotation.transformPositiveY(new Vector3f()), body.rotation.transformPositiveZ(new Vector3f())});
        }

        int face(Vector3f n) {
            int best = 0;
            for (int i = 1; i < 3; i++)
                if (Math.abs(axes[i].dot(n)) > Math.abs(axes[best].dot(n))) best = i;
            return best;
        }

        Vector3f extent(int axis) {
            return new Vector3f(axes[axis]).mul(body.halfSize.get(axis));
        }

        Vector3f faceCenter(int face, Vector3f out) {
            return new Vector3f(body.position).fma(axes[face].dot(out) < 0 ? -1 : 1, extent(face));
        }

        Edge edge(Vector3f out) {
            int along = 0;
            for (int i = 1; i < 3; i++)
                if (Math.abs(axes[i].dot(out)) < Math.abs(axes[along].dot(out))) along = i;
            var center = new Vector3f(body.position);
            for (int i = 0; i < 3; i++) if (i != along)
                center.fma(axes[i].dot(out) < 0 ? -1 : 1, extent(i));
            return new Edge(center, axes[along], body.halfSize.get(along));
        }
    }

    private record Edge(Vector3f center, Vector3f direction, float half) {
        float clamp(float s) { return Math.max(-half, Math.min(half, s)); }

        Vector3f closestMidpoint(Edge other) {
            var delta = new Vector3f(other.center).sub(center);
            float dot = direction.dot(other.direction);
            float a = direction.dot(delta), b = other.direction.dot(delta);
            float s = clamp((a - dot * b) / Math.max(1e-10f, 1 - dot * dot));
            float t = other.clamp(s * dot - b);
            s = clamp(a + t * dot);
            return new Vector3f(center).fma(s, direction).add(other.center).fma(t, other.direction).mul(.5f);
        }
    }

    static List<Vector3f> points(RigidBody a, RigidBody b, Vector3f n) {
        if (!BoxContact.boxes(a, b)) return ShapeGeometry.points(a, b, n);
        if (BoxContact.aligned(a, b)) return rectangle(a, b, n);
        var x = new Box(a);
        var y = new Box(b);
        int i = x.face(n), j = y.face(n);
        float ax = Math.abs(x.axes[i].dot(n)), ay = Math.abs(y.axes[j].dot(n));
        var opposite = new Vector3f(n).negate();
        if (Math.max(ax, ay) < .999999f)
            return List.of(x.edge(opposite).closestMidpoint(y.edge(n)));
        return ax > ay ? face(x, i, y, j, opposite) : face(y, j, x, i, n);
    }

    private static List<Vector3f> rectangle(RigidBody a, RigidBody b, Vector3f n) {
        var first = a.bounds();
        var second = b.bounds();
        var center = new Vector3f();
        var half = new Vector3f();
        for (int i = 0; i < 3; i++) {
            float min = Math.max(first.min(i), second.min(i));
            float max = Math.min(first.max(i), second.max(i));
            float mid = (min + max) * .5f;
            if (min == first.min(i) && max == first.max(i)) mid = a.position.get(i);
            else if (min == second.min(i) && max == second.max(i)) mid = b.position.get(i);
            center.setComponent(i, mid);
            if (n.get(i) == 0) half.setComponent(i, (max - min) * .5f);
        }
        var other = new Vector3f(half);
        other.setComponent(n.x != 0 ? 1 : 0, n.x != 0 ? -half.y : -half.x);
        return List.of(center, new Vector3f(center).add(half), new Vector3f(center).sub(half),
                new Vector3f(center).add(other), new Vector3f(center).sub(other));
    }

    // Clip the incident rectangle against the four reference side planes.
    private static List<Vector3f> face(Box ref, int i, Box incident, int j, Vector3f out) {
        var origin = ref.faceCenter(i, out);
        var center = incident.faceCenter(j, new Vector3f(out).negate());
        var u = incident.extent((j + 1) % 3);
        var v = incident.extent((j + 2) % 3);
        List<Vector3f> points = List.of(new Vector3f(center).add(u).add(v), new Vector3f(center).sub(u).add(v),
                new Vector3f(center).sub(u).sub(v), new Vector3f(center).add(u).sub(v));
        for (int k = 0; k < 3; k++) if (k != i) {
            var axis = ref.axes[k];
            float half = ref.body.halfSize.get(k);
            points = clip(points, origin, axis, half);
            points = clip(points, origin, new Vector3f(axis).negate(), half);
        }
        var patch = new ArrayList<Vector3f>();
        var mean = new Vector3f();
        for (var p : points) {
            float gap = new Vector3f(p).sub(origin).dot(out);
            if (gap > .0021f) continue;
            p.fma(-.5f * gap, out);
            patch.add(p);
            mean.add(p);
        }
        if (patch.isEmpty()) return List.of(incident.edge(new Vector3f(out).negate()).closestMidpoint(ref.edge(out)));
        // Solve the centre first to keep a symmetric load free of artificial spin.
        patch.sort(Comparator.comparingDouble((Vector3f p) -> p.x).thenComparingDouble(p -> p.y).thenComparingDouble(p -> p.z));
        if (patch.size() > 1) patch.add(0, mean.div(patch.size()));
        return patch;
    }

    private static List<Vector3f> clip(List<Vector3f> input, Vector3f origin, Vector3f axis, float half) {
        if (input.isEmpty()) return input;
        var result = new ArrayList<Vector3f>();
        var prev = input.get(input.size() - 1);
        float d = new Vector3f(prev).sub(origin).dot(axis) - half;
        for (var p : input) {
            float next = new Vector3f(p).sub(origin).dot(axis) - half;
            if ((d > 0) != (next > 0)) result.add(new Vector3f(prev).lerp(p, d / (d - next)));
            if (next <= 0) result.add(p);
            prev = p;
            d = next;
        }
        return result;
    }
}
