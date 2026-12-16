package dev.jayms.net;

import dev.jayms.GameIdentity;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Local operator configuration. A peer may supply only a home ID. */
public final class WorldDirectory {
    static final int MAGIC = 0x564f4401;
    static final String HOME = "Home world: ";
    public record Entry(GameIdentity game, String id, String host, int port, String pin, int limit) {}
    private final List<Entry> entries = new ArrayList<>();

    static void validate(String id) throws IOException {
        if (!id.matches("[a-z][a-z0-9-]{0,31}")) throw new IOException("Invalid world ID");
    }

    public WorldDirectory(Path file) throws IOException {
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            var fields = line.strip().split("\\s+");
            if (fields.length != 6) throw new IOException("Invalid directory row");
            try {
                var game = GameIdentity.parse(fields[0]);
                validate(fields[1]);
                var entry = new Entry(game, fields[1], fields[2], Integer.parseInt(fields[3]),
                        fields[4], Integer.parseInt(fields[5]));
                if ((game != GameIdentity.CITY && game != GameIdentity.SANDBOX)
                        || entry.port < 1 || entry.port > 65535 || entry.limit < 1
                        || !entry.pin.matches("[0-9a-f]{64}")
                        || entries.stream().anyMatch(other -> other.game == game && other.id.equals(entry.id)
                            || other.host.equalsIgnoreCase(entry.host) && other.port == entry.port))
                    throw new IOException("Invalid or duplicate world entry");
                entries.add(entry);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Invalid world entry", invalid);
            }
        }
    }

    public static WorldDirectory configured() throws IOException {
        String path = System.getProperty("voxel.worldDirectory");
        return path == null ? null : new WorldDirectory(Path.of(path));
    }

    Entry lookup(GameIdentity game, String id) throws IOException {
        return entries.stream().filter(e -> e.game == game && e.id.equals(id)).findFirst()
                .orElseThrow(() -> new IOException("World unavailable"));
    }

    public Entry endpoint(GameIdentity game, String host, int port) throws IOException {
        return entries.stream().filter(e -> e.game == game && e.host.equalsIgnoreCase(host) && e.port == port)
                .findFirst().orElseThrow(() -> new IOException("Unknown world endpoint"));
    }
}
