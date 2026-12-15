package dev.jayms.net;

import static dev.jayms.net.ServerMetrics.Family.*;
import static dev.jayms.net.ServerMetrics.Operation.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.ServerMetrics.*;
import dev.jayms.net.city.*;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.net.Socket;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class ServerMetricsTest {
    @TempDir Path temp;
    SecureTransport.ServerIdentity tls;
    MultiplayerServer server;
    private FutureTask<Void> listener;

    void start(MultiplayerServer.Streams streams) throws Exception {
        tls = SecureTransport.server(temp.resolve("tls"));
        server = new MultiplayerServer("127.0.0.1", 0, temp.resolve("world"),
                new AccountStore(temp.resolve("accounts")), tls.context(), Terrain.DEFAULT_SEED,
                GameConfig.sandbox(), ProductionCatalog.cityGame(), Terrain.CURRENT_VERSION, streams);
        listener = new FutureTask<>(() -> { server.run(); return null; });
        new Thread(listener).start();
    }

    @AfterEach void stop() throws Exception {
        if (server != null) server.close();
        if (listener != null) listener.get(5, TimeUnit.SECONDS);
    }

    static void until(BooleanSupplier condition) throws Exception {
        long start = System.nanoTime();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - start > 5_000_000_000L) fail("Metric did not converge");
            Thread.sleep(5);
        }
    }

    // Intentionally independent of the server's bulk read/write accounting.
    static class Trace extends InputStream {
        final InputStream in;
        int bytes;
        Trace(Socket socket) throws IOException { in = new BufferedInputStream(socket.getInputStream()); }
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) bytes++;
            return b;
        }
    }

    @Test void loopbackTraceMatchesBothDirectionsThroughMove() throws Exception {
        start(new MultiplayerServer.Streams() {});
        try (var socket = SecureTransport.connect("127.0.0.1", server.port(), tls.fingerprint())) {
            socket.setSoTimeout(5000);
            var trace = new Trace(socket);
            var in = new DataInputStream(trace);
            var out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            out.writeInt(Protocol.MAGIC);
            out.writeInt(Protocol.VERSION);
            out.writeByte(Protocol.REGISTER);
            out.writeUTF("tester");
            out.writeUTF("test-password");
            out.flush();
            int login = out.size();
            assertEquals(Protocol.MAGIC, in.readInt());
            assertEquals(Protocol.VERSION, in.readInt());
            assertTrue(in.readBoolean());
            in.readUTF();
            int auth = trace.bytes;
            in.readInt();
            var pose = Protocol.Pose.read(in);
            in.readUTF();
            in.readLong();
            in.readInt();
            ModelLibrary.read(in);
            Inventory.read(in, true);
            in.readUnsignedByte();
            for (int i = 0; i < 3; i++) assertEquals(0, in.readInt());
            CityFrame.read(in);
            int snapshot = trace.bytes - auth;
            assertEquals(1, server.metricsSnapshot().reservedSessions());
            assertEquals(0, server.metricsSnapshot().activeSessions());
            out.writeByte(Protocol.READY);
            out.writeByte(Protocol.MOVE);
            pose.write(out);
            out.flush();
            assertEquals(Protocol.READY, in.readUnsignedByte());
            assertEquals(Protocol.INVENTORY, in.readUnsignedByte());
            Inventory.read(in, true);
            in.readUnsignedByte();
            assertEquals(Protocol.JOIN, in.readUnsignedByte());
            Protocol.Pose.read(in);
            in.readUTF();
            until(() -> server.metricsSnapshot().sent().get(MOVE).messages() == 1);
            // Freeze periodic broadcasts, then drain any city frames already scheduled.
            synchronized (server) {
                until(() -> {
                    var b = server.metricsSnapshot().backlog();
                    return b.queued() == 0 && b.writing() == 0;
                });
                var m = server.metricsSnapshot();
                long cities = m.sent().get(CITY_STATE).messages();
                assertTrue(cities >= 1);
                for (long i = 0; i <= cities; i++) {
                    int tag = in.readUnsignedByte();
                    if (tag == Protocol.CITY_STATE) CityFrame.read(in);
                    else {
                        assertEquals(Protocol.MOVE, tag);
                        assertEquals(pose, Protocol.Pose.read(in));
                    }
                }
                assertEquals(new Traffic(1, auth, 0, 0), m.sent().get(AUTH));
                assertEquals(new Traffic(1, snapshot, 0, 0), m.sent().get(SNAPSHOT));
                assertEquals(new Traffic(1, login, 0, 0), m.received().get(AUTH));
                assertEquals(new Traffic(1, 1, 0, 0), m.received().get(READY));
                assertEquals(new Traffic(1, 1, 0, 0), m.sent().get(READY));
                assertEquals(out.size(), m.received().values().stream().mapToLong(Traffic::bytes).sum());
                assertEquals(trace.bytes, m.sent().values().stream().mapToLong(Traffic::bytes).sum());
                System.out.printf("Trace matched %d client bytes and %d server bytes (%d city frames)%n",
                        out.size(), trace.bytes, cities);
                assertEquals(1, m.activeSessions());
                assertThrows(UnsupportedOperationException.class, m.sent()::clear);
                assertFalse(m.toString().contains("tester"));
            }
            out.writeByte(255);
            out.flush();
            until(() -> server.metricsSnapshot().reservedSessions() == 0);
            var m = server.metricsSnapshot();
            assertEquals(0, m.activeSessions());
            assertEquals(new Traffic(0, 0, 1, 1), m.received().get(UNKNOWN));
            assertEquals(1, m.rejected().get(Rejection.UNKNOWN_MESSAGE));
            assertEquals(1, m.rejected().values().stream().mapToLong(Long::longValue).sum());
        }
    }

    static class Gate {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        void block() throws IOException {
            entered.countDown();
            try {
                if (!release.await(8, TimeUnit.SECONDS)) throw new IOException("Gate timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
    }

    @Test void blockedFlushAndCheckpointExposeDifferentLiveCauses() throws Exception {
        var writer = new Gate();
        var save = new Gate();
        start(new MultiplayerServer.Streams() {
            public OutputStream socket(Socket socket) throws IOException {
                return new FilterOutputStream(socket.getOutputStream()) {
                    int flushes;
                    @Override public void flush() throws IOException {
                        if (++flushes == 3) writer.block(); // ready
                        super.flush();
                    }
                    @Override public void write(byte[] b, int off, int len) throws IOException {
                        out.write(b, off, len);
                    }
                };
            }
            public OutputStream checkpoint(Path path) throws IOException {
                save.block();
                return Files.newOutputStream(path);
            }
        });
        try (var client = new MultiplayerClient("127.0.0.1", server.port(), "tester",
                "test-password".toCharArray(), true, tls.fingerprint())) {
            try {
                assertTrue(writer.entered.await(5, TimeUnit.SECONDS));
                var m = server.metricsSnapshot();
                assertEquals(0, m.sent().get(READY).messages());
                assertTrue(m.backlog().queued() >= 3);
                assertTrue(m.backlog().oldestQueuedNanos() > 0);
                assertTrue(m.backlog().oldestWriteNanos() > 0);
                assertTrue(m.backlog().oldestPendingNanos() >= m.backlog().oldestWriteNanos());
                assertEquals(0, m.activity().get(CHECKPOINT).work().active());
                writer.release.countDown();
                until(() -> server.metricsSnapshot().sent().get(CITY_STATE).messages() > 0);
                var task = new FutureTask<Void>(() -> { server.persist(); return null; });
                new Thread(task).start();
                assertTrue(save.entered.await(5, TimeUnit.SECONDS));
                client.swap(0, 1);
                until(() -> server.metricsSnapshot().activity().get(COMMAND).lockWait().active() == 1
                        && server.metricsSnapshot().activity().get(TICK).lockWait().active() == 1);
                var stalled = server.metricsSnapshot();
                assertTrue(stalled.activity().get(CHECKPOINT).work().oldestActiveNanos() > 0);
                assertTrue(stalled.activity().get(COMMAND).lockWait().oldestActiveNanos() > 0);
                assertEquals(0, stalled.activity().get(COMMAND).work().active());
                assertEquals(0, stalled.backlog().oldestPendingNanos());
                long completedTicks = stalled.activity().get(TICK).work().completed();
                save.release.countDown();
                task.get(5, TimeUnit.SECONDS);
                until(() -> {
                    var activity = server.metricsSnapshot().activity();
                    return activity.get(COMMAND).work().completed() == 1
                            && activity.get(TICK).work().completed() > completedTicks;
                });
                assertTrue(server.metricsSnapshot().activity().get(TICK).work().totalNanos() > 0);
            } finally {
                writer.release.countDown();
                save.release.countDown();
            }
        }
        until(() -> server.metricsSnapshot().reservedSessions() == 0);
        server.close();
        assertEquals(2, server.metricsSnapshot().activity().get(CHECKPOINT).work().completed());
    }

    @Test void failedFlushDoesNotCountAsDelivered() throws Exception {
        var metrics = new ServerMetrics();
        var stream = metrics.new Output(new ByteArrayOutputStream() {
            @Override public void flush() throws IOException { throw new IOException("test"); }
        });
        stream.family = CITY_STATE;
        var out = new DataOutputStream(stream);
        out.writeByte(Protocol.CITY_STATE);
        out.write(new byte[4096]);
        assertThrows(IOException.class, out::flush);
        stream.fail();
        assertEquals(new Traffic(0, 0, 1, 4097), metrics.snapshot().sent().get(CITY_STATE));
    }

    @Test void failedCheckpointClearsActiveTimer() throws Exception {
        start(new MultiplayerServer.Streams() {
            public OutputStream checkpoint(Path path) throws IOException { throw new IOException("test"); }
        });
        assertThrows(IOException.class, server::close);
        var m = server.metricsSnapshot();
        var work = m.activity().get(CHECKPOINT).work();
        assertEquals(1, work.failures());
        assertEquals(0, work.active());
        assertEquals(0, work.oldestActiveNanos());
        assertTrue(work.totalNanos() > 0);
        assertTrue(m.gcCollections() >= 0 && m.gcMillis() >= 0);
    }
    // Fill the actual TLS send buffer while the test clients stop reading.
    // The worker must escape via socket closure, even while the world lock is held.
    static class StalledSnapshots implements MultiplayerServer.Streams {
        final CountDownLatch entered = new CountDownLatch(4), exited = new CountDownLatch(4);
        final java.util.Set<Thread> writers = ConcurrentHashMap.newKeySet();
        volatile long deadline = 8_000;
        volatile boolean stall = true;

        @Override public long admissionTimeoutMillis() { return deadline; }

        @Override public OutputStream socket(Socket socket) throws IOException {
            if (!stall) return socket.getOutputStream();
            socket.setSendBufferSize(16_384);
            return new FilterOutputStream(socket.getOutputStream()) {
                int flushes;
                @Override public void write(byte[] bytes, int off, int len) throws IOException {
                    out.write(bytes, off, len);
                }
                @Override public void flush() throws IOException {
                    if (++flushes == 2) {
                        writers.add(Thread.currentThread());
                        entered.countDown();
                        var padding = new byte[16_384];
                        try {
                            while (true) out.write(padding);
                        } finally {
                            exited.countDown();
                        }
                    }
                    super.flush();
                }
            };
        }
    }

    void stallFour(StalledSnapshots streams, java.util.List<Socket> clients) throws Exception {
        start(streams);
        for (int i = 0; i < 4; i++) {
            var socket = SecureTransport.connect("127.0.0.1", server.port(), tls.fingerprint());
            clients.add(socket);
            var in = AdmissionTest.request(socket, 30, "slow" + i);
            assertEquals(30, in.readInt());
            assertTrue(in.readBoolean());
            in.readUTF();
        }
        assertTrue(streams.entered.await(5, TimeUnit.SECONDS));
        assertEquals(4, server.metricsSnapshot().reservedSessions());
        assertEquals(0, server.metricsSnapshot().activeSessions());
    }

    @Test void snapshotDeadlineInterruptsBlockedTlsWritesAndSpareSessionsSurvive() throws Exception {
        var streams = new StalledSnapshots();
        var clients = new java.util.ArrayList<Socket>();
        try {
            stallFour(streams, clients);
            synchronized (server) {
                assertTrue(streams.exited.await(12, TimeUnit.SECONDS));
            }
            until(() -> server.metricsSnapshot().reservedSessions() == 0);
            streams.stall = false;
            streams.deadline = 2_000;
            try (var client = new MultiplayerClient("127.0.0.1", server.port(), "slow0",
                    "test-password".toCharArray(), false, tls.fingerprint())) {
                AdmissionStage.await(server, 1);
                Thread.sleep(streams.deadline + 250);
                assertTrue(client.connected());
                assertEquals(1, server.metricsSnapshot().activeSessions());
            }
        } finally {
            for (var socket : clients) socket.close();
        }
    }

    @Test void shutdownClosesAllPendingTlsWritesBeforeDeadline() throws Exception {
        var streams = new StalledSnapshots();
        streams.deadline = 120_000;
        var clients = new java.util.ArrayList<Socket>();
        try {
            stallFour(streams, clients);
            server.close();
            assertTrue(streams.exited.await(5, TimeUnit.SECONDS));
            until(() -> streams.writers.stream().noneMatch(Thread::isAlive));
            assertEquals(0, server.metricsSnapshot().reservedSessions());
        } finally {
            for (var socket : clients) socket.close();
        }
    }

    @Test void delayedWriterRecoversToNewestPose() throws Exception {
        var gate = new Gate();
        var armed = new java.util.concurrent.atomic.AtomicBoolean();
        start(new MultiplayerServer.Streams() {
            boolean first = true;
            public synchronized OutputStream socket(Socket socket) throws IOException {
                if (!first) return socket.getOutputStream();
                first = false;
                return new FilterOutputStream(socket.getOutputStream()) {
                    @Override public void write(byte[] bytes, int off, int len) throws IOException {
                        out.write(bytes, off, len);
                    }
                    @Override public void flush() throws IOException {
                        if (armed.compareAndSet(true, false)) gate.block();
                        out.flush();
                    }
                };
            }
        });
        try (var delayed = new MultiplayerClient("127.0.0.1", server.port(), "delayed",
                     "test-password".toCharArray(), true, tls.fingerprint());
             var sender = new MultiplayerClient("127.0.0.1", server.port(), "sender",
                     "test-password".toCharArray(), true, tls.fingerprint())) {
            until(() -> server.metricsSnapshot().activeSessions() == 2);
            armed.set(true);
            delayed.swap(0, 1);
            try {
                assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
                var p = sender.spawn;
                for (int i = 0; i < 60; i++)
                    sender.move(new Protocol.Pose(p.id(), p.x(), p.y(), p.z(), i, 0));
                until(() -> server.metricsSnapshot().backlog().coalesced() >= 59
                        && server.metricsSnapshot().received().get(MOVE).messages() == 60);
                gate.release.countDown();
                until(() -> {
                    delayed.poll();
                    var latest = delayed.players.get(p.id());
                    return latest != null && latest.yaw() == 59;
                });
                assertEquals(2, server.metricsSnapshot().activeSessions());
            } finally {
                gate.release.countDown();
            }
        }
    }

    @Test void pausedReaderExpiresWithoutBlockingHealthyReceipts() throws Exception {
        var probe = new DeliveryTrial.Probe() {
            int connections;
            volatile boolean fill, filled;
            @Override public synchronized OutputStream socket(Socket socket) throws IOException {
                if (++connections != 3) return socket.getOutputStream();
                socket.setSendBufferSize(2048);
                return new FilterOutputStream(socket.getOutputStream()) {
                    @Override public void write(byte[] bytes, int off, int len) throws IOException {
                        out.write(bytes, off, len);
                    }
                    @Override public void flush() throws IOException {
                        out.flush();
                        // Socket buffer sizes are hints. On platforms with larger windows,
                        // fill only this reader's stream with valid inventory frames.
                        if (fill && !filled) {
                            filled = true;
                            var bytes = new ByteArrayOutputStream();
                            var data = new DataOutputStream(bytes);
                            while (bytes.size() < 16384) {
                                data.writeByte(Protocol.INVENTORY);
                                new Inventory().write(data);
                                data.writeByte(20);
                            }
                            var frames = bytes.toByteArray();
                            for (int i = 0; i < 512; i++) out.write(frames);
                            out.flush();
                        }
                    }
                };
            }
        };
        start(probe);
        try (var a = new DeliveryTrial.Reader(this, 0, 25, probe);
             var b = new DeliveryTrial.Reader(this, 1, 25, probe);
             var paused = new DeliveryTrial.Reader(this, 2, 0, probe)) {
            long oldest = 0;
            for (int i = 0; i < 125; i++) {
                a.send(0, i);
                b.send(1, i);
                Thread.sleep(40);
                var backlog = server.metricsSnapshot().backlog();
                oldest = Math.max(oldest, backlog.oldestPendingNanos());
                if (i == 30 && backlog.oldestPendingNanos() < 300_000_000L) probe.fill = true;
                assertTrue(backlog.peakPeerBytes() <= Outbox.MAX_BYTES);
            }
            a.reader.get(5, TimeUnit.SECONDS);
            b.reader.get(5, TimeUnit.SECONDS);
            assertEquals(java.util.List.of(paused.pose.id()), a.leaves);
            assertEquals(java.util.List.of(paused.pose.id()), b.leaves);
            assertTrue(oldest >= Outbox.MAX_AGE - 200_000_000L);
            until(() -> server.metricsSnapshot().reservedSessions() == 2 && server.writerCount() == 2);
            var m = server.metricsSnapshot();
            assertEquals(1, m.rejected().get(Rejection.OUTPUT_QUEUE));
            assertEquals(MultiplayerServer.TransportFailure.OUTPUT_QUEUE, server.transportFailure());
            assertEquals(50, m.sent().get(EDIT_RESULT).messages());
            assertEquals(2, m.sent().get(LEAVE).messages());
            System.out.printf("Paused extraFrames=%s oldest=%dms edit99us=%d %s%n", probe.filled, oldest / 1_000_000, probe.edit.p99us(), m.backlog());
            try (var replacement = new MultiplayerClient("127.0.0.1", server.port(), "tester2",
                    "test-password".toCharArray(), false, tls.fingerprint())) {
                until(() -> server.metricsSnapshot().activeSessions() == 3);
            }
        }
        until(() -> server.metricsSnapshot().reservedSessions() == 0 && server.writerCount() == 0);
    }
}
