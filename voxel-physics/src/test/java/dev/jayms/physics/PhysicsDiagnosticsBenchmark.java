package dev.jayms.physics;

import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Explicit opt-in. Reports costs without a machine-dependent pass threshold. */
class PhysicsDiagnosticsBenchmark {
    private static final int BATCHES = 11;
    private static volatile float sink;

    @Test void compareStepCost() {
        var bean = ManagementFactory.getThreadMXBean();
        assumeTrue(bean instanceof com.sun.management.ThreadMXBean);
        var memory = (com.sun.management.ThreadMXBean) bean;
        assumeTrue(memory.isThreadAllocatedMemorySupported() && memory.isThreadAllocatedMemoryEnabled());
        compare("stack", PhysicsFixtures::stack, memory);
        compare("bridge", PhysicsFixtures::bridge, memory);
    }

    private static void compare(String name, Supplier<PhysicsWorld> make, com.sun.management.ThreadMXBean memory) {
        long[][] time = new long[2][BATCHES], bytes = new long[2][BATCHES];
        for (int round = -6; round < BATCHES; round++) {
            for (int run = 0; run < 2; run++) {
                int enabled = (round + run) & 1;
                var world = make.get();
                var d = enabled == 1 ? new PhysicsDiagnostics() : null;
                long before = memory.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                for (int i = 0; i < PhysicsFixtures.TICKS; i++) world.step(PhysicsFixtures.DT, d, i);
                long elapsed = System.nanoTime() - start;
                long allocated = memory.getCurrentThreadAllocatedBytes() - before;
                sink = world.bodies.get(1).position.y + (d == null ? 0 : d.latest().index());
                if (round >= 0) {
                    time[enabled][round] = elapsed;
                    bytes[enabled][round] = allocated;
                }
            }
        }
        for (int enabled = 0; enabled < 2; enabled++) {
            Arrays.sort(time[enabled]);
            Arrays.sort(bytes[enabled]);
            System.out.printf(Locale.ROOT, "fixture=%s diagnostics=%d median_ns_per_tick=%d median_bytes_per_tick=%d%n",
                    name, enabled, time[enabled][BATCHES / 2] / PhysicsFixtures.TICKS,
                    bytes[enabled][BATCHES / 2] / PhysicsFixtures.TICKS);
        }
    }
}
