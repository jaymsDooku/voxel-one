package dev.jayms.physics;

import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.function.IntConsumer;

/** Shared by the two opt-in benchmarks. A sample includes the barrier but excludes metering. */
final class ScalingReport {
    static final int SEED = 208, WARMUP = 120, SAMPLES = 120;
    private final List<String> rows = new ArrayList<>();
    private final ThreadMXBean memory = PhysicsBenchmark.allocationCounter();
    private final Runtime runtime = Runtime.getRuntime();

    @SuppressWarnings("deprecation") // Thread.threadId() requires Java 19. Production targets 17.
    private long allocated(List<Thread> workers) {
        if (memory == null) return -1;
        long bytes = memory.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < workers.size(); i++) {
            long extra = memory.getThreadAllocatedBytes(workers.get(i).getId());
            if (extra < 0) return -1;
            bytes += extra;
        }
        return bytes;
    }

    private static long collections() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(b -> Math.max(0, b.getCollectionCount())).sum();
    }

    private long heap() { return runtime.totalMemory() - runtime.freeMemory(); }

    private static long percentile(long[] sorted, int p) {
        return sorted[(sorted.length * p - 1) / 100];
    }

    void measure(String task, int size, IntConsumer tick) {
        measure(task, size, List.of(), tick);
    }

    void measure(String task, int size, List<Thread> workers, IntConsumer tick) {
        for (int i = 0; i < WARMUP; i++) tick.accept(i);
        var ns = new long[SAMPLES];
        var bytes = new long[SAMPLES];
        long gc = collections(), startHeap = heap(), peak = startHeap;
        boolean tracked = memory != null;
        for (int i = 0; i < SAMPLES; i++) {
            long before = allocated(workers);
            long start = System.nanoTime();
            tick.accept(i + WARMUP);
            ns[i] = System.nanoTime() - start;
            long after = allocated(workers);
            bytes[i] = after - before;
            tracked &= before >= 0 && after >= before;
            peak = Math.max(peak, heap());
        }
        Arrays.sort(ns);
        Arrays.sort(bytes);
        String row = """
                {"task":"%s","size":%d,"p50Ns":%d,"p95Ns":%d,"p99Ns":%d,"p50Bytes":%s,"p95Bytes":%s,
                "heapStart":%d,"heapPeak":%d,"gcCount":%d}""".formatted(task, size,
                percentile(ns, 50), percentile(ns, 95), percentile(ns, 99),
                tracked ? percentile(bytes, 50) : null,
                tracked ? percentile(bytes, 95) : null,
                startHeap, peak, collections() - gc);
        rows.add(row);

    }

    void write(String name, String renderer, List<String> checks) throws Exception {
        var git = new ProcessBuilder("git", "rev-parse", "HEAD").start();
        var revision = new String(git.getInputStream().readAllBytes()).strip();
        if (git.waitFor() != 0 || !revision.matches("[0-9a-f]{40,64}")) throw new IOException("Git revision");
        var diff = new ProcessBuilder("git", "diff", "--quiet", "HEAD", "--", "voxel-physics").start();
        boolean modified = diff.waitFor() != 0;
        var vm = ManagementFactory.getRuntimeMXBean();
        var os = ManagementFactory.getOperatingSystemMXBean();
        String report = """
                {
                "revision":"%s","modifiedTrackedSources":%b,"primingRuns":1,"seed":%d,"tickHz":120,"warmup":%d,"samples":%d,
                "jvm":%s,"os":%s,"cpu":%s,"processors":%d,"maxHeapBytes":%d,"renderer":%s,
                "measurements":[%s],
                "checks":[%s]
                }
                """.formatted(revision, modified, SEED, WARMUP, SAMPLES, PhysicsBenchmark.quote(vm.getVmName()+" "+vm.getVmVersion()),
                PhysicsBenchmark.quote(os.getName()+" "+os.getVersion()+" "+os.getArch()),
                PhysicsBenchmark.quote(PhysicsBenchmark.cpuModel()), os.getAvailableProcessors(), runtime.maxMemory(),
                PhysicsBenchmark.quote(renderer), String.join(",\n", rows), String.join(",\n", checks));
        Files.writeString(Path.of("voxel-physics/target/" + name + ".json"), report);
        System.out.println(report);
    }
}
