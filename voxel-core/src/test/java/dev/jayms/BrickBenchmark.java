package dev.jayms;

import com.sun.management.ThreadMXBean;
import dev.jayms.net.Terrain;
import dev.jayms.net.model.BrickVolume;
import dev.jayms.net.model.SparseVoxelOctree;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Opt-in measurements for one edited 16³ block. Values and random locations are identical per layout. */
class BrickBenchmark {
    private static final int SEED = PackedDensityVolume.SEED;
    private static final java.lang.management.ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static final int[] READS = new Random(SEED).ints(65536, 0, 4096).toArray();
    private static final int EDITS = 128;
    private static final int RUNS = 5;

    @Test void layouts() throws Exception {
        StringBuilder csv = new StringBuilder("revision,jvm,max_heap_bytes,seed,case,layout,estimated_bytes,"
                + "read_ns,edit_ns,edit_alloc_bytes,read_hash,edited_hash\n");
        String metadata = DensityBenchmark.metadata() + SEED + ",";
        var terrain = new Terrain(SEED, 6);
        var surface = java.util.stream.IntStream.range(0, 1024)
                .mapToObj(x -> terrain.cell(x, terrain.surfaceHeight(x, 0), 0))
                .filter(c -> c.type() == dev.jayms.net.Blocks.PARTIAL).findFirst().orElseThrow();
        for (String name : new String[]{"uniform","sparse","checker","material","entropy","terrain"}) {
            var random = new Random(SEED);
            int[] raw = new int[4096];
            var tree = new SparseVoxelOctree(16);
            for (int i = 0; i < raw.length; i++) {
                int x = i & 15, y = i >> 4 & 15, z = i >> 8;
                int v = switch (name) {
                    case "uniform" -> 0xff000003;
                    case "sparse" -> random.nextInt(100) == 0 ? 0xff000003 : 0;
                    case "checker" -> (x+y+z)%2 == 0 ? 0xff000003 : 0;
                    case "material" -> 0xff000001 + random.nextInt(15);
                    case "entropy" -> 0xfe000000 | random.nextInt(1 << 24);
                    default -> dev.jayms.net.WorldVoxels.encode(surface.material(x,y,z));
                };
                raw[i] = v;
                tree.fill(x,y,z,x+1,y+1,z+1,v);
            }
            long nodes = tree.nodes();
            long svoBytes = 24 + nodes * 24 + (nodes - tree.leaves().size()) * 48;
            var reference = sample(csv, metadata + name + ",SVO,", tree, null, svoBytes);
            for (int edge : new int[]{8,16}) {
                var bricks = BrickVolume.build(16, edge, (x,y,z) -> raw[x + 16*y + 256*z]);
                var hashes = sample(csv, metadata + name + "," + edge + ",", null, bricks,
                        bricks.storage().totalBytes());
                if (!reference.equals(hashes)) throw new AssertionError(name);
            }
        }
        Files.writeString(Path.of("voxel-core/target/brick-layouts.csv"), csv);
    }

    private static long allocated() {
        if (THREADS instanceof ThreadMXBean bean
                && bean.isThreadAllocatedMemoryEnabled()) return bean.getCurrentThreadAllocatedBytes();
        return -1;
    }

    private static String sample(StringBuilder out, String prefix, SparseVoxelOctree tree,
                                 BrickVolume bricks, long size) {
        long[] reads = new long[RUNS], edits = new long[RUNS], allocations = new long[RUNS];
        String hashes = null;
        for (int run = -3; run < RUNS; run++) {
            long hash = 1;
            long start = System.nanoTime();
            for (int i : READS) {
                int x = i & 15, y = i >> 4 & 15, z = i >> 8;
                hash = 31 * hash + (tree != null ? tree.get(x,y,z) : bricks.get(x,y,z));
            }
            long elapsed = System.nanoTime() - start;
            var t = tree;
            var b = bricks;
            long before = allocated();
            start = System.nanoTime();
            for (int k = 0; k < EDITS; k++) {
                int i = READS[k], x = i & 15, y = i >> 4 & 15, z = i >> 8, value = 0xfe010000 + k;
                if (t != null) {
                    t = t.copy();
                    t.fill(x,y,z,x+1,y+1,z+1,value);
                } else b = b.with(x,y,z,value);
            }
            long editNs = System.nanoTime() - start;
            long allocated = before < 0 ? -1 : allocated() - before;
            long edited = 1;
            for (int i = 0; i < 4096; i++) {
                int x = i & 15, y = i >> 4 & 15, z = i >> 8;
                edited = edited * 31 + (t != null ? t.get(x,y,z) : b.get(x,y,z));
            }
            String result = hash + "," + edited;
            if (hashes != null && !hashes.equals(result)) throw new AssertionError(prefix);
            hashes = result;
            if (run < 0) continue;
            reads[run] = elapsed;
            edits[run] = editNs;
            allocations[run] = allocated;
        }
        Arrays.sort(reads);
        Arrays.sort(edits);
        Arrays.sort(allocations);
        out.append(prefix).append(size).append(',').append(reads[RUNS/2]).append(',')
                .append(edits[RUNS/2]).append(',').append(allocations[RUNS/2]).append(',')
                .append(hashes).append('\n');
        return hashes;
    }

    @Test void full() throws Exception {
        int edge = Integer.getInteger("brick.edge", EditedBlocks.EDGE);
        String metadata = DensityBenchmark.metadata();
        var result = verify(128, edge);
        if (result.slots != 2147483648L || result.occupied != 2013265920L
                || result.payload != 1073741824L) throw new AssertionError(result);
        // Historical independent PackedVolume histogram in code order (air, then 1..15).
        long[] expected = {134217728, 134222155, 134207821, 134224554, 134225529, 134208449,
                134206344, 134216395, 134227877, 134211150, 134203477, 134232229,
                134210458, 134212814, 134230010, 134226658};
        if (!Arrays.equals(result.histogram, expected)) throw new AssertionError("Histogram mismatch");
        Files.writeString(Path.of("voxel-core/target/brick-full.csv"),
                "revision,jvm,max_heap_bytes,seed,edge,slabs,slots,occupied,payload_bytes,"
                + "estimated_metadata_bytes,fill_ns,verify_ns,histogram\n"
                + metadata + SEED + "," + edge + ",128," + result.slots + "," + result.occupied
                + "," + result.payload + "," + result.metadata + "," + result.fill + "," + result.verify
                + ",\"" + Arrays.toString(result.histogram) + "\"\n");
    }

    record Report(long slots, long occupied, long payload, long metadata, long fill, long verify,
                  long[] histogram) {}

    static Report verify(int count, int edge) {
        var volumes = new BrickVolume[count];
        long start = System.nanoTime();
        long payload = 0, metadata = 0;
        for (int page = 0; page < count; page++) {
            int seed = PackedDensityVolume.mix(page + SEED);
            volumes[page] = BrickVolume.build(256, edge, (x,y,z) ->
                    PackedDensityVolume.code(x + 256*y + 65536*z, seed));
            var size = volumes[page].storage();
            payload += size.payloadBytes();
            metadata += size.metadataBytes();
        }
        long filled = System.nanoTime();
        long[] histogram = new long[16];
        long occupied = 0, slots = 0;
        for (int page = count - 1; page >= 0; page--) {
            int seed = PackedDensityVolume.mix(page + SEED);
            BrickVolume volume = volumes[page];
            for (int i = 0; i < 1 << 24; i++) {
                int actual = volume.get(i & 255, i >>> 8 & 255, i >>> 16);
                if (actual != PackedDensityVolume.code(i, seed))
                    throw new AssertionError("Mismatch at slab " + page + ", index " + i);
                histogram[actual]++;
                slots++;
                if (actual != 0) occupied++;
            }
        }
        java.lang.ref.Reference.reachabilityFence(volumes);
        return new Report(slots, occupied, payload, metadata, filled-start,
                System.nanoTime()-filled, histogram);
    }
}
