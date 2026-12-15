package dev.jayms.net;

import java.io.*;

/** The wire version fixes the maximum total roster, including the local player. */
public enum SessionProfile {
    STANDARD(Protocol.VERSION, 32),
    STAGING(31, 64),
    BRICKS(0x425201, 32);

    // Stable refusals also understood by the gateway. Never forward arbitrary auth text.
    public static final String FULL = "Server full or stopping.";
    public static final String SNAPSHOT_BUSY = "Snapshot busy. Try again later.";
    public final int version, capacity;
    private static final int EXTENDED_ROSTER = 1;

    SessionProfile(int version, int capacity) {
        this.version = version;
        this.capacity = capacity;
    }

    // Successful login already carries an ignored UTF greeting on all three profiles.
    // Match the entire reply so a name or unrelated banner cannot enable command 16.
    static String roadRepairWelcome(String username) {
        return "Welcome " + AccountStore.normalize(username) + " [road-repair-v1]";
    }

    static String bridgeWelcome(String username) {
        return "Welcome " + AccountStore.normalize(username) + " [bridge-load-v1]";
    }

    public static SessionProfile parse(String capacity) {
        return switch (capacity) {
            case "32" -> STANDARD;
            case "64" -> STAGING;
            default -> throw new IllegalArgumentException("--session-limit must be 32 or 64");
        };
    }

    public void writeCapabilities(DataOutput out) throws IOException {
        if (this == STAGING) {
            out.writeInt(EXTENDED_ROSTER);
            out.writeInt(capacity);
        }
    }

    public static int readCapacity(DataInput in, int version) throws IOException {
        if (version <= Protocol.VERSION || version == BRICKS.version) return STANDARD.capacity;
        if (version != STAGING.version || in.readInt() != EXTENDED_ROSTER
                || in.readInt() != STAGING.capacity)
            throw new IOException("Invalid roster capabilities");
        return STAGING.capacity;
    }
}
