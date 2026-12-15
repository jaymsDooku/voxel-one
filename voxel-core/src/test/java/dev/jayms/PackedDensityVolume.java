package dev.jayms;

import java.lang.ref.Reference;
import java.util.Arrays;

/** Independent raw storage experiment. Two fixed dictionary codes per byte, low nibble first. */
final class PackedDensityVolume {
    static final int SEED = 748291;
    static final int BRICKS = 32 * 32 * 32;
    static final int BYTES_PER_BRICK = 8 * 8 * 8 / 2;

    record Size(long bricks, long bytes, long slots, long occupied) {}
    record Verified(Size size, long[] histogram) {}

    static Size size(int slabs, int bricksPerSlab) {
        long bricks = (long) slabs * bricksPerSlab;
        long bytes = bricks * BYTES_PER_BRICK;
        return new Size(bricks, bytes, bytes * 2, bytes / 8 * 15);
    }

    // Overflow is intentional only in the generator.
    private static int mix(int x) {
        x ^= x >>> 16;
        x *= 0x7feb352d;
        x ^= x >>> 15;
        x *= 0x846ca68b;
        return x ^ (x >>> 16);
    }

    private static int code(int index, int seed) {
        int key = mix(seed ^ (index >>> 4));
        if ((index & 15) == (key & 15)) return 0;
        return 1 + (mix(index + seed) & 0x7fffffff) % 15;
    }

    static byte[][] fill(int count, int bricksPerSlab) {
        byte[][] slabs = new byte[count][];
        for (int page = 0; page < count; page++) {
            int seed = mix(page + SEED);
            byte[] a = slabs[page] = new byte[bricksPerSlab * BYTES_PER_BRICK];
            for (int k = 0; k < a.length; k++)
                a[k] = (byte) (code(k * 2, seed) | code(k * 2 + 1, seed) << 4);
        }
        return slabs;
    }

    static Verified verify(byte[][] slabs, Size expected) {
        long[] histogram = new long[16];
        long checked = 0, bytes = 0, occupied = 0;
        for (int page = slabs.length - 1; page >= 0; page--) {
            int seed = mix(page + SEED);
            byte[] a = slabs[page];
            bytes += a.length;
            for (int i = 0; i < a.length * 2; i++) {
                int actual = (a[i >>> 1] >>> ((i & 1) * 4)) & 15;
                if (actual != code(i, seed))
                    throw new AssertionError("Mismatch in slab " + page + " at " + i);
                histogram[actual]++;
                if (actual != 0) occupied++;
                checked++;
            }
        }
        Reference.reachabilityFence(slabs);
        Size measured = new Size(bytes / BYTES_PER_BRICK, bytes, checked, occupied);
        if (!measured.equals(expected) || histogram[0] != checked / 16)
            throw new AssertionError(measured);
        return new Verified(measured, histogram);
    }

    static String sample(int count) {
        Size expected = size(count, BRICKS);
        long start = System.nanoTime();
        byte[][] slabs = fill(count, BRICKS);
        long written = System.nanoTime();
        Verified result = verify(slabs, expected);
        long end = System.nanoTime();
        Size s = result.size();
        return SEED + "," + count + "," + s.bricks() + "," + s.bytes() + "," + s.slots()
                + "," + s.occupied() + "," + result.histogram()[0] + "," + (written - start)
                + "," + (end - written) + ",\"" + Arrays.toString(result.histogram()) + "\"\n";
    }
}
