package dev.jayms.physics;

import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import static dev.jayms.physics.PhysicsFixtures.*;

/** Explicitly selected with -Dtest=PhysicsBenchmark. No timing gates in the test suite. */
class PhysicsBenchmark {
    @Test void recordBaseline() throws Exception {
        var git = new ProcessBuilder("git", "rev-parse", "HEAD").start();
        String revision = new String(git.getInputStream().readAllBytes()).strip();
        if (git.waitFor() != 0 || !revision.matches("[0-9a-f]{40,64}"))
            throw new IOException("Cannot resolve benchmark Git revision");

        var os = ManagementFactory.getOperatingSystemMXBean();
        var vm = ManagementFactory.getRuntimeMXBean();
        var counter = allocationCounter();
        String report = """
                {
                  "revision": "%s",
                  "os": %s, "cpu": %s, "processors": %d, "memoryBytes": %s,
                  "jvm": %s, "maxHeapBytes": %d,
                  "seed": %d, "tickHz": %d, "warmupTicks": %d, "sampleTicks": %d,
                  "scenes": [
                    %s,
                    %s,
                    %s
                  ]
                }
                """.formatted(revision, quote(os.getName() + " " + os.getVersion() + " " + os.getArch()),
                quote(cpuModel()), os.getAvailableProcessors(),
                os instanceof com.sun.management.OperatingSystemMXBean bean ? bean.getTotalMemorySize() : null,
                quote(vm.getVmVendor() + " " + vm.getVmName() + " " + vm.getVmVersion()),
                Runtime.getRuntime().maxMemory(), SEED, Math.round(1 / DT), TICKS, TICKS,
                measure("stack", () -> stack()::step, counter),
                measure("bridge", () -> bridge()::step, counter),
                measure("basin", () -> basin()::step, counter));
        Files.writeString(Path.of("voxel-physics/target/physics-baseline.json"), report);
        System.out.print(report);
    }

    private interface Tick { void step(float dt); }

    private static String measure(String name, Supplier<Tick> build, ThreadMXBean counter) {
        Tick warmup = build.get();
        for (int i = 0; i < TICKS; i++) warmup.step(DT);
        Tick scene = build.get();
        long[] times = new long[TICKS];
        long[] bytes = new long[TICKS];
        boolean tracked = counter != null;
        for (int i = 0; i < TICKS; i++) {
            long before = tracked ? counter.getCurrentThreadAllocatedBytes() : -1;
            long start = System.nanoTime();
            scene.step(DT);
            times[i] = System.nanoTime() - start;
            if (tracked) {
                long after = counter.getCurrentThreadAllocatedBytes();
                tracked = before >= 0 && after >= before;
                bytes[i] = after - before;
            }
        }
        Arrays.sort(times);
        Arrays.sort(bytes);
        return """
                {"name":"%s", "p50Ns":%d, "p95Ns":%d, "allocationTracked":%b, "p50Bytes":%s, "p95Bytes":%s}"""
                .formatted(name, percentile(times, 50), percentile(times, 95), tracked,
                        tracked ? percentile(bytes, 50) : null, tracked ? percentile(bytes, 95) : null);
    }

    private static long percentile(long[] sorted, int percent) {
        return sorted[(sorted.length * percent - 1) / 100];
    }

    private static ThreadMXBean allocationCounter() {
        if (ManagementFactory.getThreadMXBean() instanceof ThreadMXBean counter
                && counter.isThreadAllocatedMemorySupported()) {
            try {
                if (!counter.isThreadAllocatedMemoryEnabled()) counter.setThreadAllocatedMemoryEnabled(true);
                if (counter.getCurrentThreadAllocatedBytes() >= 0) return counter;
            } catch (SecurityException | UnsupportedOperationException unavailable) {
                // Keep timings usable on restricted VMs.
            }
        }
        return null;
    }

    private static String cpuModel() {
        try (var lines = Files.lines(Path.of("/proc/cpuinfo"))) {
            return lines.filter(line -> line.startsWith("model name") && line.contains(":"))
                    .map(line -> line.substring(line.indexOf(':') + 1).strip())
                    .findFirst().orElse("unknown");
        } catch (IOException unavailable) {
            return System.getenv().getOrDefault("PROCESSOR_IDENTIFIER", "unknown");
        }
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("\\p{Cntrl}", " ") + "\"";
    }
}
