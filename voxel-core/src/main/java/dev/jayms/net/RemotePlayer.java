package dev.jayms.net;

import java.util.ArrayDeque;

/** Render behind received state, interpolating positions, yaw and walk cycle. */
public final class RemotePlayer {
    private record Sample(Protocol.Pose pose, long time) {}

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    public final String name;

    private final boolean adaptive;
    private long lastTarget = Long.MIN_VALUE;
    private int cadence;
    private boolean distant;

    public RemotePlayer(String name) { this(name, false); }

    public RemotePlayer(String name, boolean adaptive) {
        this.adaptive = adaptive;
        this.name = name;
    }

    public void accept(Protocol.Pose pose, long received) {
        // Require repeated gaps before switching. An isolated ordered action or stall
        // should not change the playback delay.
        if (adaptive && !samples.isEmpty()) {
            long gap = received - samples.getLast().time;
            cadence = Math.max(-3, Math.min(3, cadence + (gap >= 125_000_000L ? 1 : -1)));
            if (cadence >= 2) distant = true;
            if (cadence <= -2) distant = false;
        }
        samples.addLast(new Sample(pose, received));
        while (samples.size() > 32) samples.removeFirst();
    }

    public Protocol.Pose sample(long now) {
        long target = now - (distant ? 240_000_000L : adaptive ? 85_000_000L : 100_000_000L);
        if (adaptive) target = lastTarget = Math.max(lastTarget, target);
        while (samples.size() > 2
                && samples.stream().skip(1).findFirst().orElseThrow().time <= target)
            samples.removeFirst();
        Sample first = samples.peekFirst();
        if (first == null) return null;
        Sample second = samples.stream().skip(1).findFirst().orElse(first);
        if (first == second || second.time <= first.time) return first.pose;
        float t =
                Math.max(
                        0, Math.min(1, (float) (target - first.time) / (second.time - first.time)));
        var a = first.pose;
        var b = second.pose;
        return new Protocol.Pose(
                b.id(),
                lerp(a.x(), b.x(), t),
                lerp(a.y(), b.y(), t),
                lerp(a.z(), b.z(), t),
                a.yaw() + shortestAngle(a.yaw(), b.yaw()) * t,
                lerp(a.pitch(), b.pitch(), t),
                lerp(a.walkPhase(), b.walkPhase(), t),
                lerp(a.walkAmount(), b.walkAmount(), t),
                b.flying(),
                b.swingProgress() < a.swingProgress() || b.placingSwing() != a.placingSwing()
                        ? (t < 1 ? a.swingProgress() : b.swingProgress())
                        : lerp(a.swingProgress(), b.swingProgress(), t),
                t < 1 ? a.heldItem() : b.heldItem(),
                t < 1 ? a.placingSwing() : b.placingSwing(),
                t < 1 ? a.heldColor() : b.heldColor());
    }

    public static float shortestAngle(float a, float b) {
        return ((b - a) % 360 + 540) % 360 - 180;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
