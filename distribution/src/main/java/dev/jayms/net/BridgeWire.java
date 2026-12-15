package dev.jayms.net;

import java.io.*;
import java.util.ArrayList;
import static dev.jayms.net.Protocol.*;

/** Optional Sandbox extension. A request carries no materials, physics state or edits. */
public final class BridgeWire {
    private BridgeWire() {}

    public record Load(long sequence, int x, int y, int z) {
        void write(DataOutputStream out) throws IOException {
            out.writeByte(BRIDGE_LOAD);
            out.writeLong(sequence);
            out.writeInt(x);
            out.writeInt(y);
            out.writeInt(z);
        }

        static Load read(DataInputStream in) throws IOException {
            return new Load(in.readLong(), in.readInt(), in.readInt(), in.readInt());
        }
    }

    public sealed interface Message permits Ready, Result, Snapshot, Delta, Remove {
        long tick();
        int tag();
        void payload(DataOutputStream out) throws IOException;

        default Outbox.Frame frame() {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(tag());
                out.writeLong(tick());
                payload(out);
            } catch (IOException impossible) {
                throw new UncheckedIOException(impossible);
            }
            return new Outbox.Frame(ServerMetrics.Family.of(tag()), 0, false, bytes.toByteArray());
        }
    }

    public record Ready(long tick, long lastSequence) implements Message {
        public int tag() { return BRIDGE_READY; }
        public void payload(DataOutputStream out) throws IOException { out.writeLong(lastSequence); }
    }

    public record Result(long tick, long sequence, long body, String message) implements Message {
        public boolean accepted() { return body > 0; }
        public int tag() { return BRIDGE_RESULT; }
        public void payload(DataOutputStream out) throws IOException {
            out.writeLong(sequence);
            out.writeLong(body);
            out.writeUTF(message);
        }
    }

    public record Snapshot(long tick, SpanLedger deck, float displacement) implements Message {
        public int tag() { return BRIDGE_SNAPSHOT; }
        public void payload(DataOutputStream out) throws IOException {
            out.writeLong(deck.lastId());
            out.writeFloat(displacement);
            out.writeByte(deck.fall());
            out.writeByte(deck.sources().size());
            for (var e : deck.sources()) e.write(out);
        }
    }

    public record Delta(long tick, long body, float displacement) implements Message {
        public int tag() { return BRIDGE_DELTA; }
        public void payload(DataOutputStream out) throws IOException {
            out.writeLong(body);
            out.writeFloat(displacement);
        }
    }

    public record Remove(long tick, long body) implements Message {
        public int tag() { return BRIDGE_REMOVE; }
        public void payload(DataOutputStream out) throws IOException { out.writeLong(body); }
    }

    static Message read(int tag, DataInputStream in, int generator) throws IOException {
        long tick = in.readLong();
        if (tick < 0) throw new IOException("Negative physics tick");
        if (tag == BRIDGE_READY) {
            long sequence = in.readLong();
            if (sequence < 0) throw new IOException("Invalid bridge sequence");
            return new Ready(tick, sequence);
        }
        if (tag == BRIDGE_RESULT) {
            long sequence = in.readLong(), body = in.readLong();
            if (body < 0 || body > 0 && sequence <= 0) throw new IOException("Invalid bridge result");
            return new Result(tick, sequence, body, Protocol.readText(in,128));
        }
        long body = in.readLong();
        if (body <= 0) throw new IOException("Invalid bridge ID");
        if (tag == BRIDGE_REMOVE) return new Remove(tick, body);
        float dy = in.readFloat();
        if (!(dy >= -SpanLedger.MAX_FALL && dy <= 0)) throw new IOException("Invalid deck offset");
        if (tag == BRIDGE_DELTA) return new Delta(tick, body, dy);
        if (tag != BRIDGE_SNAPSHOT) throw new IOException("Invalid bridge message");
        int fall = in.readUnsignedByte(), count = in.readUnsignedByte();
        if (count < 3 || count > SpanLedger.MAX_LENGTH || dy < -fall) throw new IOException("Invalid bridge length");
        var cells = new ArrayList<Edit>(count);
        for (int i=0; i<count; i++) {
            var e = Edit.read(in);
            if (!e.validFor(generator)) throw new IOException("Invalid deck bounds");
            cells.add(e);
        }
        try {
            return new Snapshot(tick, new SpanLedger(body,cells,fall,0), dy);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid bridge baseline",e);
        }
    }
}
