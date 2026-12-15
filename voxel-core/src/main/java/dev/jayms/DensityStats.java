package dev.jayms;

import java.util.Arrays;

/** Render-thread diagnostics. Only an explicit refresh visits loaded chunks. */
public final class DensityStats {
    public record Loaded(long occupied, long nodes, long quads, long bytes, long retained, long absent, long coarse) {}

    public static Loaded loaded(World world, DetailedMeshScheduler scheduler) {
        long occupied = 0, nodes = 0, quads = 0, bytes = 0, retained = 0, absent = 0, coarse = 0;
        for (Chunk chunk : world.getLoadedChunks().values()) {
            occupied += chunk.occupiedCells();
            nodes += chunk.logicalNodes();
            quads += chunk.installedQuads();
            bytes += chunk.installedBytes();
            if (chunk.coarseMesh()) coarse++;
            if (scheduler.failed(world, chunk)) {
                if (chunk.getMesh() == null) absent++;
                else retained++;
            }
        }
        return new Loaded(occupied, nodes, quads, bytes, retained, absent, coarse);
    }

    public record Window(int samples, double p50, double p95, double p99, double uploadMiBps) {}

    private final double[] seconds = new double[120];
    private final long[] bytes = new long[seconds.length];
    private int count, index;

    public void reset() { count = index = 0; }

    public void record(double elapsed, long uploaded) {
        if (!Double.isFinite(elapsed) || elapsed <= 0) return;
        seconds[index] = elapsed;
        bytes[index] = uploaded;
        index = (index + 1) % seconds.length;
        count = Math.min(count + 1, seconds.length);
    }

    public Window window() {
        if (count == 0) return new Window(0, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
        double[] sorted = Arrays.copyOf(seconds, count);
        Arrays.sort(sorted);
        long uploaded = 0;
        double elapsed = 0;
        for (int i = 0; i < count; i++) {
            uploaded += bytes[i];
            elapsed += seconds[i];
        }
        return new Window(count, percentile(sorted, 50), percentile(sorted, 95),
                percentile(sorted, 99), uploaded / 1048576.0 / elapsed);
    }

    private static double percentile(double[] sorted, int p) {
        return sorted[(sorted.length * p - 1) / 100] * 1000;
    }
}
