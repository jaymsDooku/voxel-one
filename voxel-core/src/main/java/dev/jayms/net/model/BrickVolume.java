package dev.jayms.net.model;

import java.util.Arrays;
import java.util.Objects;

/** Immutable raw 32-bit cells, X fastest, then Y, then Z. Zero is air. */
public final class BrickVolume {
    @FunctionalInterface public interface Source { int get(int x, int y, int z); }
    public enum Encoding { UNIFORM, SPARSE, PALETTE, DIRECT }
    public record Storage(long leaves, long payloadBytes, long metadataBytes) {
        public long totalBytes() { return Math.addExact(payloadBytes, metadataBytes); }
    }

    private interface Leaf {
        int get(int i);
        Encoding encoding();
        long payload();
        long metadata();
    }

    private record Uniform(int value) implements Leaf {
        public int get(int i) { return value; }
        public Encoding encoding() { return Encoding.UNIFORM; }
        public long payload() { return 4; }
        public long metadata() { return 12; }
    }

    private record Sparse(short[] positions, int[] values) implements Leaf {
        public int get(int i) {
            int at = Arrays.binarySearch(positions, (short) i);
            return at < 0 ? 0 : values[at];
        }
        public Encoding encoding() { return Encoding.SPARSE; }
        public long payload() { return 4L * values.length; }
        public long metadata() { return cost(values.length) - payload(); }
        static long cost(int n) { return 24 + array(2L * n) + array(4L * n); }
    }

    private record Palette(int bits, int[] codes, byte[] packed) implements Leaf {
        public int get(int i) {
            int offset = i * bits;
            return codes[(packed[offset >>> 3] >>> (offset & 7)) & ((1 << bits) - 1)];
        }
        public Encoding encoding() { return Encoding.PALETTE; }
        public long payload() { return packed.length; }
        public long metadata() { return cost(codes.length, packed.length) - payload(); }
        static long cost(int n, int bytes) { return 24 + array(4L * n) + array(bytes); }
    }

    private record Direct(int[] values) implements Leaf {
        public int get(int i) { return values[i]; }
        public Encoding encoding() { return Encoding.DIRECT; }
        public long payload() { return 4L * values.length; }
        public long metadata() { return cost(values.length) - payload(); }
        static long cost(int n) { return 16 + array(4L * n); }
    }

    // Explicit size model for 64-bit HotSpot with compressed oops and eight-byte alignment.
    private static long array(long bytes) { return (16 + bytes + 7) & ~7L; }

    private final int size, edge, width;
    private final Leaf[][] directory;

    private BrickVolume(int size, int edge, Leaf[][] directory) {
        this.size = size;
        this.edge = edge;
        width = size / edge;
        this.directory = directory;
    }

    public static BrickVolume build(int size, int edge, Source source) {
        if ((edge != 8 && edge != 16) || size < edge || size > 256 || size % edge != 0)
            throw new IllegalArgumentException("Expected an 8 or 16 cell edge dividing a volume up to 256");
        Objects.requireNonNull(source);
        int width = size / edge;
        // At most 32,768 leaves and 4,096 cells per leaf. No global cell offset is needed.
        int count = Math.toIntExact((long) width * width * width);
        Leaf[][] directory = new Leaf[(count + 63) / 64][];
        var encoder = new Encoder(edge);
        for (int i = 0; i < count; i++) {
            if ((i & 63) == 0) directory[i >>> 6] = new Leaf[Math.min(64, count - i)];
            int x0 = i % width * edge, y0 = i / width % width * edge, z0 = i / (width * width) * edge;
            int k = 0;
            for (int z = z0; z < z0 + edge; z++)
                for (int y = y0; y < y0 + edge; y++)
                    for (int x = x0; x < x0 + edge; x++) encoder.values[k++] = source.get(x, y, z);
            directory[i >>> 6][i & 63] = encoder.encode();
        }
        return new BrickVolume(size, edge, directory);
    }

    private int index(int x, int y, int z) {
        if ((x | y | z) < 0 || x >= size || y >= size || z >= size)
            throw new IndexOutOfBoundsException("Cell outside volume");
        return x / edge + width * (y / edge + width * (z / edge));
    }

    private int local(int x, int y, int z) {
        int mask = edge - 1;
        return (x & mask) + edge * ((y & mask) + edge * (z & mask));
    }

    private Leaf leaf(int index) { return directory[index >>> 6][index & 63]; }
    public Encoding encoding(int x, int y, int z) { return leaf(index(x,y,z)).encoding(); }

    public int get(int x, int y, int z) {
        return leaf(index(x,y,z)).get(local(x,y,z));
    }

    public BrickVolume with(int x, int y, int z, int value) {
        int i = index(x,y,z), k = local(x,y,z);
        Leaf old = leaf(i);
        if (old.get(k) == value) return this;
        var encoder = new Encoder(edge);
        for (int j = 0; j < encoder.values.length; j++) encoder.values[j] = old.get(j);
        encoder.values[k] = value;
        Leaf[][] copy = directory.clone();
        copy[i >>> 6] = directory[i >>> 6].clone();
        copy[i >>> 6][i & 63] = encoder.encode();
        return new BrickVolume(size, edge, copy);
    }

    public Storage storage() {
        long leaves = 0, payload = 0, metadata = 32 + array(4L * directory.length);
        for (Leaf[] group : directory) {
            metadata += array(4L * group.length);
            for (Leaf leaf : group) {
                leaves++;
                payload += leaf.payload();
                metadata += leaf.metadata();
            }
        }
        return new Storage(leaves, payload, metadata);
    }

    /** Scratch belongs to one bulk build or edit. No published leaf aliases it. */
    private static final class Encoder {
        final int[] values;
        final byte[] indices;
        final int[] codes = new int[256], table = new int[512];

        Encoder(int edge) {
            values = new int[edge * edge * edge];
            indices = new byte[values.length];
        }

        Leaf encode() {
            int used = 0, occupied = 0;
            Arrays.fill(table, 0);
            for (int i = 0; i < values.length; i++) {
                int value = values[i];
                if (value != 0) occupied++;
                if (used > 256) continue;
                int slot = (value * 0x9e3779b9) >>> 23;
                while (table[slot] != 0 && codes[table[slot] - 1] != value)
                    slot = (slot + 1) & 511;
                if (table[slot] == 0) {
                    if (used == 256) { used++; continue; }
                    codes[used] = value;
                    table[slot] = ++used;
                }
                indices[i] = (byte) (table[slot] - 1);
            }
            if (used == 1) return new Uniform(values[0]);
            int bits = used <= 2 ? 1 : used <= 4 ? 2 : used <= 16 ? 4 : 8;
            int bytes = values.length * bits / 8;
            long palette = used > 256 ? Long.MAX_VALUE : Palette.cost(used, bytes);
            long direct = Direct.cost(values.length);
            if (Sparse.cost(occupied) < Math.min(palette, direct)) {
                short[] positions = new short[occupied];
                int[] raw = new int[occupied];
                for (int i = 0, j = 0; i < values.length; i++) if (values[i] != 0) {
                    positions[j] = (short) i;
                    raw[j++] = values[i];
                }
                return new Sparse(positions, raw);
            }
            if (direct <= palette) return new Direct(values.clone());
            byte[] packed = new byte[bytes];
            for (int i = 0; i < values.length; i++) {
                int offset = i * bits;
                packed[offset >>> 3] |= (byte) (indices[i] << (offset & 7));
            }
            return new Palette(bits, Arrays.copyOf(codes, used), packed);
        }
    }
}
