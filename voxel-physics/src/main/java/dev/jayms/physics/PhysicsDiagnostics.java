package dev.jayms.physics;

import java.util.*;
import org.joml.Vector3f;

/** Single-owner, optional observations. Never serialized or fed back into a solve. */
public final class PhysicsDiagnostics {
    public static final int MAX_SAMPLES = 32;
    public enum Phase { INTEGRATION, CCD, BROADPHASE, CONTACTS, JOINTS, TRIGGERS, SLEEP }
    public record Contact(int a, int b, int childA, int childB, float x, float y, float z,
                          float nx, float ny, float nz) {}
    /** Island counts and summed island iterations across all substeps. */
    public record Work(int near, int middle, int far, int skipped, int passes, int wakes) {}
    public record Tick(long index, long totalNanos, Map<Phase, Long> nanos, List<Integer> bodyIds,
                       int sleeping, int joints, int overlaps, int contactVisits, int ccdImpacts,
                       float ccdUnservedSeconds, List<Contact> samples, boolean truncated, Work work) {
        public Tick {
            nanos = Collections.unmodifiableMap(new EnumMap<>(nanos));
            bodyIds = List.copyOf(bodyIds);
            samples = List.copyOf(samples);
        }

        public Phase slowest() {
            return Collections.max(nanos.keySet(), Comparator.comparingLong(nanos::get));
        }
    }

    private static final Phase[] PHASES = Phase.values();
    private final long[] durations = new long[PHASES.length];
    private final Map<RigidBody, Integer> ids = new IdentityHashMap<>();
    private final Set<RigidBody> live = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<ContactCache.Pair> seen = new HashSet<>();
    private final List<Contact> samples = new ArrayList<>();
    private PhysicsWorld owner;
    private int near, middle, far, skipped, passes, wakes;
    private int nextId, visits, impacts;
    private long started, previous;
    private Phase phase;
    private boolean truncated;
    private float unserved;
    private Tick latest, worst;

    public Tick latest() { return latest; }
    public Tick worst() { return worst; }

    void begin(PhysicsWorld world) {
        if (world != owner) {
            ids.clear();
            nextId = 0;
            owner = world;
        }
        live.clear();
        live.addAll(world.bodies);
        ids.keySet().retainAll(live);
        for (var body : world.bodies) if (!ids.containsKey(body)) ids.put(body, nextId++);
        Arrays.fill(durations, 0);
        visits = impacts = 0;
        near = middle = far = skipped = passes = wakes = 0;
        truncated = false;
        unserved = 0;
        seen.clear();
        samples.clear();
        phase = Phase.INTEGRATION;
        started = previous = System.nanoTime();
    }

    void phase(Phase next) {
        long now = System.nanoTime();
        durations[phase.ordinal()] += now - previous;
        previous = now;
        phase = next;
    }

    void contact(ContactCache.Pair pair, Vector3f normal, boolean swept) {
        visits++;
        if (swept) impacts++;
        if (seen.contains(pair)) return;
        if (samples.size() == MAX_SAMPLES) {
            truncated = true;
            return;
        }
        seen.add(pair);
        // Capture the patch centre before correction, including sleeping supports.
        var p = ContactPatch.points(pair.first(), pair.second(), normal).get(0);
        samples.add(new Contact(ids.get(pair.a()), ids.get(pair.b()), pair.i(), pair.j(),
                p.x, p.y, p.z, normal.x, normal.y, normal.z));
    }

    void island(IslandSchedule.Band band, int iterations) {
        switch (band) {
            case NEAR -> near++;
            case MIDDLE -> middle++;
            case FAR -> far++;
        }
        if (iterations == 0) skipped++;
        passes += iterations;
    }

    void wakes(int count) { wakes += count; }

    void exhausted(float remaining) { unserved += remaining; }

    void finish(long index) {
        phase(Phase.SLEEP);
        var times = new EnumMap<Phase, Long>(Phase.class);
        for (var p : PHASES) times.put(p, durations[p.ordinal()]);
        int asleep = 0;
        var order = new ArrayList<Integer>(owner.bodies.size());
        for (var body : owner.bodies) {
            if (body.sleeping) asleep++;
            order.add(ids.get(body));
        }
        latest = new Tick(index, previous - started, times, order, asleep, owner.joints.size(),
                owner.overlaps().size(), visits, impacts, unserved, samples, truncated,
                new Work(near, middle, far, skipped, passes, wakes));
        if (worst == null || latest.totalNanos > worst.totalNanos) worst = latest;
    }
}
