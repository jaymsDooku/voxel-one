package dev.jayms.net;

import dev.jayms.net.city.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import static dev.jayms.net.DurableStore.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class DurableStoreTest {
    @TempDir Path directory;
    static final MultiplayerServer.Streams NORMAL = new MultiplayerServer.Streams() {};
    private static final List<String> PARTS = List.of("", ".city", ".city.history");

    private static MultiplayerServer.Streams interrupt(DurableStore.Phase phase) {
        return new MultiplayerServer.Streams() {
            public void phase(DurableStore.Phase step) throws IOException {
                if (step == phase) throw new IOException("Interrupt " + step);
            }
        };
    }

    private Path file(String suffix) { return directory.resolve("save" + suffix); }

    private MultiplayerServer server(Path path, long seed, GameConfig config, MultiplayerServer.Streams streams)
            throws Exception {
        return new MultiplayerServer("127.0.0.1", 0, path, new AccountStore(null), SSLContext.getDefault(),
                seed, config, ProductionCatalog.cityGame(), Terrain.CURRENT_VERSION, streams);
    }

    private DurableStore.Encoder fixture(int hour) throws Exception {
        var prefix = directory.resolve("fixture" + hour);
        try (var server = server(prefix, hour, new GameConfig(true,true,1200,hour), NORMAL)) {
            server.applyCityEdits(List.of(new Protocol.Edit(12,80,24,Blocks.STONE)));
        }
        return (world, city) -> {
            for (var suffix : PARTS)
                Files.copy(Path.of(prefix + suffix),Path.of(world + suffix),StandardCopyOption.REPLACE_EXISTING);
        };
    }

    @Test void replayEveryBoundaryTwiceWithMatchedWorldCityAndHistory() throws Exception {
        var before = fixture(8);
        var after = fixture(9);
        for (var step : DurableStore.Phase.values()) {
            new DurableStore(file(""), NORMAL).commit(UUID.randomUUID(),true,before);
            var store = new DurableStore(file(""), interrupt(step));
            if (step == PREPARED || step == RENAMED)
                assertThrows(IOException.class, () -> store.commit(UUID.randomUUID(),true,after));
            else store.commit(UUID.randomUUID(),true,after);
            // No graceful save between the interruption and either fresh recovery.
            int expected = step == PREPARED ? 8 : 9;
            if (step == PREPARED) Files.write(file(".prepare"), new byte[]{1,2,3});
            for (int restart = 0; restart < 2; restart++) {
                new DurableStore(file(""), NORMAL);
                for (var suffix : PARTS)
                    assertEquals(-1, Files.mismatch(directory.resolve("fixture" + expected + suffix), file(suffix)), step.name());
                var city = CitySimulation.load(file(".city"));
                assertEquals(expected, city.config().startHour());
                var history = CityHistory.load(file(".city.history"), file(".city"), city.config(), city.elapsed());
                assertTrue(history.revision() > 0);
                assertFalse(Files.exists(file(".journal")));
            }
        }
    }

    @Test void rejectTornCommitCorruptedImageAndSequenceGap() throws Exception {
        DurableStore.Encoder encode = (world, city) -> {
            Files.writeString(world,"world");
            Files.writeString(city,"city");
        };
        new DurableStore(file(""), NORMAL).commit(UUID.randomUUID(),false,encode);
        var first = Files.readAllBytes(file(".checkpoint"));
        new DurableStore(file(""), NORMAL).commit(UUID.randomUUID(),false,encode);
        var second = Files.readAllBytes(file(".checkpoint"));
        new DurableStore(file(""), interrupt(COMMITTED)).commit(UUID.randomUUID(),false,encode);
        var journal = Files.readAllBytes(file(".journal"));
        Files.write(file(".checkpoint"),first);
        assertThrows(IOException.class, () -> new DurableStore(file(""), NORMAL));
        Files.write(file(".checkpoint"),second);
        Files.write(file(".journal"),Arrays.copyOf(journal,journal.length-1));
        assertThrows(IOException.class, () -> new DurableStore(file(""), NORMAL));
        Files.write(file(".journal"),journal);
        Files.writeString(file(".after"),"World");
        assertThrows(IOException.class, () -> new DurableStore(file(""), NORMAL));
        assertEquals("world",Files.readString(file("")));
    }

    @Test void overlappingBarriersWriteSeparateRevisions() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var counts = new ArrayList<Integer>();
        var streams = new MultiplayerServer.Streams() {
            public OutputStream checkpoint(Path path) throws IOException {
                entered.countDown();
                try {
                    if (!release.await(10,TimeUnit.SECONDS)) throw new IOException("Gate timeout");
                } catch (InterruptedException e) { throw new IOException(e); }
                return Files.newOutputStream(path);
            }
            public void phase(DurableStore.Phase step) throws IOException {
                if (step != PUBLISHED) return;
                try (var in = new DataInputStream(Files.newInputStream(file("")))) {
                    if (in.readInt() != Protocol.MAGIC || in.readInt() != -8)
                        throw new IOException("Unexpected test world");
                    in.readLong();
                    in.readInt();
                    dev.jayms.net.model.ModelLibrary.read(in);
                    counts.add(in.readInt());
                }
            }
        };
        try (var server = server(file(""),42,GameConfig.sandbox(),streams)) {
            var edits = new ArrayList<Protocol.Edit>();
            for (int i = 0; i < 50_000; i++)
                edits.add(new Protocol.Edit(i % 250,80,i / 250,Blocks.STONE));
            server.applyCityEdits(edits);
            var first = new FutureTask<Void>(() -> { server.persist(); return null; });
            var second = new FutureTask<Void>(() -> { server.persist(); return null; });
            new Thread(first).start();
            try {
                assertTrue(entered.await(10,TimeUnit.SECONDS));
                server.applyCityEdits(List.of(new Protocol.Edit(12,81,24,Blocks.STONE)));
                new Thread(second).start();
                assertThrows(TimeoutException.class, () -> second.get(100,TimeUnit.MILLISECONDS));
            } finally {
                release.countDown();
            }
            first.get(10,TimeUnit.SECONDS);
            second.get(10,TimeUnit.SECONDS);
            assertEquals(List.of(50_000,50_001),counts);
            var metrics = server.metricsSnapshot().activity();
            System.out.println("Dense world bytes=" + Files.size(file("")) + " capture="
                    + metrics.get(ServerMetrics.Operation.CAPTURE).work() + " writer="
                    + metrics.get(ServerMetrics.Operation.CHECKPOINT));
        }
    }

    @Test void failStopCannotReportSuccessfulCloseOrOverwriteUncertainCommit() throws Exception {
        var old = server(file(""),11,GameConfig.sandbox(),interrupt(RENAMED));
        assertThrows(IOException.class, old::persist);
        assertThrows(IOException.class, old::close);
        assertThrows(IOException.class, old::close);
        assertTrue(Files.exists(file(".journal")));
        new DurableStore(file(""),NORMAL);
        assertEquals(11,seed(file("")));
    }

    private static long seed(Path path) throws IOException {
        try (var in = new DataInputStream(Files.newInputStream(path))) {
            in.readLong();
            return in.readLong();
        }
    }

    @Test void interruptedCloseDrainsBeforeReplacementOwnerStarts() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closing = new CountDownLatch(1);
        var path = directory.resolve("live/world.dat");
        var streams = new MultiplayerServer.Streams() {
            public OutputStream checkpoint(Path path) throws IOException {
                entered.countDown();
                try {
                    if (!release.await(10,TimeUnit.SECONDS)) throw new IOException("Gate timeout");
                } catch (InterruptedException e) { throw new IOException(e); }
                return Files.newOutputStream(path);
            }
        };
        try (var old = server(path,11,GameConfig.sandbox(),streams)) {
            var active = new FutureTask<Void>(() -> { old.persist(); return null; });
            var first = new FutureTask<Boolean>(() -> {
                Thread.currentThread().interrupt();
                closing.countDown();
                old.close();
                return Thread.currentThread().isInterrupted();
            });
            var retry = new FutureTask<Void>(() -> { old.close(); return null; });
            new Thread(active).start();
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                var closer = new Thread(first);
                closer.start();
                assertTrue(closing.await(5,TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> first.get(100,TimeUnit.MILLISECONDS));
                closer.interrupt();
                new Thread(retry).start();
                assertThrows(TimeoutException.class, () -> retry.get(100,TimeUnit.MILLISECONDS));
                assertFalse(first.isDone());
                assertThrows(IOException.class, () -> server(path,22,GameConfig.sandbox(),NORMAL));
            } finally {
                release.countDown();
            }
            assertTrue(first.get(5,TimeUnit.SECONDS));
            retry.get(5,TimeUnit.SECONDS);
            active.get(5,TimeUnit.SECONDS);
            assertEquals(2,old.metricsSnapshot().activity().get(ServerMetrics.Operation.CHECKPOINT).work().completed());
            assertEquals(11,seed(path));
        }
        // Move the old generation aside so startup selects the replacement seed.
        Files.move(path.getParent(),directory.resolve("archived"));
        try (var replacement = server(path,22,GameConfig.sandbox(),NORMAL)) {
            replacement.persist();
        }
        new DurableStore(path,NORMAL);
        assertEquals(22,seed(path));
    }

    @Test void finalCaptureRetainsOwnershipUntilWriterDrains() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var streams = new MultiplayerServer.Streams() {
            public OutputStream checkpoint(Path path) throws IOException {
                entered.countDown();
                try { if (!release.await(10,TimeUnit.SECONDS)) throw new IOException("Gate timeout"); }
                catch (InterruptedException e) { throw new IOException(e); }
                return Files.newOutputStream(path);
            }
        };
        try (var old = server(file(""),11,GameConfig.sandbox(),streams)) {
            var close = new FutureTask<Void>(() -> { old.close(); return null; });
            new Thread(close).start();
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                assertThrows(IOException.class, () -> server(file(""),22,GameConfig.sandbox(),NORMAL));
            } finally {
                release.countDown();
            }
            close.get(5,TimeUnit.SECONDS);
        }
        try (var replacement = server(file(""),22,GameConfig.sandbox(),NORMAL)) {
            replacement.persist();
            assertEquals(11,seed(file("")));
        }
    }

    @Test void boundedAutosavesAndExplicitBarrierDuringShutdown() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var streams = new MultiplayerServer.Streams() {
            public OutputStream checkpoint(Path path) throws IOException {
                entered.countDown();
                try { if (!release.await(10,TimeUnit.SECONDS)) throw new IOException("Gate timeout"); }
                catch (InterruptedException e) { throw new IOException(e); }
                return Files.newOutputStream(path);
            }
        };
        try (var server = server(file(""), 42, GameConfig.sandbox(), streams)) {
            var barrier = new FutureTask<Void>(() -> { server.persist(); return null; });
            new Thread(barrier).start();
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                for (int i = 0; i < 100; i++) server.autosave();
                assertEquals(1,server.metricsSnapshot().activity().get(ServerMetrics.Operation.CAPTURE).work().completed());
                server.applyCityEdits(List.of(new Protocol.Edit(12,80,24,Blocks.STONE)));
                var close = new FutureTask<Void>(() -> { server.close(); return null; });
                new Thread(close).start();
                assertThrows(TimeoutException.class, () -> close.get(100,TimeUnit.MILLISECONDS));
                release.countDown();
                barrier.get(5,TimeUnit.SECONDS);
                close.get(5,TimeUnit.SECONDS);
                var metrics = server.metricsSnapshot().activity();
                assertEquals(2,metrics.get(ServerMetrics.Operation.CAPTURE).work().completed());
            } finally {
                release.countDown();
            }
        }
        try (var server = server(file(""), 1, GameConfig.sandbox(), NORMAL)) {
            assertEquals(1,server.bridgeJournal().revision());
        }
    }
}
