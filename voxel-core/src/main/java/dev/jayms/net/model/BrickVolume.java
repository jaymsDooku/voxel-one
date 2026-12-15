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

    /** Scene-local, bounded interner. Volumes never retain the pool. Encodings
     * are deterministic, so exact comparison includes every stored colour bit. */
    public static final class Pool implements AutoCloseable {
        private static final int LIMIT=1024, PROBES=32;
        private static final long MAX_BYTES=4L<<20;
        private final Leaf[] canonical=new Leaf[LIMIT*2];
        private final int[] hashes=new int[canonical.length];
        private final byte[] edges=new byte[canonical.length];
        private final Leaf[][] groups;
        private boolean closed;
        private long hits,collisions,retained,bypasses;
        private int count,groupCount;

        public Pool() { this(false); }
        public Pool(boolean group) { groups=group ? new Leaf[LIMIT/4][] : null; }

        public record Stats(int unique,int groups,long hits,long collisions,long bypasses,
                            long retainedBytes,long indexBytes) {}
        public synchronized Stats stats() {
            long index=80+array(4L*canonical.length)+array(4L*hashes.length)+array(edges.length)
                    +(groups==null ? 0 : array(4L*groups.length));
            return new Stats(count,groupCount,hits,collisions,bypasses,retained,index);
        }

        private static boolean same(Leaf a,Leaf b) {
            if (a instanceof Uniform x && b instanceof Uniform y) return x.value==y.value;
            if (a instanceof Sparse x && b instanceof Sparse y)
                return Arrays.equals(x.positions,y.positions) && Arrays.equals(x.values,y.values);
            if (a instanceof Palette x && b instanceof Palette y)
                return x.bits==y.bits && Arrays.equals(x.codes,y.codes) && Arrays.equals(x.packed,y.packed);
            return a instanceof Direct x && b instanceof Direct y && Arrays.equals(x.values,y.values);
        }

        private synchronized Leaf intern(int edge,int hash,Leaf leaf) {
            if (closed) return leaf;
            int first=(hash^(hash>>>16))&(canonical.length-1);
            for (int probe=0;probe<PROBES;probe++) {
                int slot=(first+probe)&(canonical.length-1);
                var other=canonical[slot];
                if (other==null) {
                    long bytes=leaf.payload()+leaf.metadata();
                    if (count==LIMIT || retained+bytes>MAX_BYTES) break;
                    hashes[slot]=hash;
                    edges[slot]=(byte)edge;
                    canonical[slot]=leaf;
                    count++;
                    retained+=bytes;
                    return leaf;
                }
                if (hashes[slot]!=hash || edges[slot]!=edge) continue;
                if (same(other,leaf)) {
                    hits++;
                    return other;
                }
                collisions++;
            }
            bypasses++;
            return leaf;
        }

        // Only canonical children can establish equality by identity. A bypass
        // may miss an opportunity to share, never alias distinct contents.
        private synchronized Leaf[] group(Leaf[] children) {
            // After saturation a group could otherwise pin uncharged leaves.
            if (closed || bypasses!=0) return children;
            int hash=1;
            for (Leaf child:children) hash=31*hash+System.identityHashCode(child);
            next: for (int i=0;i<PROBES;i++) {
                int slot=(hash+i)&(groups.length-1);
                Leaf[] prior=groups[slot];
                if (prior==null) {
                    if (groupCount<groups.length/2) {
                        groups[slot]=children;
                        groupCount++;
                    }
                    return children;
                }
                for (int j=0;j<8;j++) if (prior[j]!=children[j]) continue next;
                return prior;
            }
            return children;
        }

        @Override public synchronized void close() {
            closed=true;
            Arrays.fill(canonical,null);
            if (groups!=null) Arrays.fill(groups,null);
            retained=count=groupCount=0;
        }
    }

    private final int size, edge, width;
    private final boolean grouped;
    private final Leaf[][] directory;

    private BrickVolume(int size, int edge, Leaf[][] directory,boolean grouped) {
        this.grouped=grouped;
        this.size = size;
        this.edge = edge;
        width = size / edge;
        this.directory = directory;
    }

    public static BrickVolume build(int size, int edge, Source source) {
        return build(size,edge,source,null);
    }

    public static BrickVolume build(int size,int edge,Source source,Pool pool) {
        if ((edge != 8 && edge != 16) || size < edge || size > 256 || size % edge != 0)
            throw new IllegalArgumentException("Expected an 8 or 16 cell edge dividing a volume up to 256");
        Objects.requireNonNull(source);
        int width = size / edge;
        // At most 32,768 leaves and 4,096 cells per leaf. No global cell offset is needed.
        int count = Math.toIntExact((long) width * width * width);
        boolean grouped=pool!=null && pool.groups!=null && (width&1)==0;
        Leaf[][] directory = new Leaf[grouped ? count/8 : (count + 63) / 64][];
        var encoder = new Encoder(edge);
        for (int i = 0; i < count; i++) {
            if (grouped) {
                if ((i&7)==0) directory[i>>>3]=new Leaf[8];
            } else if ((i & 63) == 0) directory[i >>> 6] = new Leaf[Math.min(64, count - i)];
            int x0 = i % width * edge, y0 = i / width % width * edge, z0 = i / (width * width) * edge;
            if (grouped) {
                int g=i>>>3, n=width/2;
                x0=(2*(g%n)+(i&1))*edge;
                y0=(2*(g/n%n)+(i>>1&1))*edge;
                z0=(2*(g/(n*n))+(i>>2&1))*edge;
            }
            int k = 0;
            for (int z = z0; z < z0 + edge; z++)
                for (int y = y0; y < y0 + edge; y++)
                    for (int x = x0; x < x0 + edge; x++) encoder.values[k++] = source.get(x, y, z);
            Leaf leaf=encoder.encode(edge,pool);
            if (grouped) {
                directory[i>>>3][i&7]=leaf;
                if ((i&7)==7) directory[i>>>3]=pool.group(directory[i>>>3]);
            } else directory[i >>> 6][i & 63] = leaf;
        }
        return new BrickVolume(size, edge, directory,grouped);
    }

    private int index(int x, int y, int z) {
        if ((x | y | z) < 0 || x >= size || y >= size || z >= size)
            throw new IndexOutOfBoundsException("Cell outside volume");
        if (grouped) {
            int a=x/edge,b=y/edge,c=z/edge,n=width/2;
            return 8*(a/2+n*(b/2+n*(c/2)))+(a&1)+2*(b&1)+4*(c&1);
        }
        return x / edge + width * (y / edge + width * (z / edge));
    }

    private int local(int x, int y, int z) {
        int mask = edge - 1;
        return (x & mask) + edge * ((y & mask) + edge * (z & mask));
    }

    private Leaf leaf(int index) { return grouped ? directory[index>>>3][index&7] : directory[index >>> 6][index & 63]; }
    public Encoding encoding(int x, int y, int z) { return leaf(index(x,y,z)).encoding(); }

    public int get(int x, int y, int z) {
        return leaf(index(x,y,z)).get(local(x,y,z));
    }

    public BrickVolume with(int x, int y, int z, int value) {
        return with(x,y,z,value,null);
    }

    public BrickVolume with(int x,int y,int z,int value,Pool pool) {
        int i = index(x,y,z), k = local(x,y,z);
        Leaf old = leaf(i);
        if (old.get(k) == value) return this;
        var encoder = new Encoder(edge);
        for (int j = 0; j < encoder.values.length; j++) encoder.values[j] = old.get(j);
        encoder.values[k] = value;
        Leaf[][] copy = directory.clone();
        int row=grouped ? i>>>3 : i>>>6;
        copy[row]=directory[row].clone();
        copy[row][i&(grouped ? 7 : 63)]=encoder.encode(edge,pool);
        return new BrickVolume(size, edge, copy,grouped);
    }

    /** Reachable directory and leaf objects, counting shared identities once. */
    public Storage retained() {
        var seen=new java.util.IdentityHashMap<Object,Boolean>();
        long leaves=0,payload=0,metadata=32+array(4L*directory.length);
        for (var row:directory) {
            if (seen.put(row,true)!=null) continue;
            metadata+=array(4L*row.length);
            for (var leaf:row) if (seen.put(leaf,true)==null) {
                leaves++;
                payload+=leaf.payload();
                metadata+=leaf.metadata();
            }
        }
        return new Storage(leaves,payload,metadata);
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

        Leaf encode(int edge,Pool pool) {
            Leaf leaf=encode();
            return pool==null ? leaf : pool.intern(edge,31*edge+Arrays.hashCode(values),leaf);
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
