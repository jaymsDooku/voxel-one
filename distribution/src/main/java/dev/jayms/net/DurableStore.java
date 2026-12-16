package dev.jayms.net;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.*;
import java.util.*;

import static java.nio.file.StandardCopyOption.*;

/** Single writer. A journal slot holds one complete redo image until the checkpoint covers it. */
final class DurableStore {
    enum Phase { PREPARED, RENAMED, COMMITTED, WORLD, CITY, HISTORY, PUBLISHED, COMPACTED }
    interface Encoder { void write(Path world, Path city) throws IOException; }

    private static final int VERSION = 0x564f4a01;
    private static final long MAX_IMAGE = 1L << 30;
    private final Path world, journal, checkpoint, temp;
    private final MultiplayerServer.Streams streams;
    private long sequence;
    private boolean pending;
    static final class Uncertain extends IOException {
        Uncertain(Throwable cause) { super("Cannot confirm journal durability, restart required", cause); }
    }
    private Uncertain uncertain;

    DurableStore(Path file, MultiplayerServer.Streams streams) throws IOException {
        this.streams = streams;
        world = file.toAbsolutePath();
        journal = path(".journal");
        checkpoint = path(".checkpoint");
        temp = path(".prepare");
        recover();
    }

    private Path path(String suffix) {
        return world.resolveSibling(world.getFileName() + suffix);
    }

    private Path image(int index, boolean staged) {
        return path((staged ? ".after" : "") + switch (index) {
            case 0 -> "";
            case 1 -> ".city";
            case 2 -> ".city.history";
            default -> throw new AssertionError();
        });
    }

    static void force(Path file) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    static void sync(Path directory) throws IOException {
        // The JDK Windows provider cannot open directories for fsync.
        if (File.separatorChar == '\\') return;
        try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private record Part(long length, String hash) {
        static Part of(Path file) throws IOException {
            long length = Files.size(file);
            if (length <= 0 || length > MAX_IMAGE) throw new IOException("Bad checkpoint size");
            var sha = digest();
            try (var in = new DigestInputStream(Files.newInputStream(file), sha)) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            return new Part(length, HexFormat.of().formatHex(sha.digest()));
        }
    }

    private record Record(long sequence, UUID operation, List<Part> parts) {
        void write(Path file) throws IOException {
            var sha = digest();
            try (var out = new DataOutputStream(new DigestOutputStream(Files.newOutputStream(file), sha))) {
                out.writeInt(VERSION);
                out.writeLong(sequence);
                out.writeLong(operation.getMostSignificantBits());
                out.writeLong(operation.getLeastSignificantBits());
                out.writeInt(parts.size());
                for (var part : parts) {
                    out.writeLong(part.length);
                    out.writeUTF(part.hash);
                }
                out.write(sha.digest());
            }
            force(file);
        }

        static Record read(Path file) throws IOException {
            if (Files.size(file) > 512) throw new IOException("Oversized checkpoint record");
            var bytes = Files.readAllBytes(file);
            if (bytes.length < 64) throw new IOException("Truncated checkpoint record");
            try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
                if (in.readInt() != VERSION) throw new IOException("Unknown checkpoint format");
                long sequence = in.readLong();
                var id = new UUID(in.readLong(), in.readLong());
                int count = in.readInt();
                if (sequence <= 0 || count < 2 || count > 3) throw new IOException("Invalid checkpoint");
                var parts = new ArrayList<Part>();
                for (int i = 0; i < count; i++) parts.add(new Part(in.readLong(), in.readUTF()));
                if (!MessageDigest.isEqual(digest().digest(Arrays.copyOf(bytes, bytes.length - 32)),
                        in.readNBytes(32)) || in.read() != -1) throw new IOException("Damaged checkpoint");
                return new Record(sequence, id, parts);
            }
        }
    }

    private void verify(Record record, boolean staged) throws IOException {
        for (int i = 0; i < record.parts.size(); i++)
            if (!record.parts.get(i).equals(Part.of(image(i, staged))))
                throw new IOException("Damaged checkpoint image " + i);
    }

    private void recover() throws IOException {
        var base = Files.notExists(checkpoint) ? null : Record.read(checkpoint);
        sequence = base == null ? 0 : base.sequence;
        if (Files.notExists(journal)) {
            if (base != null) verify(base, false);
            if (pending) sync(world.getParent());
            pending = false;
            return;
        }
        var redo = Record.read(journal);
        if (redo.equals(base)) {
            verify(base, false);
            compact();
        } else {
            if (redo.sequence != sequence + 1 || base != null && redo.operation.equals(base.operation))
                throw new IOException("Checkpoint sequence gap or conflict");
            verify(redo, true);
            publish(redo);
        }
        sequence = redo.sequence;
    }

    static void ensureDirectory(Path parent) throws IOException {
        var missing = new ArrayList<Path>();
        for (Path dir = parent; Files.notExists(dir); dir = dir.getParent()) missing.add(dir);
        Files.createDirectories(parent);
        for (var dir : missing) sync(dir.getParent());
    }

    void commit(UUID operation, boolean history, Encoder encoder) throws IOException {
        if (uncertain != null) throw uncertain;
        if (pending) recover();
        Path parent = world.getParent();
        ensureDirectory(parent);
        encoder.write(image(0,true), image(1,true));
        var parts = new ArrayList<Part>();
        for (int i = 0; i < (history ? 3 : 2); i++) {
            Path file = image(i,true);
            force(file);
            parts.add(Part.of(file));
        }
        var record = new Record(Math.incrementExact(sequence), operation, parts);
        record.write(temp);
        sync(parent);
        streams.phase(Phase.PREPARED);
        Files.move(temp, journal, ATOMIC_MOVE);
        try {
            streams.phase(Phase.RENAMED);
            sync(parent);
        } catch (IOException | RuntimeException failure) {
            uncertain = new Uncertain(failure);
            throw uncertain;
        }
        sequence = record.sequence;
        pending = true;
        try {
            streams.phase(Phase.COMMITTED);
            publish(record);
        } catch (IOException | RuntimeException failure) {
            // The caller owns a durable success. Finish replay before reusing any after-image.
            System.err.println("Checkpoint deferred to recovery: " + failure.getMessage());
        }
    }

    private void publish(Record record) throws IOException {
        for (int i = 0; i < record.parts.size(); i++) {
            Files.copy(image(i,true), temp, REPLACE_EXISTING);
            force(temp);
            Files.move(temp, image(i,false), ATOMIC_MOVE, REPLACE_EXISTING);
            streams.phase(switch (i) {
                case 0 -> Phase.WORLD;
                case 1 -> Phase.CITY;
                default -> Phase.HISTORY;
            });
        }
        sync(world.getParent());
        record.write(temp);
        Files.move(temp, checkpoint, ATOMIC_MOVE, REPLACE_EXISTING);
        sync(world.getParent());
        streams.phase(Phase.PUBLISHED);
        compact();
    }

    private void compact() throws IOException {
        Files.delete(journal);
        sync(world.getParent());
        pending = false;
        for (int i = 0; i < 3; i++) Files.deleteIfExists(image(i,true));
        streams.phase(Phase.COMPACTED);
    }
}
