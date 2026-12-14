import dev.jayms.*;
import dev.jayms.net.*;
import java.lang.management.ManagementFactory;
import java.util.*;

/** Compare the same isolated surface chunks without starting the OpenGL renderer. */
public class TerrainDetailBenchmark {
    private static final long SEED = 748291;
    private static final int RUNS = 3;
    private static final int[][] SITES = {
        {48, 208, -480}, {-80, 128, -592}, {-224, 128, -752},
        {64, 128, -752}, {80, 112, -752}, {144, 32, -160},
        {-144, 0, 192}, {0, 16, 16}
    };

    private record Sample(long cpu, long allocated, int quads, int meshBytes) {}

    private static Sample measure(Terrain terrain, int[] xyz, com.sun.management.ThreadMXBean clock)
            throws Exception {
        long id = Thread.currentThread().getId();
        long bytes = clock.getThreadAllocatedBytes(id);
        long start = clock.getCurrentThreadCpuTime();
        ChunkPos pos = new ChunkPos(xyz[0]/16, xyz[1]/16, xyz[2]/16);
        try (Chunk chunk = ChunkGenerator.generate(pos, terrain)) {
            if (xyz[2] == 16) {
                for (int x=4; x<12; x++) for (int z=4; z<12; z++)
                    chunk.setBlock(x,11,z, Blocks.PLANKS);
            }
            MeshData mesh = MeshDataGenerator.generate(chunk);
            int size = 4 * (mesh.vertices().length + mesh.indices().length
                    + (mesh.surface() == null ? 0 : mesh.surface().length));
            return new Sample(clock.getCurrentThreadCpuTime()-start,
                    clock.getThreadAllocatedBytes(id)-bytes, mesh.indices().length/6, size);
        }
    }

    private static void report(int version, String pass, List<Sample> samples) {
        long[] times = samples.stream().mapToLong(Sample::cpu).sorted().toArray();
        System.out.printf(Locale.ROOT,
            "V%d %s n=%d cpu_us p50=%d p95=%d mean_alloc_B=%.0f mean_quads=%.1f mean_mesh_B=%.0f%n",
            version,pass,times.length,times[(times.length-1)/2]/1000,
            times[(int)Math.ceil(times.length*.95)-1]/1000,
            samples.stream().mapToLong(Sample::allocated).average().orElseThrow(),
            samples.stream().mapToInt(Sample::quads).average().orElseThrow(),
            samples.stream().mapToInt(Sample::meshBytes).average().orElseThrow());
    }

    public static void main(String[] args) throws Exception {
        var clock = (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        if (!clock.isCurrentThreadCpuTimeSupported() || !clock.isThreadAllocatedMemorySupported())
            throw new UnsupportedOperationException("Run with a JDK supporting thread CPU and allocation metrics");
        clock.setThreadCpuTimeEnabled(true);
        clock.setThreadAllocatedMemoryEnabled(true);
        for (String arg : args) {
            int version = Integer.parseInt(arg);
            if (version != 5 && version != 6) throw new IllegalArgumentException("Expected 5 or 6");
            var cold = new ArrayList<Sample>();
            var warm = new ArrayList<Sample>();
            for (int run = -2; run < RUNS; run++) {
                for (var season : List.of(AlpineSettings.Season.WINTER, AlpineSettings.Season.SUMMER)) {
                    int key = version == 5 ? Terrain.snapshotVersion(8, season) :
                            Terrain.detailVersion(8, season);
                    var t = new Terrain(SEED,key);
                    for (int[] site : SITES) {
                        t.clearCaches();
                        Sample a = measure(t,site,clock), b = measure(t,site,clock);
                        if (a.quads != b.quads || a.meshBytes != b.meshBytes)
                            throw new AssertionError("Cache-dependent mesh at "+Arrays.toString(site));
                        if (run >= 0) { cold.add(a); warm.add(b); }
                    }
                }
            }
            report(version,"cleared",cold);
            report(version,"cached",warm);
        }
    }
}
