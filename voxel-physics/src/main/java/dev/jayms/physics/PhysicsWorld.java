package dev.jayms.physics;

import static dev.jayms.physics.PhysicsDiagnostics.Phase.*;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.joml.Vector3f;

/** Fixed-step broadphase, swept box motion and sequential normal/friction impulses. */
public final class PhysicsWorld {
    public static final int CCD_LIMIT = 256;
    public final List<RigidBody> bodies=new ArrayList<>();
    public final List<Constraints.Joint> joints=new ArrayList<>();
    public final Vector3f gravity=new Vector3f(0,-24,0),wind=new Vector3f();
    public int iterations=10;
    Vector3f focus;
    IslandSchedule schedule;

    /** Opt in to distance-based iterative work. Pass null to restore full-rate solving. */
    public void focus(Vector3f point) {
        if (point == null) {
            if (schedule != null) schedule.disable(this);
            focus = null;
            schedule = null;
        } else {
            if (!point.isFinite()) throw new IllegalArgumentException("Invalid focus");
            if (schedule == null) schedule = new IslandSchedule();
            focus = new Vector3f(point);
        }
    }

    final ContactCache contacts = new ContactCache();
    private final SpatialGrid<RigidBody> grid=new SpatialGrid<>(2);
    private final ContactGrid contactGrid = new ContactGrid(grid);
    private final LinkedHashSet<RigidBody> candidates = new LinkedHashSet<>();
    public record Overlap(RigidBody a,RigidBody b) {}
    private Set<Overlap> overlaps=Set.of(),entered=Set.of(),exited=Set.of();
    public Set<Overlap> overlaps(){return overlaps;}public Set<Overlap> entered(){return entered;}public Set<Overlap> exited(){return exited;}
    void restoreOverlaps(Set<Overlap> pairs) {
        overlaps = Set.copyOf(pairs);
    }

    /** Destruction can be followed immediately by a tick-boundary snapshot. */
    void removeCollider(RigidBody body) {
        bodies.remove(body);
        contacts.remove(body);
        drift.remove(body);
        overlaps = without(overlaps, body);
        entered = without(entered, body);
        exited = without(exited, body);
    }

    private static Set<Overlap> without(Set<Overlap> pairs, RigidBody body) {
        if (pairs.isEmpty()) return pairs;
        var remaining = new HashSet<>(pairs);
        remaining.removeIf(pair -> pair.a == body || pair.b == body);
        return Set.copyOf(remaining);
    }

    public void step(float dt) { step(dt, null, 0); }

    /** The supplied index labels the entire call, including any internal substeps. */
    public void step(float dt, PhysicsDiagnostics diagnostics, long index) {
        if(!Float.isFinite(dt)||dt<0||dt>.25f)throw new IllegalArgumentException("Physics time must be 0..0.25 seconds");
        if(dt==0)return;int steps=Math.max(1,(int)Math.ceil(dt/(1f/120)));float h=dt/steps;
        if (diagnostics != null) diagnostics.begin(this);
        entered=new LinkedHashSet<>();exited=new LinkedHashSet<>();
        for (int s = 0; s < steps; s++) {
            try {
                substep(h, diagnostics);
            } finally {
                contactGrid.finish();
            }
        }
        entered=Set.copyOf(entered);exited=Set.copyOf(exited);
        for(RigidBody b:bodies){b.force.zero();b.torque.zero();}
        if (diagnostics != null) diagnostics.finish(index);
    }
    private float weight(RigidBody b){return b.kinematic?0:b.inverseMass;}
    private void substep(float h, PhysicsDiagnostics d) {
        if (d != null) d.phase(INTEGRATION);
        var ids = contacts.begin(bodies);
        drift.clear();
        if (schedule != null) schedule.begin(this, h, grid);
        for(RigidBody b:bodies) {
            b.previous.set(b.position);
            if(weight(b)>0&&(b.force.lengthSquared()>0||b.torque.lengthSquared()>0))b.wake();
            if(weight(b)>0&&!b.sleeping) {
                b.velocity.fma(h,gravity).fma(h*b.inverseMass,b.force);
                b.angularVelocity.add(b.inverseInertiaWorld(b.torque).mul(h));
            }
        }
        if (d != null) d.phase(JOINTS);
        // Only these final joint classes are known to leave body membership and order alone.
        boolean custom = false;
        for (var joint : joints) {
            custom |= !(joint instanceof Constraints.Distance || joint instanceof Constraints.Spring
                    || joint instanceof Constraints.Hinge || joint instanceof TravelJoint);
            joint.beginStep();
        }
        if (d != null) d.phase(CCD);
        if (custom) ids = refreshOrder(ids);
        sweepMotion(h, d, ids);
        for(int iteration=0;iteration<iterations;iteration++) {
            if (schedule != null && !schedule.pending(iteration)) break;
            if (d != null) d.phase(BROADPHASE);
            contactGrid.prepare(bodies, firstPositiveWeight());
            if (d != null) d.phase(CONTACTS);
            for (int index = 0; index < bodies.size(); index++) {
                var a = bodies.get(index);
                var bounds = a.bounds().expanded(.002f);
                if (d != null) d.phase(BROADPHASE);
                var hits = contactGrid.query(index, bounds);
                if (d != null) d.phase(CONTACTS);
                if (a.trigger) continue;
                int id = ids.get(a);
                for (var b : hits) {
                    if (b == a || b.trigger || ids.get(b) <= id || !a.interacts(b)) continue;
                    float sum = weight(a) + weight(b);
                    if (sum == 0) continue;
                    // Candidate order is fixed for this query, but earlier
                    // corrections can change which later pairs overlap.
                    if (bounds == null) bounds = a.bounds().expanded(.002f);
                    if (!bounds.overlaps(b.bounds()) || schedule != null && !schedule.solve(a, b, iteration)) continue;
                    for (int i = 0; i < a.boxCount(); i++) for (int j = 0; j < b.boxCount(); j++) {
                        var pair = new ContactCache.Pair(a, i, b, j);
                        var hit = contacts.contact(pair);
                        if (hit == null) continue;
                        if (schedule != null && !contacts.patches.containsKey(pair)) schedule.impact(a, b);
                        if (d != null) d.contact(pair, hit.normal(), false);
                        contacts.resolve(pair, hit.normal(), iteration == 0);
                        float correction = Math.max(0, hit.depth() - .0001f) / sum * .8f;
                        a.position.fma(correction * weight(a), hit.normal());
                        b.position.fma(-correction * weight(b), hit.normal());
                        bounds = null;
                    }
                }
            }
            if (d != null) d.phase(JOINTS);
            for (var joint : joints) if (!(joint instanceof Constraints.Spring)
                    && (schedule == null || schedule.solve(joint, iteration))) joint.solve(h);
            if (custom) ids = refreshOrder(ids);
        }
        if (d != null) d.phase(JOINTS);
        for(var joint:joints)if(joint instanceof Constraints.Spring)joint.solve(h);
        if (d != null) d.phase(TRIGGERS);
        if (collectTriggers()) {
            var current = new LinkedHashSet<Overlap>();
            triggerPairs((a, b) -> {
                if (overlapsAny(a, b)) current.add(new Overlap(a, b));
            });
            recordOverlaps(Set.copyOf(current));
        }
        if (d != null) d.phase(SLEEP);
        contacts.finish();
        for(RigidBody b:bodies)if(weight(b)>0&&!b.trigger) {
            if(b.velocity.lengthSquared()<.015f&&b.angularVelocity.lengthSquared()<.015f&&b.force.lengthSquared()==0&&b.torque.lengthSquared()==0) {
                b.quietTime += h;
            } else {b.quietTime=0;b.sleeping=false;}
        }
        if (schedule == null) contacts.sleep(bodies);
        else schedule.finish(d);
    }

    private boolean moving(RigidBody b) {
        return !b.sleeping && (weight(b)>0 || b.kinematic);
    }
    private final Map<RigidBody, Vector3f> drift = new IdentityHashMap<>();
    private Vector3f motionVelocity(RigidBody b) {
        var velocity = moving(b) ? new Vector3f(b.velocity) : new Vector3f();
        if (drift.containsKey(b)) velocity.add(drift.get(b));
        return velocity;
    }
    private Set<RigidBody> query(Aabb box, PhysicsDiagnostics d, PhysicsDiagnostics.Phase resume) {
        if (d == null) return grid.query(box, candidates);
        d.phase(BROADPHASE);
        var result = grid.query(box, candidates);
        d.phase(resume);
        return result;
    }

    private boolean spins(RigidBody body) {
        return moving(body) && body.angularVelocity.lengthSquared() > 0;
    }

    Aabb sweptBounds(RigidBody b, float duration) {
        var box = b.bounds().swept(motionVelocity(b).mul(duration));
        if (!spins(b)) return box;
        // Every child point stays within both its arc length and the diameter.
        return box.expanded(Math.min(2, duration * b.angularVelocity.length()) * ShapeSweep.radius(b));
    }

    private Vector3f spin(RigidBody body, float duration) {
        return spins(body) ? new Vector3f(body.angularVelocity).mul(duration) : new Vector3f();
    }

    private void advance(float elapsed) {
        for (var b : bodies) if (moving(b)) {
            b.position.fma(elapsed, motionVelocity(b));
            if (spins(b)) b.rotation.integrate(elapsed, b.angularVelocity.x, b.angularVelocity.y,
                    b.angularVelocity.z).normalize();
        }
    }

    // User joints may reorder or replace bodies in beginStep or solve.
    private IdentityHashMap<RigidBody, Integer> refreshOrder(IdentityHashMap<RigidBody, Integer> ids) {
        if (ids.size() != bodies.size()) return ContactCache.index(bodies);
        for (int i = 0; i < bodies.size(); i++) {
            Integer previous = ids.get(bodies.get(i));
            if (previous == null || previous != i) return ContactCache.index(bodies);
        }
        return ids;
    }

    // Only the later body in a pair needs to be in the grid. Nothing before the
    // first positive weight can be that body. Query every earlier body as usual.
    private int firstPositiveWeight() {
        int first = 0;
        while (first < bodies.size() && weight(bodies.get(first)) == 0) first++;
        return first;
    }

    private void rebuildPairs(Function<RigidBody, Aabb> bounds) {
        int first = firstPositiveWeight();
        for (int i = 0; i < first; i++) grid.validate(bounds.apply(bodies.get(i)));
        grid.rebuild(first == 0 ? bodies : bodies.subList(first, bodies.size()), bounds);
    }

    /** Advance every body on the same clock so impulses affect only time after contact. */
    private void sweepMotion(float h, PhysicsDiagnostics d, IdentityHashMap<RigidBody, Integer> ids) {
        float remaining=h;
        // A finite contact budget keeps pathological piles bounded. Unconsumed time is
        // held at the last safe pose rather than advanced through unchecked obstacles.
        for(int contact=0;contact<CCD_LIMIT && remaining>0;contact++) {
            final float duration=remaining;
            if (d != null) d.phase(BROADPHASE);
            rebuildPairs(b -> sweptBounds(b, duration));
            if (d != null) d.phase(CCD);
            float fraction = 1;
            ContactCache.Pair impact = null;
            Vector3f normal = null;
            boolean stalled = false;
            for(RigidBody a:bodies)for(RigidBody b:query(sweptBounds(a, duration), d, CCD)) {
                if(ids.get(b)<=ids.get(a)||a.trigger||b.trigger||!a.interacts(b)
                        ||weight(a)+weight(b)==0||!moving(a)&&!moving(b))continue;
                boolean rotating = spins(a) || spins(b);
                if (rotating && !sweptBounds(a, duration).expanded(.00001f).overlaps(sweptBounds(b, duration))) continue;
                Vector3f relative=motionVelocity(a).sub(motionVelocity(b)).mul(duration);
                for (int i = 0; i < a.boxCount(); i++) for (int j = 0; j < b.boxCount(); j++) {
                    var left = a.box(i);
                    var right = b.box(j);
                    if (rotating || !BoxContact.boxes(left, right)) {
                        var pair = new ContactCache.Pair(a, i, b, j);
                        var hit = ShapeSweep.cast(pair, relative, spin(a, duration), spin(b, duration));
                        if (hit == null || hit.time() > fraction) continue;
                        if (stalled && hit.time() == fraction) continue;
                        fraction = hit.time();
                        impact = pair;
                        normal = hit.normal();
                        stalled = normal == null;
                    } else {
                        if (!BoxContact.aligned(left, right)
                                && !left.bounds().swept(relative).expanded(.002f).overlaps(right.bounds())) continue;
                        var hit = BoxContact.sweep(left, right, relative);
                        if (hit == null || hit.time() > fraction || relative.dot(hit.normal()) >= -1e-8f) continue;
                        if (stalled && hit.time() == fraction) continue;
                        fraction = hit.time();
                        impact = new ContactCache.Pair(a, i, b, j);
                        normal = hit.normal();
                        stalled = false;
                    }
                }
            }
            candidates.clear();
            float elapsed=remaining*fraction;
            if (d != null) d.phase(TRIGGERS);
            recordSweptTriggers(elapsed);
            if (d != null) d.phase(CCD);
            advance(elapsed);
            remaining-=elapsed;
            if (impact == null || stalled) break;
            var first = impact.a();
            var second = impact.b();
            if (d != null) {
                d.phase(CONTACTS);
                d.contact(impact, normal, true);
            }
            if (schedule != null && !contacts.patches.containsKey(impact)) schedule.impact(first, second);
            contacts.resolve(impact, normal, false);
            // Balance a new multi-point support before it can translate under
            // static load. The warm start and restitution still happen once.
            if (!BoxContact.boxes(first, second) && contacts.patches.containsKey(impact))
                for (int pass = 1; pass < iterations; pass++) contacts.resolve(impact, normal, false);
            if (d != null) d.phase(CCD);
            // Normal-only clearance absorbs floating-point TOI roundoff without
            // shortening tangential travel or consuming rebound time.
            float sum=weight(first)+weight(second);
            float arc = spin(first, remaining).length() * ShapeSweep.radius(first)
                    + spin(second, remaining).length() * ShapeSweep.radius(second);
            float clearance = .000001f + Math.min(.00002f, arc * .0001f);
            first.position.fma(clearance*weight(first)/sum,normal);
            second.position.fma(-clearance*weight(second)/sum,normal);
            // Remove residual closing travel at the contact, without changing
            // momentum. Recompute the trajectory after every angular impulse.
            float closing = motionVelocity(first).sub(motionVelocity(second)).dot(normal);
            if (spins(first) || spins(second)) {
                float approach = Float.POSITIVE_INFINITY;
                var omegaA = spin(first, 1);
                var omegaB = spin(second, 1);
                for (var p : ContactPatch.points(impact.first(), impact.second(), normal)) {
                    var va = new Vector3f(omegaA).cross(new Vector3f(p).sub(first.position));
                    var vb = new Vector3f(omegaB).cross(new Vector3f(p).sub(second.position));
                    approach = Math.min(approach, va.sub(vb).dot(normal));
                }
                closing += approach;
            }
            if (closing < 0) {
                drift.computeIfAbsent(first, ignored -> new Vector3f()).fma(-closing * weight(first) / sum, normal);
                drift.computeIfAbsent(second, ignored -> new Vector3f()).fma(closing * weight(second) / sum, normal);
            }
        }
        if (d != null && remaining > 0) d.exhausted(remaining);
    }
    static boolean overlapsAny(RigidBody a, RigidBody b) {
        for (int i = 0; i < a.boxCount(); i++) for (int j = 0; j < b.boxCount(); j++)
            if (BoxContact.overlaps(a.box(i), b.box(j))) return true;
        return false;
    }

    private void recordOverlaps(Set<Overlap> current) {
        for(var pair:current)if(!overlaps.contains(pair))entered.add(pair);
        for(var pair:overlaps)if(!current.contains(pair))exited.add(pair);
        overlaps=current;
    }
    private int[] triggers = new int[4];
    private int triggerCount;

    private boolean collectTriggers() {
        triggerCount = 0;
        for (int i = 0; i < bodies.size(); i++) if (bodies.get(i).trigger) {
            if (triggerCount == triggers.length) triggers = Arrays.copyOf(triggers, triggers.length * 2);
            triggers[triggerCount++] = i;
        }
        if (triggerCount != 0) return true;
        if (!overlaps.isEmpty()) recordOverlaps(Set.of());
        return false;
    }

    // Same lexicographic order as i < j, including trigger-trigger pairs exactly once.
    private void triggerPairs(BiConsumer<RigidBody, RigidBody> visit) {
        int next = 0;
        for (int i = 0; i < bodies.size(); i++) {
            var a = bodies.get(i);
            if (a.trigger) {
                next++;
                for (int j = i + 1; j < bodies.size(); j++) {
                    var b = bodies.get(j);
                    if (a.interacts(b)) visit.accept(a, b);
                }
            } else {
                for (int k = next; k < triggerCount; k++) {
                    var b = bodies.get(triggers[k]);
                    if (a.interacts(b)) visit.accept(a, b);
                }
            }
        }
    }

    /** Follow actual CCD segments, so an obstacle cannot create a false trigger crossing. */
    private void recordSweptTriggers(float elapsed) {
        if (!collectTriggers()) return;
        Set<Overlap> start=new LinkedHashSet<>(),end=new LinkedHashSet<>();
        triggerPairs((a, b) -> {
            var motion = motionVelocity(a).sub(motionVelocity(b)).mul(elapsed);
            var intervals = new ArrayList<BoxContact.Passage>();
            for (int u = 0; u < a.boxCount(); u++) for (int v = 0; v < b.boxCount(); v++) {
                var passage = BoxContact.passage(a.box(u), b.box(v), motion);
                if (passage != null) intervals.add(passage);
            }
            if (intervals.isEmpty()) return;
            // Union the child intervals. A positive gap implies both an exit
            // and a new entry, even when both endpoints are inside the parent.
            intervals.sort(Comparator.comparingDouble(BoxContact.Passage::enter));
            var pair = new Overlap(a, b);
            double enter = intervals.get(0).enter();
            double exit = intervals.get(0).exit();
            boolean gap = false;
            for (int k = 1; k < intervals.size(); k++) {
                var next = intervals.get(k);
                if (next.enter() > exit) gap = true;
                exit = Math.max(exit, next.exit());
            }
            if (enter < 0) start.add(pair);
            if (exit > 1) end.add(pair);
            if (gap || (enter >= 0 && exit <= 1)) {
                entered.add(pair);
                exited.add(pair);
            }
        });
        recordOverlaps(start);
        recordOverlaps(end);
    }

    public record RayHit(RigidBody body,float distance,Vector3f normal) {}
    public RayHit raycast(Vector3f origin,Vector3f direction,float distance,int mask) {
        if(!origin.isFinite()||!direction.isFinite()||direction.lengthSquared()<1e-12f||!Float.isFinite(distance)||distance<0)throw new IllegalArgumentException("Invalid ray");
        Vector3f normalized=new Vector3f(direction).normalize();RayHit best=null;
        for (var b : bodies) if ((mask & b.layer) != 0) {
            for (int i = 0; i < b.boxCount(); i++) {
                var box = b.box(i);
                var hit = box.ray(origin, normalized, distance);
                if (hit != null && (best == null || hit.time() * distance < best.distance))
                    best = new RayHit(b, hit.time() * distance, hit.normal());
            }
        }
        return best;
    }
    public void explode(Vector3f origin, float radius, float impulse) {
        for (var b : bodies) {
            var force = VehicleForces.explosion(b.position, origin, radius, impulse);
            if (force.lengthSquared() > 0) b.impulse(force);
        }
    }
}
