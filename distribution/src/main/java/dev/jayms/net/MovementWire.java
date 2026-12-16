package dev.jayms.net;

import java.io.*;
import static dev.jayms.net.Protocol.*;

/** Negotiated prefix before one ordinary mutation, and reliable owner-only replies. */
public final class MovementWire {
    private MovementWire() {}
    static final String SUFFIX = " [movement-v1]";
    static final String REQUIRED = "Server requires a movement-v1 client.";
    static final int LOGIN_FLAG = 0x80;
    static final int COMMAND = 38, RESPONSE = 39;

    public enum Reason { ACCEPT, STALE, SAMPLE, SPEED, BLOCKED, AIR, MOUNT, RESPAWN, INVALID }
    public enum Mode { WALK, FLIGHT, RIDE }

    static boolean mutation(int tag) {
        return switch (tag) {
            case MOVE, BLOCK, CRAFT, DROP_ITEM, SWAP, MODEL_CREATE, CITY_COMMAND, BRIDGE_LOAD -> true;
            default -> false;
        };
    }

    // A fresh sample uses its command number. Only interactions may reference older samples.
    record Header(long generation, long command, long sample, int mount, Pose extra) {
        void write(DataOutputStream out) throws IOException {
            out.writeByte(COMMAND);
            out.writeLong(generation);
            out.writeLong(command);
            out.writeLong(sample);
            out.writeInt(mount);
            out.writeBoolean(extra != null);
            if (extra != null) extra.write(out);
        }

        static Header read(DataInputStream in) throws IOException {
            return new Header(in.readLong(), in.readLong(), in.readLong(), in.readInt(),
                    in.readBoolean() ? Pose.read(in) : null);
        }
    }

    public record Reply(long generation, long command, Pose pose, int mount, Reason reason) {
        public Mode mode() { return mount != 0 ? Mode.RIDE : pose.flying() ? Mode.FLIGHT : Mode.WALK; }
        public boolean accepted() { return reason == Reason.ACCEPT; }

        Outbox.Frame frame() throws IOException {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeByte(RESPONSE);
            out.writeLong(generation);
            out.writeLong(command);
            pose.write(out);
            out.writeInt(mount);
            out.writeByte(reason.ordinal());
            return new Outbox.Frame(ServerMetrics.Family.MOVE, pose.id(), false, bytes.toByteArray());
        }

        static Reply read(DataInputStream in, int id, int generator) throws IOException {
            long generation = in.readLong(), command = in.readLong();
            Pose pose = Pose.read(in);
            int mount = in.readInt(), reason = in.readUnsignedByte();
            if (generation == 0 || pose.id() != id || !pose.validFor(generator) || mount < 0
                    || mount != 0 && pose.flying() || reason >= Reason.values().length)
                throw new IOException("Invalid movement reply");
            return new Reply(generation, command, pose, mount, Reason.values()[reason]);
        }
    }
}
