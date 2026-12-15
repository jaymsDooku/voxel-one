package dev.jayms.physics;

import dev.jayms.physics.ContactImpulse.Point;
import java.util.*;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Tick-boundary support graph plus per-contact accumulated impulses. */
final class ContactCache {
    record Pose(Vector3f position, Quaternionf rotation, Vector3f half, boolean kinematic) {
        Pose(RigidBody b) {
            this(new Vector3f(b.position), new Quaternionf(b.rotation), new Vector3f(b.halfSize), b.kinematic);
        }

        boolean changed(RigidBody b) {
            return !position.equals(b.position) || !rotation.equals(b.rotation)
                    || !half.equals(b.halfSize) || kinematic != b.kinematic;
        }
    }

    record Pair(RigidBody a, int i, RigidBody b, int j) {
        RigidBody first() { return a.box(i); }
        RigidBody second() { return b.box(j); }
    }

    record Patch(Vector3f normal, List<Point> points) {}

    final Map<Pair, Patch> patches = new HashMap<>();
    final Map<RigidBody, Pose> poses = new IdentityHashMap<>();
    private final Set<Pair> solved = new LinkedHashSet<>();
    int reused;

    private static boolean dynamic(RigidBody b) {
        return !b.kinematic && b.inverseMass > 0;
    }

    private static boolean active(RigidBody b) {
        return (dynamic(b) && !b.sleeping) || movingSupport(b);
    }

    void remove(RigidBody body) {
        var wake = new HashSet<RigidBody>();
        for (var pair : patches.keySet()) {
            if (pair.a == body && dynamic(pair.b)) wake.add(pair.b);
            if (pair.b == body && dynamic(pair.a)) wake.add(pair.a);
        }
        includeConnected(wake);
        wake.forEach(RigidBody::wake);
        poses.remove(body);
        patches.keySet().removeIf(pair -> pair.a == body || pair.b == body);
        solved.removeIf(pair -> pair.a == body || pair.b == body);
    }

    static IdentityHashMap<RigidBody, Integer> index(List<RigidBody> bodies) {
        var ids = new IdentityHashMap<RigidBody, Integer>(bodies.size());
        for (int i = 0; i < bodies.size(); i++) ids.put(bodies.get(i), i);
        return ids;
    }

    IdentityHashMap<RigidBody, Integer> begin(List<RigidBody> bodies) {
        var ids = index(bodies);
        solved.clear();
        reused = 0;
        if (patches.isEmpty()) return ids;
        var wake = new HashSet<RigidBody>();
        var discard = new ArrayList<Pair>();
        for (var pair : patches.keySet()) {
            var a = pair.a();
            var b = pair.b();
            boolean invalid = !ids.containsKey(a) || !ids.containsKey(b) || ids.get(a) >= ids.get(b)
                    || a.trigger || b.trigger || !a.interacts(b)
                    || poses.get(a).changed(a) || poses.get(b).changed(b);
            if (invalid || movingSupport(a) || movingSupport(b)) {
                if (dynamic(a)) wake.add(a);
                if (dynamic(b)) wake.add(b);
            }
            if (invalid) discard.add(pair);
        }
        // Traverse the previous graph, including edges about to disappear.
        includeConnected(wake);
        for (var b : wake) if (ids.containsKey(b)) b.wake();
        discard.forEach(patches::remove);
        return ids;
    }

    private static boolean movingSupport(RigidBody b) {
        return b.kinematic && (b.velocity.lengthSquared() > 0 || b.angularVelocity.lengthSquared() > 0);
    }

    BoxContact.Hit contact(Pair pair) {
        var a = pair.first();
        var b = pair.second();
        if (!BoxContact.aligned(a, b) && !a.bounds().expanded(.002f).overlaps(b.bounds())) return null;
        return patches.containsKey(pair) ? BoxContact.persistent(a, b) : BoxContact.contact(a, b);
    }

    void resolve(Pair key, Vector3f normal, boolean afterSweep) {
        var a = key.a;
        var b = key.b;
        var firstBox = key.first();
        var secondBox = key.second();
        float friction = (float) Math.sqrt(firstBox.friction * secondBox.friction);
        if (!active(a) && !active(b)) return;
        float grip = ContactImpulse.grip(a, b, firstBox.friction, secondBox.friction);
        boolean first = solved.add(key);
        var patch = patches.get(key);
        // Rolling changes the material point touching the ground during the
        // sweep. Re-anchor at the final pose without warming a second time.
        boolean refresh = afterSweep && !BoxContact.boxes(firstBox, secondBox);
        if (first || refresh || patch == null || patch.normal.dot(normal) < .999f) {
            // Restitution belongs to impacts only. Never replay a bounce as a support impulse.
            var positions = ContactPatch.points(firstBox, secondBox, normal);
            if (Math.abs(new Vector3f(a.velocity).sub(b.velocity).dot(normal)) >= .5f
                    || ContactImpulse.impact(a, b, positions, normal)) {
                patches.remove(key);
                ContactImpulse.resolve(a, b, normal, positions, friction, grip,
                        Math.max(firstBox.restitution, secondBox.restitution));
                return;
            }
            var points = new ArrayList<Point>();
            var old = (first || refresh) && patch != null && patch.normal.dot(normal) >= .999f
                    ? new ArrayList<>(patch.points) : new ArrayList<Point>();
            for (var position : positions) {
                var point = Point.at(a, b, position);
                match(point, old, normal);
                points.add(point);
            }
            patch = new Patch(new Vector3f(normal), points);
            patches.put(key, patch);
        }
        for (var point : patch.points) point.solve(a, b, patch.normal, first && point.load > 0, friction, grip);
    }

    private void match(Point point, List<Point> old, Vector3f normal) {
        Point best = null;
        float distance = .02f * .02f;
        for (var candidate : old) {
            float d = Math.max(point.localA.distanceSquared(candidate.localA),
                    point.localB.distanceSquared(candidate.localB));
            if (d < distance) {
                distance = d;
                best = candidate;
            }
        }
        if (best != null) {
            old.remove(best);
            point.load = best.load;
            point.tangent.set(best.tangent).fma(-normal.dot(best.tangent), normal);
            if (point.load > 0) reused++;
        }
    }

    // Sleep a connected group together. Otherwise the last awake box wakes
    // its quiet neighbors with every support impulse.
    void sleep(List<RigidBody> bodies) {
        var awake = new HashSet<RigidBody>();
        for (var b : bodies) if (dynamic(b) && b.quietTime <= .75f) awake.add(b);
        includeConnected(awake);
        for (var b : bodies) if (dynamic(b) && !b.trigger && !awake.contains(b)) {
            b.sleeping = true;
            b.velocity.zero();
            b.angularVelocity.zero();
        }
    }

    void includeConnected(Set<RigidBody> awake) {
        if (awake.isEmpty() || patches.isEmpty()) return;
        var neighbors = new HashMap<RigidBody, List<RigidBody>>();
        for (var pair : patches.keySet()) {
            if (!dynamic(pair.a()) || !dynamic(pair.b())) continue;
            neighbors.computeIfAbsent(pair.a(), ignored -> new ArrayList<>()).add(pair.b());
            neighbors.computeIfAbsent(pair.b(), ignored -> new ArrayList<>()).add(pair.a());
        }
        var queue = new ArrayDeque<>(awake);
        while (!queue.isEmpty()) {
            for (var other : neighbors.getOrDefault(queue.remove(), List.of()))
                if (awake.add(other)) queue.add(other);
        }
    }

    void finish() {
        // Apply the final support load once, independent of solver iterations.
        for (var pair : solved) {
            if (pair.a.rollingResistance <= 0 && pair.b.rollingResistance <= 0) continue;
            var patch = patches.get(pair);
            if (patch == null) continue;
            float load = 0;
            for (var point : patch.points) load += point.load;
            ContactImpulse.roll(pair.a, pair.b, patch.normal, load);
        }
        poses.clear();
        patches.keySet().removeIf(pair -> BoxContact.persistent(pair.first(), pair.second()) == null);
        for (var pair : patches.keySet()) {
            poses.computeIfAbsent(pair.a(), Pose::new);
            poses.computeIfAbsent(pair.b(), Pose::new);
        }
    }
}
