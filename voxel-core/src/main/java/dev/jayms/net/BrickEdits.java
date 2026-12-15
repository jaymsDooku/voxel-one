package dev.jayms.net;

import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.util.*;
import java.util.zip.CRC32;

/** Ordered overrides relative to a generator. One brick is a block of 16³ fine cells. */
public final class BrickEdits {
    public static final int BATCH = 8192, MAX_EDITS = 2_000_000;
    public static final long MAX_REVISION = Long.MAX_VALUE - MAX_EDITS;
    private static final int MAGIC = 0x42524b01; // BRK, version 1
    private static final int RAW = 0, PACKED = 1;
    private static final int MAX_PAGE = BATCH * 24 + 1;

    private BrickEdits() {}

    /** Convert global fine coordinates, including the cells immediately below zero. */
    public static Edit fine(int x, int y, int z, int piece, int color) {
        return new Edit(Math.floorDiv(x,16), Math.floorDiv(y,16), Math.floorDiv(z,16), piece, 4,
                Math.floorMod(x,16), Math.floorMod(y,16), Math.floorMod(z,16), color);
    }

    public record Frame(int generator, long base, long revision, List<Edit> edits) {
        public Frame {
            edits = List.copyOf(edits);
        }

        public static Frame snapshot(int generator, WorldVoxels.History history) {
            return new Frame(generator, -1, history.revision(), List.copyOf(history.values()));
        }

        public static Frame delta(int generator, long base, List<Edit> edits) {
            return new Frame(generator, base, Math.addExact(base, edits.size()), edits);
        }
    }

    /** Reader-side fence. A gap or conflict requires a new authoritative snapshot. */
    public static final class Cursor {
        private final int generator;
        private long revision;
        private Frame last;

        public Cursor(Frame snapshot) throws IOException {
            check(snapshot.generator, snapshot.base, snapshot.revision, snapshot.edits.size(), true);
            generator = snapshot.generator;
            revision = snapshot.revision;
        }

        public boolean advance(Frame delta) throws IOException {
            check(delta.generator, delta.base, delta.revision, delta.edits.size(), false);
            if (delta.equals(last)) return false;
            if (delta.generator != generator || delta.base != revision)
                throw new IOException("Brick revision mismatch. Reconnect for a fresh snapshot.");
            last = delta;
            revision = delta.revision;
            return true;
        }
    }

    public static void validate(Edit edit, int generator, ModelLibrary models) throws IOException {
        if (!edit.validFor(generator) || !models.has(edit.type()))
            throw new IOException("Invalid brick edit or missing model");
    }

    private static void check(int generator, long base, long revision, int count, boolean snapshot)
            throws IOException {
        try { Terrain.maxY(generator); }
        catch (IllegalArgumentException e) { throw new IOException("Unsupported brick generator", e); }
        if (count < 0 || count > MAX_EDITS || revision < count || revision > MAX_REVISION
                || (snapshot ? base != -1 : base < 0 || count == 0 || count > BATCH || revision - count != base))
            throw new IOException("Invalid brick frame count or revision");
    }

    public static void write(DataOutputStream out, Frame frame, ModelLibrary models) throws IOException {
        var edits = frame.edits;
        check(frame.generator, frame.base, frame.revision, edits.size(), frame.base == -1);
        for (var edit : edits) validate(edit, frame.generator, models);
        CRC32 crc = new CRC32();
        var header = new ByteArrayOutputStream();
        var data = new DataOutputStream(header);
        data.writeInt(MAGIC);
        data.writeInt(frame.generator);
        data.writeLong(frame.base);
        data.writeLong(frame.revision);
        data.writeInt(edits.size());
        byte[] bytes = header.toByteArray();
        crc.update(bytes);
        out.write(bytes);
        for (int i = 0; i < edits.size(); i += BATCH) {
            var page = edits.subList(i, Math.min(i + BATCH, edits.size()));
            bytes = encode(page);
            out.writeInt(bytes.length);
            out.write(bytes);
            crc.update(bytes);
        }
        out.writeInt((int) crc.getValue());
    }

    private static int code(Edit e) { return (e.type() << 24) | e.color(); }

    private static byte[] encode(List<Edit> page) throws IOException {
        Map<Integer,Integer> palette = new LinkedHashMap<>();
        for (var e : page) {
            palette.putIfAbsent(code(e), palette.size());
            if (palette.size() > 256) break;
        }
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        if (palette.size() <= 256) {
            out.writeByte(PACKED);
            out.writeShort(palette.size());
            for (int value : palette.keySet()) out.writeInt(value);
            Edit previous = null;
            for (var e : page) {
                boolean fresh = previous == null || previous.x() != e.x()
                        || previous.y() != e.y() || previous.z() != e.z();
                out.writeShort((fresh ? 0x8000 : 0) | e.depth() << 12 | e.iz() << 8 | e.iy() << 4 | e.ix());
                if (fresh) {
                    out.writeInt(e.x());
                    out.writeInt(e.y());
                    out.writeInt(e.z());
                }
                out.writeByte(palette.get(code(e)));
                previous = e;
            }
            if (bytes.size() <= 1 + page.size() * 24) return bytes.toByteArray();
            bytes.reset();
        }
        out.writeByte(RAW);
        for (var e : page) e.write(out);
        return bytes.toByteArray();
    }

    /** No caller sees a partial frame, even if its last page or CRC is truncated. */
    public static Frame read(DataInputStream in, int expectedGenerator, ModelLibrary models, boolean snapshot)
            throws IOException {
        return read(in, expectedGenerator, models, snapshot, MAX_EDITS);
    }

    static Frame read(DataInputStream in, int expectedGenerator, ModelLibrary models, boolean snapshot,
            int limit) throws IOException {
        byte[] header = new byte[28];
        in.readFully(header);
        var data = new DataInputStream(new ByteArrayInputStream(header));
        if (data.readInt() != MAGIC || data.readInt() != expectedGenerator)
            throw new IOException("Brick version or generator mismatch");
        long base = data.readLong(), revision = data.readLong();
        int count = data.readInt();
        check(expectedGenerator, base, revision, count, snapshot);
        if (count > limit) throw new IOException("Brick page over budget");
        var crc = new CRC32();
        crc.update(header);
        var edits = new ArrayList<Edit>();
        while (edits.size() < count) {
            int n = Math.min(BATCH, count - edits.size());
            int length = in.readInt();
            if (length < 1 || length > MAX_PAGE || length > 1 + n * 24)
                throw new IOException("Invalid brick page length");
            byte[] bytes = new byte[length];
            in.readFully(bytes);
            crc.update(bytes);
            decode(bytes, n, edits, expectedGenerator, models);
        }
        if (in.readInt() != (int) crc.getValue()) throw new IOException("Brick checksum mismatch");
        return new Frame(expectedGenerator, base, revision, edits);
    }

    private static void decode(byte[] bytes, int n, List<Edit> edits, int generator, ModelLibrary models)
            throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(bytes));
        int mode = in.readUnsignedByte();
        int[] palette = null;
        if (mode == PACKED) {
            int size = in.readUnsignedShort();
            if (size == 0 || size > Math.min(n,256)) throw new IOException("Invalid brick palette size");
            palette = new int[size];
            for (int i = 0; i < size; i++) palette[i] = in.readInt();
        } else if (mode != RAW) throw new IOException("Unknown brick encoding");
        int x = 0, y = 0, z = 0;
        for (int i = 0; i < n; i++) {
            Edit e;
            if (palette == null) e = Edit.read(in);
            else {
                int bits = in.readUnsignedShort();
                if ((bits & 0x8000) != 0) {
                    x = in.readInt();
                    y = in.readInt();
                    z = in.readInt();
                } else if (i == 0) throw new IOException("Missing brick address");
                int id = in.readUnsignedByte();
                if (id >= palette.length) throw new IOException("Invalid brick palette index");
                int code = palette[id];
                e = new Edit(x,y,z,code >>> 24, bits >>> 12 & 7, bits & 15, bits >>> 4 & 15,
                        bits >>> 8 & 15, code & 0xffffff);
            }
            validate(e, generator, models);
            edits.add(e);
        }
        if (in.read() != -1) throw new IOException("Trailing brick page data");
    }
}
