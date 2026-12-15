package dev.jayms.physics;

import static dev.jayms.physics.RigidBody.Shape.*;

import java.util.*;
import org.joml.Vector3f;

/** A capsule is a segment plus a ball. Boxes and prisms use their exact polyhedral cores. */
final class ShapeGeometry {
    final Vector3f[] vertices;
    final int[][] edges;
    final Vector3f[] faces;
    final float radius;

    private static final int[][] BOX_EDGES = {{0,1},{2,3},{4,5},{6,7},{0,2},{1,3},{4,6},{5,7},{0,4},{1,5},{2,6},{3,7}};
    private static final int[][] PRISM_EDGES = {{0,1},{1,2},{2,0},{3,4},{4,5},{5,3},{0,3},{1,4},{2,5}};
    private static final int[][] SEGMENT = {{0,1}};

    ShapeGeometry(RigidBody body) {
        var h = body.halfSize;
        radius = body.shape == CAPSULE ? h.x : 0;
        if (body.shape == CAPSULE) {
            vertices = new Vector3f[]{new Vector3f(0, h.x - h.y, 0), new Vector3f(0, h.y - h.x, 0)};
            edges = SEGMENT;
            faces = new Vector3f[0];
        } else if (body.shape == TRIANGULAR_PRISM) {
            vertices = new Vector3f[6];
            for (int i = 0; i < 6; i += 3) {
                float z = i == 0 ? -h.z : h.z;
                vertices[i] = new Vector3f(-h.x, -h.y, z);
                vertices[i+1] = new Vector3f(h.x, -h.y, z);
                vertices[i+2] = new Vector3f(0, 2*h.y, z);
            }
            faces = new Vector3f[]{new Vector3f(0,1,0), new Vector3f(0,0,1),
                    new Vector3f(3*h.y,h.x,0).normalize(), new Vector3f(-3*h.y,h.x,0).normalize()};
            edges = PRISM_EDGES;
        } else {
            vertices = new Vector3f[8];
            for (int i = 0; i < 8; i++) vertices[i] = new Vector3f(
                    (i&1)==0 ? -h.x : h.x, (i&2)==0 ? -h.y : h.y, (i&4)==0 ? -h.z : h.z);
            faces = new Vector3f[]{new Vector3f(1,0,0), new Vector3f(0,1,0), new Vector3f(0,0,1)};
            edges = BOX_EDGES;
        }
        for (var v : vertices) v.rotate(body.rotation).add(body.position);
        for (var n : faces) n.rotate(body.rotation);
    }

    static Aabb bounds(RigidBody body) {
        var g = new ShapeGeometry(body);
        var lo = new Vector3f(g.vertices[0]);
        var hi = new Vector3f(lo);
        for (var v : g.vertices) {
            lo.min(v);
            hi.max(v);
        }
        float r = g.radius;
        return new Aabb(lo.x-r,lo.y-r,lo.z-r,hi.x+r,hi.y+r,hi.z+r);
    }

    float min(Vector3f n) {
        float lo = Float.POSITIVE_INFINITY;
        for (var v : vertices) lo = Math.min(lo, v.dot(n));
        return lo - radius;
    }

    float max(Vector3f n) {
        float hi = Float.NEGATIVE_INFINITY;
        for (var v : vertices) hi = Math.max(hi, v.dot(n));
        return hi + radius;
    }

    private static Vector3f closest(Vector3f p, Vector3f a, Vector3f b) {
        var edge = new Vector3f(b).sub(a);
        float square = edge.lengthSquared();
        float t = square == 0 ? 0 : Math.max(0, Math.min(1, new Vector3f(p).sub(a).dot(edge) / square));
        return new Vector3f(a).fma(t, edge);
    }

    private boolean contains(Vector3f point) {
        if (radius > 0) return closest(point, vertices[0], vertices[1]).distance(point) <= radius + .00005f;
        for (var axis : faces) {
            float projection = point.dot(axis);
            if (projection > max(axis) + .00005f || projection < min(axis) - .00005f) return false;
        }
        return true;
    }

    /** Maximum separating gap is a lower bound on Euclidean distance. Positive depth means penetration. */
    static BoxContact.Hit separation(RigidBody a, RigidBody b) {
        var left = new ShapeGeometry(a);
        var right = new ShapeGeometry(b);
        var test = new Axes(left, right);
        for (var n : left.faces) test.axis(n);
        for (var n : right.faces) test.axis(n);
        var da = new Vector3f();
        var db = new Vector3f();
        var cross = new Vector3f();
        for (var e : left.edges) {
            da.set(left.vertices[e[0]]).sub(left.vertices[e[1]]);
            for (var f : right.edges) {
                db.set(right.vertices[f[0]]).sub(right.vertices[f[1]]);
                test.axis(da.cross(db, cross));
            }
        }
        // Rounded caps and vertex/edge Voronoi regions need additional axes.
        if (left.radius > 0 || right.radius > 0) {
            test.verticesToEdges(left, right);
            test.verticesToEdges(right, left);
        }
        if (left.radius > 0 && right.radius > 0) {
            // Collinear, partially overlapping segments still need a radial
            // separator. Their endpoint axes alone can overestimate depth.
            da.set(left.vertices[0]).sub(left.vertices[1]);
            if (da.lengthSquared() == 0) da.set(right.vertices[0]).sub(right.vertices[1]);
            test.axis(da.cross(0, 1, 0, cross));
            test.axis(da.cross(1, 0, 0, cross));
            if (test.normal.lengthSquared() == 0) test.axis(new Vector3f(1, 0, 0));
        }
        return new BoxContact.Hit(0, test.normal, -test.gap);
    }

    private static final class Axes {
        final ShapeGeometry a, b;
        final Vector3f normal = new Vector3f();
        float gap = Float.NEGATIVE_INFINITY;

        Axes(ShapeGeometry a, ShapeGeometry b) { this.a = a; this.b = b; }

        void axis(Vector3f n) {
            if (n.lengthSquared() < 1e-18f) return;
            n.normalize();
            float positive = a.min(n) - b.max(n);
            float negative = b.min(n) - a.max(n);
            float separation = Math.max(positive, negative);
            if (separation > gap || separation == gap && (Math.abs(n.x) > Math.abs(normal.x)
                    || Math.abs(n.x) == Math.abs(normal.x) && Math.abs(n.y) > Math.abs(normal.y))) {
                gap = separation;
                normal.set(n).mul(positive >= negative ? 1 : -1);
            }
        }

        void verticesToEdges(ShapeGeometry x, ShapeGeometry y) {
            for (var p : x.vertices) for (var e : y.edges)
                axis(closest(p, y.vertices[e[0]], y.vertices[e[1]]).sub(p));
        }
    }

    private List<Vector3f> support(Vector3f n) {
        var points = new ArrayList<Vector3f>();
        float top = max(n) - radius;
        for (var v : vertices)
            if (v.dot(n) >= top - .002f) points.add(new Vector3f(v).fma(radius, n));
        return points;
    }

    private static void include(List<Vector3f> result, List<Vector3f> support, ShapeGeometry other,
                                Vector3f n, float offset) {
        for (var v : support) {
            float gap = offset - v.dot(n);
            if (!other.contains(new Vector3f(v).fma(gap, n))) continue;
            var center = new Vector3f(v).fma(.5f * gap, n);
            if (result.stream().noneMatch(p -> p.distanceSquared(center) < 1e-10f)) result.add(center);
        }
    }

    static List<Vector3f> points(RigidBody a, RigidBody b, Vector3f n) {
        var left = new ShapeGeometry(a);
        var right = new ShapeGeometry(b);
        var x = left.support(new Vector3f(n).negate());
        var y = right.support(n);
        var result = new ArrayList<Vector3f>();
        include(result, x, right, n, right.max(n));
        include(result, y, left, n, left.min(n));
        if (result.isEmpty()) {
            // Crossing support edges can intersect without containing either endpoint.
            float best = Float.POSITIVE_INFINITY;
            var witness = new Vector3f();
            for (var p : x) for (var q : x) for (var r : y) for (var s : y) {
                var u = new Vector3f(q).sub(p);
                var v = new Vector3f(s).sub(r);
                var w = new Vector3f(p).sub(r);
                float uv = u.dot(v), vv = v.dot(v);
                float denom = u.lengthSquared() * vv - uv * uv;
                float t = denom > 1e-15f ? Math.max(0, Math.min(1, (uv*w.dot(v) - vv*w.dot(u))/denom)) : 0;
                var second = closest(new Vector3f(p).fma(t,u), r,s);
                var first = closest(second,p,q);
                float d = first.distanceSquared(second);
                if (d < best) {
                    best = d;
                    witness.set(first).lerp(second,.5f);
                }
            }
            result.add(witness);
        }
        if (result.size() > 1) {
            var mean = new Vector3f();
            result.forEach(mean::add);
            result.add(0, mean.div(result.size()));
        }
        return result;
    }

    static Aabb.Hit ray(RigidBody body, Vector3f origin, Vector3f direction, float distance) {
        var g = new ShapeGeometry(body);
        if (g.contains(origin)) return new Aabb.Hit(0, new Vector3f());
        if (distance == 0) return null;
        float t = 0;
        var normal = new Vector3f();
        if (g.radius == 0) {
            float exit = distance;
            for (var face : g.faces) for (int sign : new int[]{-1,1}) {
                var n = new Vector3f(face).mul(sign);
                float gap = origin.dot(n) - g.max(n), speed = direction.dot(n);
                if (speed == 0 && gap > 0) return null;
                if (speed > 0) exit = Math.min(exit, -gap / speed);
                if (speed < 0 && -gap / speed > t) {
                    t = -gap / speed;
                    normal.set(n);
                }
            }
            if (t > exit) return null;
        } else {
            for (int i = 0; ; i++) {
                var p = new Vector3f(origin).fma(t, direction);
                normal.set(p).sub(closest(p,g.vertices[0],g.vertices[1]));
                float gap = normal.length() - g.radius;
                normal.normalize();
                if (gap < 1e-6f) break;
                float closing = -direction.dot(normal);
                if (i == 48 || closing <= 0) return null;
                t += gap / closing;
                if (t > distance) return null;
            }
        }
        return new Aabb.Hit(t / distance, normal);
    }
}
