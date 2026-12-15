package dev.jayms.physics;

import java.util.function.LongConsumer;

/** Shared lab and diagnostics driver. Retains every unserved 120 Hz tick. */
public final class PhysicsClock {
    public static final int LIMIT = 5;
    public static final float DT = 1f / PhysicsReplay.HZ;
    private static final long UNIT = 1_000_000_000L;
    private long units, next;
    private int executed;

    public long nextTick() { return next; }
    public int executed() { return executed; }
    public long deferredTicks() { return units / UNIT; }
    public long remainderUnits() { return units % UNIT; }

    /** The frame budget and remainder are available to each tick's observer. */
    public void advance(long elapsedNanos, boolean paused, LongConsumer step) {
        if (elapsedNanos < 0) throw new IllegalArgumentException("Negative elapsed time");
        executed = 0;
        if (paused) return;
        units = Math.addExact(units, Math.multiplyExact(elapsedNanos, PhysicsReplay.HZ));
        executed = (int) Math.min(LIMIT, deferredTicks());
        units -= executed * UNIT;
        for (int i = 0; i < executed; i++) step.accept(next++);
    }
}
