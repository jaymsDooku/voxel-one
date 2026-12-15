package dev.jayms.physics;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Opt-in. Compare identical tick inputs, with instrumentation in a separate pass. */
class IslandBenchmark {
    private static final String[] MODES = {"full", "near", "middle", "far", "route", "active-full", "active-near"};
    private static final int TICKS = 481, ROUNDS = 5;

    private static void focus(PhysicsWorld w, int mode, int tick) {
        if (mode == 0 || mode == 5) return;
        float x = switch (mode) {
            case 1, 6 -> 0;
            case 2 -> 22;
            case 3 -> 48;
            default -> (240 - Math.abs(tick - 240)) * .2f;
        };
        w.focus(new Vector3f(x, 4, 0));
    }

    @Test void compare() {
        assumeTrue(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean);
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        assumeTrue(bean.isThreadAllocatedMemorySupported());
        bean.setThreadAllocatedMemoryEnabled(true);
        var scene = IslandSchedulingTest.route();
        var initial = WorldState.encode(scene, WorldState.ids(scene));
        // Remove the two settled stacks for a control with no sleep savings.
        scene.bodies.subList(0, 10).clear();
        scene.contacts.begin(scene.bodies);
        var active = WorldState.encode(scene, WorldState.ids(scene));
        int count = MODES.length;
        long[][] times = new long[count][TICKS * ROUNDS];
        long[] bytes = new long[count];
        for (int round = -3; round < ROUNDS; round++) for (int j = 0; j < count; j++) {
            int mode = Math.floorMod(round + j, count);
            var w = WorldState.decode(mode < 5 ? initial : active);
            long before = bean.getCurrentThreadAllocatedBytes();
            for (int tick = 0; tick < TICKS; tick++) {
                long start = System.nanoTime();
                focus(w, mode, tick);
                w.step(DT);
                long elapsed = System.nanoTime() - start;
                if (round >= 0) times[mode][round * TICKS + tick] = elapsed;
            }
            if (round >= 0) bytes[mode] += bean.getCurrentThreadAllocatedBytes() - before;
        }
        for (int mode = 0; mode < count; mode++) {
            var w = WorldState.decode(mode < 5 ? initial : active);
            var diagnostics = new PhysicsDiagnostics();
            int passes = 0, contacts = 0;
            for (int tick = 0; tick < TICKS; tick++) {
                focus(w, mode, tick);
                w.step(DT, diagnostics, tick);
                passes += diagnostics.latest().work().passes();
                contacts += diagnostics.latest().contactVisits();
            }
            long[] sample = times[mode];
            Arrays.sort(sample);
            System.out.printf(Locale.ROOT, "islands %s n=%d p50_ns=%d p95_ns=%d p99_ns=%d B_per_tick=%d "
                    + "island_passes=%d contact_visits=%d%n", MODES[mode], sample.length,
                    sample[sample.length/2], sample[sample.length*95/100], sample[sample.length*99/100],
                    bytes[mode]/sample.length,
                    passes, contacts);
        }
    }
}
