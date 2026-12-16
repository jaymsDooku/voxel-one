package dev.jayms.net;

import java.io.*;
import java.nio.file.*;

/** All workers for one game share a root, read-only credentials and durable home records. */
record WorldWorker(WorldDirectory.Entry entry, Path root, boolean provision) {
    Path gameRoot() { return root.resolve(entry.game().key); }
    Path save() { return gameRoot().resolve("world-" + entry.id()).resolve("world.dat"); }
    Path accounts() { return gameRoot().resolve("accounts.db"); }
    Path home(String name) { return gameRoot().resolve(name + ".home"); }

    private Path assignment(String name) { return gameRoot().resolve(name + ".assigned"); }

    void validate(SessionProfile profile) throws IOException {
        if (entry.limit() > profile.capacity) throw new IOException("Admission exceeds session profile");
        if (Files.isSymbolicLink(gameRoot()))
            throw new IOException("Storage path alias");
        FileClaim.check(accounts());
        if (!Files.isRegularFile(accounts())) throw new IOException("Provision accounts before starting");
    }

    void prepare() throws IOException {
        Path directory = save().getParent();
        Path record = gameRoot().resolve("world-" + entry.id() + ".identity");
        Path marker = directory.resolve("identity");
        FileClaim.check(record);
        FileClaim.check(marker);
        if (provision) {
            if (!Files.notExists(directory)) throw new IOException("World already exists");
            // Reserve the ID outside the save directory so deleting a save cannot recycle it.
            String identity = entry.game().key + "/" + entry.id() + "/" + java.util.UUID.randomUUID();
            Files.writeString(record, identity, StandardOpenOption.CREATE_NEW);
            DurableStore.force(record);
            DurableStore.sync(gameRoot());
            Files.createDirectory(directory);
            Files.writeString(marker, identity, StandardOpenOption.CREATE_NEW);
            DurableStore.force(marker);
            DurableStore.sync(directory);
            DurableStore.sync(gameRoot());
        }
        if (Files.isSymbolicLink(directory) || !Files.readString(record).equals(Files.readString(marker))
                || !Files.readString(record).startsWith(entry.game().key + "/" + entry.id() + "/")) throw new IOException("World unavailable");
        try (var files = Files.list(directory)) {
            for (Path path : files.toList()) FileClaim.check(path);
        }
    }

    void verify() throws IOException {
        if (!provision && !Files.isRegularFile(save().resolveSibling("world.dat.checkpoint")))
            throw new IOException("Missing world checkpoint");
    }

    String readHome(String name) throws IOException {
        Path path = home(name);
        Path witness = assignment(name);
        FileClaim.check(witness);
        if (Files.notExists(path) && Files.notExists(witness)) return null;
        String id = Files.readString(path);
        if (!id.equals(Files.readString(witness))) throw new IOException("Home records disagree");
        WorldDirectory.validate(id);
        return id;
    }

    void assign(String name) throws IOException {
        // Reserve the identity first. A crash between records requires operator recovery,
        // never a second first admission on an unrelated world.
        Path witness = assignment(name);
        Files.writeString(witness, entry.id(), StandardOpenOption.CREATE_NEW);
        DurableStore.force(witness);
        DurableStore.sync(gameRoot());
        Path temp = Files.createTempFile(gameRoot(), "assign-", ".tmp");
        try {
            Files.writeString(temp, entry.id());
            DurableStore.force(temp);
            Files.move(temp, home(name), StandardCopyOption.ATOMIC_MOVE);
            DurableStore.sync(gameRoot());
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
