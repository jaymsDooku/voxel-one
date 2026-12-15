package dev.jayms.physics;

import java.io.PrintStream;
import java.util.Locale;
import org.joml.Vector3f;

/** Headless scene 1. One row per tick or one budget-only row for an idle frame. */
public final class PhysicsTrace {
    private PhysicsTrace() {}

    public static void run(String[] args, PrintStream output) throws Exception {
        int frames = args.length > 0 ? Integer.parseInt(args[0]) : 60;
        long nanos = args.length > 1 ? Long.parseLong(args[1]) : 16_666_667L;
        if (args.length > 2 || frames < 1 || frames > 10_000 || nanos < 0 || nanos > 60_000_000_000L)
            throw new IllegalArgumentException("--physics-diagnostics [frames 1..10000] [elapsedNanos 0..60000000000]");
        var diagnostics = new PhysicsDiagnostics();
        var clock = new PhysicsClock();
        var idle = new Vector3f();
        try (var scene = new PhysicsScene()) {
            for (int i = 0; i < frames; i++) {
                int frame = i;
                clock.advance(nanos, false, tick -> {
                    scene.step(PhysicsClock.DT, 0, idle, false, diagnostics, tick);
                    output.println(json(frame, clock, diagnostics));
                });
                if (clock.executed() == 0) output.println(json(frame, clock, null));
            }
        }
    }

    static String json(int frame, PhysicsClock clock, PhysicsDiagnostics diagnostics) {
        var s = new StringBuilder(512);
        s.append("{\"frame\":").append(frame)
                .append(",\"executed\":").append(clock.executed())
                .append(",\"limit\":").append(PhysicsClock.LIMIT)
                .append(",\"deferredTicks\":").append(clock.deferredTicks())
                .append(",\"remainderUnits\":").append(clock.remainderUnits());
        if (diagnostics == null) return s.append(",\"tick\":null}").toString();
        var t = diagnostics.latest();
        var worst = diagnostics.worst();
        s.append(",\"tick\":").append(t.index())
                .append(",\"totalNanos\":").append(t.totalNanos())
                .append(",\"worstTick\":").append(worst.index())
                .append(",\"worstNanos\":").append(worst.totalNanos())
                .append(",\"worstPhase\":\"").append(worst.slowest()).append('"')
                .append(",\"phaseNanos\":{");
        boolean first = true;
        for (var e : t.nanos().entrySet()) {
            if (!first) s.append(',');
            first = false;
            s.append('"').append(e.getKey().name().toLowerCase(Locale.ROOT)).append("\":").append(e.getValue());
        }
        s.append("},\"bodyIds\":").append(t.bodyIds())
                .append(",\"sleeping\":").append(t.sleeping())
                .append(",\"islandNear\":").append(t.work().near())
                .append(",\"islandMiddle\":").append(t.work().middle())
                .append(",\"islandFar\":").append(t.work().far())
                .append(",\"islandSkipped\":").append(t.work().skipped())
                .append(",\"islandPasses\":").append(t.work().passes())
                .append(",\"islandWakes\":").append(t.work().wakes())
                .append(",\"joints\":").append(t.joints())
                .append(",\"overlaps\":").append(t.overlaps())
                .append(",\"contactVisits\":").append(t.contactVisits())
                .append(",\"ccdLimit\":").append(PhysicsWorld.CCD_LIMIT)
                .append(",\"ccdImpacts\":").append(t.ccdImpacts())
                .append(",\"ccdUnservedSeconds\":").append(t.ccdUnservedSeconds())
                .append(",\"truncated\":").append(t.truncated())
                .append(",\"samples\":[");
        first = true;
        for (var c : t.samples()) {
            if (!first) s.append(',');
            first = false;
            s.append("{\"a\":").append(c.a()).append(",\"b\":").append(c.b())
                    .append(",\"childA\":").append(c.childA()).append(",\"childB\":").append(c.childB())
                    .append(",\"point\":[").append(c.x()).append(',').append(c.y()).append(',').append(c.z())
                    .append("],\"normal\":[").append(c.nx()).append(',').append(c.ny()).append(',').append(c.nz())
                    .append("]}");
        }
        return s.append("]}").toString();
    }
}
