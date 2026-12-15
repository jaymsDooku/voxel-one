package dev.jayms.physics;

import java.io.*;
import java.util.*;
import org.joml.Vector3f;

/** Per-world scheduling state. Static boundaries never bridge two dynamic islands. */
final class IslandSchedule {
    enum Band { NEAR, MIDDLE, FAR }
    private static final class Node {
        final RigidBody body;
        ContactCache.Pose pose;
        int layer, mask, previousLinks, links;
        boolean trigger, sleeping;
        Band band;
        // Transient disjoint set, rooted at the lowest world index.
        Node root;
        int index, passes;
        boolean urgent, awake, keepAwake;
        Aabb sweep;
        Node(RigidBody body) { this.body = body; }
        Node find() {
            while (root != root.root) root = root.root;
            return root;
        }
        boolean dynamic() { return body.inverseMass > 0 && !body.kinematic; }
        void remember() {
            pose = new ContactCache.Pose(body);
            layer = body.layer;
            mask = body.mask;
            trigger = body.trigger;
            sleeping = body.sleeping;
            previousLinks = links;
        }
    }

    private final LinkedHashSet<RigidBody> candidates = new LinkedHashSet<>();
    private final Map<RigidBody, Node> nodes = new IdentityHashMap<>();
    private final Map<Constraints.Joint, Node> owners = new IdentityHashMap<>();
    // Previous strength belongs to the last solve, even if the owner edits a limit
    // before taking the next snapshot.
    private final Map<Constraints.Joint, Float> strengths = new IdentityHashMap<>();
    private final Vector3f gravity = new Vector3f();
    private int limit, wakes;
    private boolean unknown, initialized;

    private static Band band(float distance, Band previous) {
        float near = previous == Band.NEAR ? 14 : 12;
        float far = previous == Band.FAR ? 30 : 32;
        return distance <= near ? Band.NEAR : distance > far ? Band.FAR : Band.MIDDLE;
    }

    // The ordinary solver has no joint history. Release sleepers that would
    // otherwise lose their wake path if the owner removes a joint after opt-out.
    void disable(PhysicsWorld world) {
        var wake = new HashSet<RigidBody>();
        for (var b : world.bodies) {
            var n = nodes.get(b);
            if (n != null && n.previousLinks > 0 && n.dynamic() && b.sleeping) wake.add(b);
        }
        world.contacts.includeConnected(wake);
        for (var b : world.bodies) if (wake.contains(b)) b.wake();
    }

    void begin(PhysicsWorld world, float h, SpatialGrid<RigidBody> grid) {
        limit = world.iterations;
        wakes = 0;
        unknown = false;
        owners.clear();
        int index = 0;
        for (var body : world.bodies) {
            var n = nodes.computeIfAbsent(body, Node::new);
            n.index = index++;
            n.root = n;
            n.links = 0;
            boolean changed = n.pose == null ? initialized : n.pose.changed(body) || n.layer != body.layer
                    || n.mask != body.mask || n.trigger != body.trigger;
            n.urgent = changed || (body.kinematic &&
                    (body.velocity.lengthSquared() > 0 || body.angularVelocity.lengthSquared() > 0));
            n.awake = n.keepAwake = false;
            if (n.dynamic()) {
                n.band = band(body.position.distance(world.focus), n.band);
                n.awake = !body.sleeping;
                n.urgent |= (initialized && !gravity.equals(world.gravity)) || (n.sleeping && !body.sleeping)
                        || body.force.lengthSquared() > 0 || body.torque.lengthSquared() > 0
                        || body.velocity.lengthSquared() > .25f || body.angularVelocity.lengthSquared() > .25f
                        || (body.sleeping && (body.velocity.lengthSquared() > 0 || body.angularVelocity.lengthSquared() > 0));
            }
            n.sweep = world.sweptBounds(body, h).expanded(.002f);
        }
        nodes.values().removeIf(n -> n.index >= world.bodies.size() || world.bodies.get(n.index) != n.body);
        gravity.set(world.gravity);
        for (var pair : world.contacts.patches.keySet()) link(nodes.get(pair.a()), nodes.get(pair.b()));
        for (var joint : world.joints) {
            if (joint.broken()) continue;
            if (joint instanceof Constraints.Distance d) joint(joint, d.a, d.b);
            else if (joint instanceof Constraints.Hinge hng) joint(joint, hng.a, hng.b);
            else if (joint instanceof Constraints.Spring s) joint(joint, s.a, s.b);
            else if (joint instanceof TravelJoint t) joint(joint, t.a, t.b);
            else promoteAll();
        }
        strengths.keySet().retainAll(owners.keySet());
        grid.rebuild(world.bodies, b -> nodes.get(b).sweep);
        for (var body : world.bodies) {
            var n = nodes.get(body);
            if (!n.dynamic() || body.trigger) continue;
            for (var other : grid.query(n.sweep, candidates)) {
                var m = nodes.get(other);
                if (body == other || other.trigger || !body.interacts(other)
                        || (m.dynamic() && m.index < n.index) || !n.sweep.overlaps(m.sweep)) continue;
                // On first use adopt resting groups, but catch an obstacle inserted
                // between the last ordinary step and opt-in.
                if (!initialized && (body.sleeping || other.sleeping) && penetrates(body, other))
                    n.urgent = true;
                link(n, m);
            }
        }
        candidates.clear();
        for (var n : nodes.values()) if (n.dynamic()) {
            var island = n.find();
            island.awake |= n.awake;
            island.urgent |= n.urgent || n.links != n.previousLinks;
            if (n.band.ordinal() < island.band.ordinal()) island.band = n.band;
        }
        for (var n : nodes.values()) if (n.dynamic()) {
            var island = n.find();
            n.band = island.band;
            if (island.urgent || island.awake) wake(n);
            if (!island.awake && !island.urgent) island.passes = 0;
            else if (!initialized || island.urgent || island.band == Band.NEAR) island.passes = limit;
            else island.passes = Math.min(limit, island.band == Band.MIDDLE ? 7 : 4);
        }
        initialized = true;
    }

    private static boolean penetrates(RigidBody a, RigidBody b) {
        for (int i = 0; i < a.boxCount(); i++) for (int j = 0; j < b.boxCount(); j++) {
            var hit = BoxContact.contact(a.box(i), b.box(j));
            if (hit != null && hit.depth() > .002f) return true;
        }
        return false;
    }

    private void wake(Node n) {
        if (n.body.sleeping) {
            n.body.wake();
            wakes++;
        } else if (n.sleeping) wakes++; // External impulse or invalidated support.
        n.sleeping = false;
    }

    private void promoteAll() {
        unknown = true;
        for (var n : nodes.values()) n.urgent = true;
    }

    private void joint(Constraints.Joint joint, RigidBody a, RigidBody b) {
        Node x = nodes.get(a), y = nodes.get(b);
        if (x == null || y == null) {
            promoteAll();
            return;
        }
        x.links++;
        y.links++;
        if (requiresFullSolve(joint)) {
            if (x.dynamic()) x.urgent = true;
            if (y.dynamic()) y.urgent = true;
        }
        link(x, y);
        owners.put(joint, x.dynamic() ? x : y);
    }

    private boolean requiresFullSolve(Constraints.Joint joint) {
        float limit;
        if (joint instanceof Constraints.Distance d) limit = d.breakForce;
        else if (joint instanceof Constraints.Hinge h) limit = h.breakForce;
        else return true; // Springs and travel joints always get full work.
        Float previous = strengths.get(joint);
        if (previous != null && Float.compare(previous, limit) == 0) return false;
        strengths.put(joint, limit);
        return true;
    }

    private static Node link(Node x, Node y) {
        if (!x.dynamic()) { y.urgent |= x.urgent; return y.find(); }
        if (!y.dynamic()) { x.urgent |= y.urgent; return x.find(); }
        x = x.find();
        y = y.find();
        if (x.index < y.index) return y.root = x;
        return x.root = y;
    }

    // A new contact can appear after integration, CCD redirection or a joint correction.
    void impact(RigidBody a, RigidBody b) {
        Node x = nodes.get(a), y = nodes.get(b);
        boolean merge = x.dynamic() && y.dynamic() && x.find() != y.find();
        var island = link(x, y);
        if (merge) island.band = x.band.ordinal() < y.band.ordinal() ? x.band : y.band;
        if (island.passes == limit && !merge) return;
        island.passes = limit;
        for (var n : nodes.values()) if (n.dynamic() && n.find() == island) {
            n.band = island.band;
            wake(n);
        }
    }

    private int passes(RigidBody b) {
        var n = nodes.get(b);
        return n.dynamic() ? n.find().passes : 0;
    }

    boolean solve(RigidBody a, RigidBody b, int iteration) {
        return Math.max(passes(a), passes(b)) > iteration;
    }

    boolean solve(Constraints.Joint joint, int iteration) {
        var owner = owners.get(joint);
        return owner == null || owner.find().passes > iteration;
    }

    boolean pending(int iteration) {
        for (var n : nodes.values()) if (n.dynamic() && n.find().passes > iteration) return true;
        return unknown;
    }

    void finish(PhysicsDiagnostics diagnostics) {
        for (var entry : owners.entrySet()) if (entry.getKey().broken()) {
            strengths.remove(entry.getKey());
            entry.getValue().find().keepAwake = true;
        }
        // Preserve the ordinary sleep threshold, including bodies joined only by constraints.
        for (var n : nodes.values()) if (n.dynamic() && n.body.quietTime <= .75f) n.find().keepAwake = true;
        for (var n : nodes.values()) {
            if (n.dynamic()) {
                var island = n.find();
                if (!island.keepAwake && !n.body.trigger) {
                    n.body.sleeping = true;
                    n.body.velocity.zero();
                    n.body.angularVelocity.zero();
                }
                if (n == island && diagnostics != null) diagnostics.island(n.band, n.passes);
            }
            n.remember();
        }
        if (diagnostics != null) diagnostics.wakes(wakes);
    }

    void write(DataOutput out, PhysicsWorld world) throws IOException {
        out.writeBoolean(initialized);
        WorldState.writeVector(out, gravity);
        for (var b : world.bodies) {
            var n = nodes.get(b);
            out.writeBoolean(n != null);
            if (n == null) continue;
            WorldState.writePose(out, n.pose);
            out.writeInt(n.mask);
            out.writeInt(n.layer);
            out.writeBoolean(n.trigger);
            out.writeBoolean(n.sleeping);
            out.writeInt(n.previousLinks);
            out.writeInt(n.band == null ? -1 : n.band.ordinal());
        }
        for (var joint : world.joints) {
            Float strength = strengths.get(joint);
            out.writeBoolean(strength != null);
            if (strength != null) out.writeFloat(strength);
        }
    }

    void read(DataInput in, PhysicsWorld world) throws IOException {
        initialized = in.readBoolean();
        gravity.set(WorldState.readVector(in));
        for (var b : world.bodies) if (in.readBoolean()) {
            var n = new Node(b);
            n.pose = WorldState.readPose(in);
            n.mask = in.readInt();
            n.layer = in.readInt();
            n.trigger = in.readBoolean();
            n.sleeping = in.readBoolean();
            n.previousLinks = in.readInt();
            int band = in.readInt();
            if (band >= 0) n.band = Band.values()[band];
            nodes.put(b, n);
        }
        for (var joint : world.joints) if (in.readBoolean()) strengths.put(joint, in.readFloat());
    }
}
