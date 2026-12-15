package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.net.model.SparseVoxelOctree;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.PhysicsBenchmark.quote;
import static dev.jayms.physics.PhysicsFixtures.DT;
import static dev.jayms.physics.ScalingReport.*;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in only. Repeat the short suite's moving window on fresh fixtures. */
class PhysicsSustainedBenchmark {
    private static final int MEASURED = 12;
    private final List<String> rows = new ArrayList<>();
    private final com.sun.management.ThreadMXBean memory = PhysicsBenchmark.allocationCounter();

    private interface Episode extends AutoCloseable {
        void step(int tick);
        default String check() { return "true"; }
        default void close() throws Exception {}
    }

    @FunctionalInterface
    private interface Factory { Episode create() throws Exception; }

    private static long rank(long[] sorted, int percent) {
        return sorted[(sorted.length * percent - 1) / 100];
    }

    private void measure(String name, int warm, Factory factory) throws Exception {
        String evidence = null;
        for (String phase : List.of("early", "warm")) {
            int discarded = phase.equals("early") ? 0 : warm;
            int episodes = phase.equals("early") ? 1 : MEASURED;
            long[] ns = new long[episodes * SAMPLES], bytes = new long[ns.length];
            for (int e = -discarded; e < episodes; e++) {
                try (var scene = factory.create()) {
                    for (int t = 0; t < WARMUP; t++) scene.step(t);
                    for (int i = 0; i < SAMPLES; i++) {
                        long before = memory.getCurrentThreadAllocatedBytes();
                        long start = System.nanoTime();
                        scene.step(WARMUP + i);
                        long elapsed = System.nanoTime() - start;
                        long after = memory.getCurrentThreadAllocatedBytes();
                        if (before < 0 || after < before) fail("Allocation counter unavailable");
                        if (e >= 0) {
                            ns[e * SAMPLES + i] = elapsed;
                            bytes[e * SAMPLES + i] = after - before;
                        }
                    }
                    String check = scene.check();
                    if (evidence == null) evidence = check;
                    assertEquals(evidence, check, name);
                }
            }
            Arrays.sort(ns);
            Arrays.sort(bytes);
            rows.add("""
                    {"task":"%s","phase":"%s","discarded":%d,"samples":%d,"check":%s,
                    "p50Ns":%d,"p95Ns":%d,"p99Ns":%d,"p50Bytes":%d}"""
                    .formatted(name, phase, discarded, ns.length, evidence,
                            rank(ns, 50), rank(ns, 95), rank(ns, 99), rank(bytes, 50)));
        }
    }

    private static Episode water(int n) {
        var flows = DistrictWorkload.channels(n);
        return new Episode() {
            public void step(int tick) {
                for (var flow : flows) flow.step(DT, null, 1000, 24);
            }
            public String check() {
                var totals = flows[0].totals();
                for (var flow : flows) {
                    assertEquals(totals, flow.totals());
                    assertTrue(flow.totals().basin() > 0 && Math.abs(flow.error()) <= flow.tolerance());
                }
                return quote(totals + " error=" + flows[0].error());
            }
        };
    }

    private static Episode sparse() {
        var tree = new SparseVoxelOctree(256);
        var cells = new ArrayList<VoxelStructures.Cell>();
        for (int i = 0; i < 1024; i++) {
            int coord = i * 0x5bd1e995 + SEED;
            cells.add(new VoxelStructures.Cell(coord & 255, coord >>> 8 & 255, coord >>> 16 & 255));
        }
        return tick -> {
            int color = 0xff123400 | (tick & 1);
            for (var c : cells) tree.set(c.x(), c.y(), c.z(), color);
            for (var c : cells) if (tree.get(c.x(), c.y(), c.z()) != color
                    || tree.get(c.x() ^ 1, c.y(), c.z()) != 0) throw new AssertionError("Sparse cell error");
        };
    }

    private static Episode retained() throws Exception {
        var world = new PhysicsWorld();
        try (var terrain = new World(SEED)) {
            var chunk = new Chunk();
            terrain.addChunk(new ChunkPos(0,0,0), chunk);
            var edits = new Destruction(terrain, world);
            for (int i = 0; i < 1024; i++) {
                int packed = (i * 4051 + SEED) & 4095;
                var c = new VoxelStructures.Cell(packed & 15, packed >>> 8, packed >>> 4 & 15);
                chunk.setBlock(c.x(), c.y(), c.z(), Blocks.STONE);
                edits.registerLoaded(c, true);
            }
        }
        assertEquals(1024, world.bodies.size());
        var grid = new SpatialGrid<RigidBody>(2);
        var scratch = new LinkedHashSet<RigidBody>();
        return new Episode() {
            int visits;
            public void step(int tick) {
                grid.rebuild(world.bodies, RigidBody::bounds);
                int count = 0;
                for (var b : world.bodies) {
                    var hits = grid.query(b.bounds(), scratch);
                    if (!hits.contains(b)) throw new AssertionError("Missing collider");
                    count += hits.size();
                }
                if (count != 15618) throw new AssertionError("Candidate count " + count);
                visits = count;
            }
            public String check() { return Integer.toString(visits); }
        };
    }

    private static Episode mixed(boolean scheduled) {
        var scene = new DistrictWorkload(4, scheduled);
        return new Episode() {
            public void step(int tick) { scene.step(tick, null); }
            public void close() throws Exception { scene.close(); }
        };
    }

    @Test void record() throws Exception {
        assertNotNull(memory);
        var status = new ProcessBuilder("git", "status", "--porcelain", "--", "voxel-core", "voxel-physics", "pom.xml").start();
        assertEquals("", new String(status.getInputStream().readAllBytes()), "Commit sources before capture");
        assertEquals(0, status.waitFor());
        for (int n : new int[]{1,2,4}) measure("water " + n, 192, () -> water(n));
        measure("sparse 1024", 12, PhysicsSustainedBenchmark::sparse);
        measure("grid-reused 1024", 12, PhysicsSustainedBenchmark::retained);
        measure("mixed-full 4", 48, () -> mixed(false));
        measure("mixed-bands 4", 48, () -> mixed(true));
        var vm = ManagementFactory.getRuntimeMXBean();
        var os = ManagementFactory.getOperatingSystemMXBean();
        var git = new ProcessBuilder("git", "rev-parse", "HEAD").start();
        String revision = new String(git.getInputStream().readAllBytes()).strip();
        assertEquals(0, git.waitFor());
        String report = """
                {
                "revision":"%s","run":"%s","seed":%d,"tickHz":120,"lead":%d,"window":%d,
                "jvm":%s,"os":%s,"cpu":%s,"processors":%d,"maxHeapBytes":%d,
                "measurements":[%s],
                "district":%s
                }
                """.formatted(revision, UUID.randomUUID(), SEED, WARMUP, SAMPLES,
                quote(vm.getVmName()+" "+vm.getVmVersion()), quote(os.getName()+" "+os.getVersion()+" "+os.getArch()),
                quote(PhysicsBenchmark.cpuModel()), os.getAvailableProcessors(), Runtime.getRuntime().maxMemory(),
                String.join(",\n", rows), DistrictWorkload.verify(4));
        Files.writeString(Path.of("voxel-physics/target/physics-sustained.json"), report);
    }
}
