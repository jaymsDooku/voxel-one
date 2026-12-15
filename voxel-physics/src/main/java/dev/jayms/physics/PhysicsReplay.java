package dev.jayms.physics;

import java.io.*;
import java.security.*;
import java.util.*;
import org.joml.Vector3f;

/**
 * Single-owner 120 Hz simulation. Initial list indices are permanent IDs in the
 * private, fixed-topology copy. Tick zero is the first step.
 */
public final class PhysicsReplay {
    public static final int HZ = 120;
    private static final long UNITS_PER_TICK = 1_000_000_000L;

    public sealed interface Event permits Impulse, Trigger, Break {}
    public record Impulse(long tick, int source, long sequence, int body,
                          float x, float y, float z) implements Event {
        public Impulse {
            if (tick < 0 || source < 0 || sequence < 0 || body < 0
                    || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z))
                throw new IllegalArgumentException("Invalid impulse");
        }
    }
    public record Trigger(int a, int b, boolean entered) implements Event {}
    public record Break(int joint) implements Event {}
    public record Tick(long index, List<Event> events, String hash) {
        public Tick { events = List.copyOf(events); }
    }
    public record Frame(List<Tick> ticks, long deferredTicks, long remainderUnits) {
        public Frame { ticks = List.copyOf(ticks); }
    }

    public static final class Snapshot {
        private final byte[] state;
        private final long tick, units;
        private final int limit;
        private final List<Impulse> pending;

        private Snapshot(PhysicsReplay replay) {
            state = WorldState.encode(replay.world, replay.ids);
            tick = replay.tick;
            units = replay.units;
            limit = replay.limit;
            pending = List.copyOf(replay.pending);
        }

        public PhysicsReplay restore() {
            var replay = new PhysicsReplay(state, limit);
            replay.tick = tick;
            replay.units = units;
            replay.pending.addAll(pending);
            return replay;
        }
    }

    private final PhysicsWorld world;
    private PhysicsDiagnostics diagnostics;

    /** Observers are intentionally detached by snapshot restoration. */
    public void diagnostics(PhysicsDiagnostics observer) { diagnostics = observer; }

    private final Map<RigidBody, Integer> ids;
    private final int limit;
    private long tick, units;
    private final NavigableSet<Impulse> pending = new TreeSet<>(Comparator.comparingLong(Impulse::tick)
            .thenComparingInt(Impulse::source).thenComparingLong(Impulse::sequence));

    public PhysicsReplay(PhysicsWorld initial, int maxTicksPerFrame) {
        this(WorldState.encode(initial, WorldState.ids(initial)), maxTicksPerFrame);
    }

    private PhysicsReplay(byte[] state, int limit) {
        if (limit < 1) throw new IllegalArgumentException("Positive catch-up limit required");
        this.limit = limit;
        world = WorldState.decode(state);
        ids = WorldState.ids(world);
    }

    public long nextTick() { return tick; }
    public Snapshot snapshot() { return new Snapshot(this); }

    /** Detached state for inspection or rendering. Transition events belong to Tick. */
    public PhysicsWorld copyWorld() {
        return WorldState.decode(WorldState.encode(world, ids));
    }

    public void submit(Impulse command) {
        if (command.tick < tick) throw new IllegalArgumentException("Past tick");
        if (command.body >= world.bodies.size()) throw new IllegalArgumentException("Unknown body");
        var target = world.bodies.get(command.body);
        if (target.kinematic || target.inverseMass == 0) throw new IllegalArgumentException("Immovable body");
        if (!pending.add(command)) throw new IllegalArgumentException("Duplicate command key");
    }

    /** Retain all unserved time. advance(0) drains up to one more frame's budget. */
    public Frame advance(long elapsedNanos) {
        if (elapsedNanos < 0) throw new IllegalArgumentException("Negative elapsed time");
        units = Math.addExact(units, Math.multiplyExact(elapsedNanos, HZ));
        var ticks = new ArrayList<Tick>();
        while (units >= UNITS_PER_TICK && ticks.size() < limit) {
            ticks.add(step());
            units -= UNITS_PER_TICK;
        }
        return new Frame(ticks, units / UNITS_PER_TICK, units % UNITS_PER_TICK);
    }

    /** One headless step, independent of the render clock. */
    public Tick step() {
        var events = new ArrayList<Event>();
        while (!pending.isEmpty() && pending.first().tick == tick) {
            var c = pending.pollFirst();
            world.bodies.get(c.body).impulse(new Vector3f(c.x, c.y, c.z));
            events.add(c);
        }
        var broken = new BitSet();
        for (int i = 0; i < world.joints.size(); i++)
            if (world.joints.get(i).broken()) broken.set(i);
        world.step(1f / HZ, diagnostics, tick);
        for (var pair : WorldState.sorted(world.entered(), ids))
            events.add(new Trigger(pair.a(), pair.b(), true));
        for (var pair : WorldState.sorted(world.exited(), ids))
            events.add(new Trigger(pair.a(), pair.b(), false));
        for (int i = 0; i < world.joints.size(); i++)
            if (!broken.get(i) && world.joints.get(i).broken()) events.add(new Break(i));
        String hash = digest(events);
        return new Tick(tick++, events, hash);
    }

    private String digest(List<Event> events) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), sha));
            out.writeLong(tick);
            out.write(WorldState.encode(world, ids));
            out.writeInt(events.size());
            for (var event : events) {
                if (event instanceof Impulse c) {
                    out.writeByte(1);
                    out.writeInt(c.source);
                    out.writeLong(c.sequence);
                    out.writeInt(c.body);
                    out.writeFloat(c.x);
                    out.writeFloat(c.y);
                    out.writeFloat(c.z);
                } else if (event instanceof Trigger t) {
                    out.writeByte(2);
                    out.writeInt(t.a);
                    out.writeInt(t.b);
                    out.writeBoolean(t.entered);
                } else if (event instanceof Break b) {
                    out.writeByte(3);
                    out.writeInt(b.joint);
                }
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
