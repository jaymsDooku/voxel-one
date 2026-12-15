package dev.jayms.net;

import dev.jayms.net.Protocol.Edit;
import java.io.*;
import java.util.*;
import java.util.zip.CRC32;

/** Offline v10 extension. One deck in transit, or just the last accepted command ID. */
public record SpanLedger(long lastId, List<Edit> sources, int fall, int ticks) {
    public static final int MAX_LENGTH = 15, MAX_FALL = 12, MAX_TICKS = 180;
    static final SpanLedger EMPTY = new SpanLedger(0, List.of(), 0, 0);

    public SpanLedger {
        sources = List.copyOf(sources);
        if (lastId < 0 || ticks < 0 || ticks > MAX_TICKS) throw new IllegalArgumentException("Invalid span state");
        if (sources.isEmpty()) {
            if (fall != 0 || ticks != 0) throw new IllegalArgumentException("Invalid settled state");
        } else {
            if (lastId == 0 || sources.size() < 3 || sources.size() > MAX_LENGTH || fall < 1 || fall > MAX_FALL)
                throw new IllegalArgumentException("Invalid span dimensions");
            var first = sources.get(0);
            int dx = sources.get(1).x() - first.x(), dz = sources.get(1).z() - first.z();
            if (!((dx == 1 && dz == 0) || (dx == 0 && dz == 1)))
                throw new IllegalArgumentException("Invalid span direction");
            for (int i = 0; i < sources.size(); i++) {
                var e = sources.get(i);
                if (!e.valid() || e.depth() != 0 || !timber(e.type())
                        || e.x() != first.x() + i * dx || e.z() != first.z() + i * dz || e.y() != first.y()
                        || e.y() - fall <= Terrain.MIN_Y)
                    throw new IllegalArgumentException("Invalid span cell");
            }
        }
    }

    public static boolean timber(int type) { return type == Blocks.WOOD || type == Blocks.PLANKS; }
    public boolean pending() { return !sources.isEmpty(); }
    public List<Edit> removals() { return sources.stream().map(e -> e.withType(Blocks.AIR)).toList(); }
    public List<Edit> destinations() {
        return sources.stream().map(e -> new Edit(e.x(), e.y() - fall, e.z(), e.type())).toList();
    }

    void write(DataOutputStream out) throws IOException {
        var buffer = new ByteArrayOutputStream();
        var data = new DataOutputStream(buffer);
        data.writeLong(lastId);
        data.writeByte(fall);
        data.writeByte(ticks);
        data.writeByte(sources.size());
        for (var e : sources) e.write(data);
        byte[] bytes = buffer.toByteArray();
        var crc = new CRC32();
        crc.update(bytes);
        out.writeInt(bytes.length);
        out.write(bytes);
        out.writeInt((int) crc.getValue());
    }

    static SpanLedger read(DataInputStream in, int generator, WorldVoxels.History history) throws IOException {
        int size = in.readInt();
        if (size < 11 || size > 11 + MAX_LENGTH * 24) throw new IOException("Invalid span size");
        byte[] bytes = new byte[size];
        in.readFully(bytes);
        var crc = new CRC32();
        crc.update(bytes);
        if (in.readInt() != (int) crc.getValue()) throw new IOException("Corrupt span record");
        var data = new DataInputStream(new ByteArrayInputStream(bytes));
        long last = data.readLong();
        int fall = data.readUnsignedByte(), ticks = data.readUnsignedByte(), count = data.readUnsignedByte();
        if (last <= 0 || count > MAX_LENGTH) throw new IOException("Invalid span record");
        var sources = new ArrayList<Edit>();
        for (int i = 0; i < count; i++) {
            var e = Edit.read(data);
            if (!e.validFor(generator) || !e.withType(Blocks.AIR).equals(history.get(e.key())))
                throw new IOException("Span does not match removed cells");
            sources.add(e);
        }
        if (data.read() != -1) throw new IOException("Trailing span data");
        try {
            return new SpanLedger(last, sources, fall, ticks);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid span", e);
        }
    }
}
