package dev.jayms.net;

import java.io.*;

/** The wire version fixes the maximum total roster, including the local player. */
public enum SessionProfile {
    STANDARD(Protocol.VERSION, 32),
    STAGING(31, 64),
    DETAIL(33, 128),
    BRICKS(0x425201, 32),
    CHUNKS(0x425202, 32),
    CITY(0x425203, 32),
    MIXED128(0x425204, 128),
    MIXED256(0x425205, 256),
    TRIAL512(0x425206, 512),
    TRIAL1000(0x425207, 1000);

    public boolean trial() { return trial(version); }
    public static boolean trial(int v) { return v == TRIAL512.version || v == TRIAL1000.version; }

    public boolean mixed() { return this == MIXED128 || this == MIXED256 || trial(); }
    public boolean detail() { return this == DETAIL || mixed(); }
    public boolean cityStream() { return this == CITY || mixed(); }
    public static boolean mixed(int v) { return v == MIXED128.version || v == MIXED256.version || trial(v); }
    private int capabilities() { return mixed() ? 15 : this == DETAIL ? 3 : EXTENDED_ROSTER; }

    // Stable refusals also understood by the gateway. Never forward arbitrary auth text.
    public static final String FULL = "Server full or stopping.";
    public static final String SNAPSHOT_BUSY = "Snapshot busy. Try again later.";
    public final int version, capacity;
    private static final int EXTENDED_ROSTER = 1;

    SessionProfile(int version, int capacity) {
        this.version = version;
        this.capacity = capacity;
    }

    // Successful login already carries an ignored UTF greeting on all profiles.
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
            case "mixed128" -> MIXED128;
            case "mixed256" -> MIXED256;
            default -> throw new IllegalArgumentException("--session-limit must be 32, 64, mixed128 or mixed256");
        };
    }

    public void writeCapabilities(DataOutput out) throws IOException {
        if (this == STAGING || detail()) {
            out.writeInt(capabilities());
            out.writeInt(capacity);
        }
    }

    public static int readCapacity(DataInput in, int version) throws IOException {
        if (version <= Protocol.VERSION || version == BRICKS.version || version == CHUNKS.version || version == CITY.version) return STANDARD.capacity;
        for (var profile : values()) {
            if (version != profile.version) continue;
            if (in.readInt() == profile.capabilities() && in.readInt() == profile.capacity)
                return profile.capacity;
            break;
        }
        throw new IOException("Invalid roster capabilities");
    }
}
