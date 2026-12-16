package dev.jayms.net;

import java.lang.management.ManagementFactory;
import java.util.*;
import static dev.jayms.net.BaselineHost.OS;
import static java.lang.System.nanoTime;

final class TrialStats {
    // Upper edges in integer milliseconds. Never truncate overflows into a passing bucket.
    static final class Histogram {
        private final long[] bins;
        Histogram() { this(10_000); }
        Histogram(int maxMs) { bins = new long[maxMs + 1]; }
        long count, max, overflow;
        void add(long nanos) {
            if (nanos < 0) throw new IllegalArgumentException();
            long ms = (nanos + 999999) / 1000000;
            if (ms < bins.length) bins[(int)ms]++;
            else overflow++;
            max = Math.max(max, nanos);
            count++;
        }
        long percentile(int p) {
            if (count == 0) throw new IllegalStateException("missing samples");
            long rank = (count * p + 99) / 100;
            for (int i = 0; i < bins.length; i++) {
                rank -= bins[i];
                if (rank <= 0) return i;
            }
            return (max + 999999) / 1000000;
        }
        Map<String,Object> report() {
            if (count == 0) return Map.of("n",0);
            return Map.of("n",count,"p50",percentile(50),"p95",percentile(95),"p99",percentile(99),
                    "max",max/1e6,"overflow",overflow);
        }
    }

    private final long start = nanoTime(), cpu = OS.getProcessCpuTime();
    private final Map<Long,Long> times = new HashMap<>();
    private long last = start;
    private double peakThread;

    Map<String,Object> process() {
        long now = nanoTime();
        var threads = ManagementFactory.getThreadMXBean();
        if (threads.isThreadCpuTimeSupported()) for (long id : threads.getAllThreadIds()) {
            long value = threads.getThreadCpuTime(id);
            var previous = times.put(id, value);
            if (previous != null && value >= 0 && previous >= 0)
                peakThread = Math.max(peakThread, (value - previous) / (double)(now - last));
        }
        last = now;
        long retained = ManagementFactory.getMemoryPoolMXBeans().stream()
                .filter(p -> p.getType() == java.lang.management.MemoryType.HEAP)
                .map(p -> p.getCollectionUsage()).filter(Objects::nonNull)
                .mapToLong(u -> u.getUsed()).sum();
        return Map.of("seconds",(now-start)/1e9, "cores",(OS.getProcessCpuTime()-cpu)/(double)(now-start),
                "peakThreadCores",peakThread,"postGcBytes",retained,
                "heapBytes",ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
    }
}
