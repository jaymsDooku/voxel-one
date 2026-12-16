package dev.jayms.net;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Stable sidecars are never renamed or removed, including after a crash. */
final class FileClaim implements Closeable {
    private static final Set<Path> held = ConcurrentHashMap.newKeySet();
    private final Path path;
    private final FileChannel channel;

    static void check(Path file) throws IOException {
        if (Files.isSymbolicLink(file)) throw new IOException("Symbolic link in worker storage");
        if (Files.exists(file) && file.getFileSystem().supportedFileAttributeViews().contains("unix")
                && !Files.getAttribute(file,"unix:nlink").equals(1))
            throw new IOException("Linked worker file");
    }

    FileClaim(Path resource) throws IOException {
        Path absolute = resource.toAbsolutePath();
        if (absolute.getFileName().toString().endsWith(".lock"))
            throw new IOException("Reserved storage suffix");
        Path parent = absolute.getParent();
        DurableStore.ensureDirectory(parent);
        // Resolve parent aliases (including macOS /tmp) before checking the JVM registry.
        check(absolute);
        path = parent.toRealPath().resolve(absolute.getFileName() + ".lock");
        check(path);
        // POSIX record locks can be lost by closing ANY descriptor for this inode.
        // Reject in-process contenders before they open a second channel.
        if (!held.add(path)) throw new IOException("Resource in use");
        try {
            channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            try {
                if (channel.tryLock() == null) throw new IOException("Resource in use");
            } catch (Throwable failure) {
                channel.close();
                throw failure;
            }
        } catch (Throwable failure) {
            held.remove(path);
            throw failure;
        }
    }

    public synchronized void close() throws IOException {
        if (!channel.isOpen()) return;
        channel.close();
        held.remove(path);
    }
}
