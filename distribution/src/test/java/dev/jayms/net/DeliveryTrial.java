package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.city.CityFrame;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.net.Socket;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

/** Explicitly selected loopback experiment. No external server or credentials. */
class DeliveryTrial extends ServerMetricsTest {
    static class Histogram {
        final int[] bins = new int[100_001]; // 10 us, overflow at one second
        int n;
        synchronized void add(long nanos) {
            bins[(int)Math.min(100_000, (nanos + 9999) / 10000)]++;
            n++;
        }
        synchronized int p99us() {
            int rank = (99 * n + 99) / 100;
            for (int i = 0; i < bins.length; i++) if ((rank -= bins[i]) <= 0) return i * 10;
            throw new AssertionError();
        }
    }

    static class Probe implements MultiplayerServer.Streams {
        final Histogram queue = new Histogram(), pending = new Histogram(), edit = new Histogram();
        long start = Long.MAX_VALUE;
        int flushes;
        public synchronized void delivered(int id, long queued, long started, long flushed, boolean last) {
            if (queued < start) return;
            queue.add(started - queued);
            pending.add(flushed - queued);
            if (last) flushes++;
        }
    }

    static class Reader implements AutoCloseable {
        final Socket socket;
        final DataInputStream in;
        final DataOutputStream out;
        final Protocol.Pose pose;
        final BlockingQueue<Long> requests = new LinkedBlockingQueue<>();
        final List<Integer> leaves = new ArrayList<>();
        final FutureTask<Void> reader;

        Reader(ServerMetricsTest fixture, int index, int count, Probe probe) throws Exception {
            socket = SecureTransport.connect("127.0.0.1", fixture.server.port(), fixture.tls.fingerprint());
            if (count == 0) socket.setReceiveBufferSize(2048);
            socket.setSoTimeout(10000);
            in = AdmissionTest.request(socket, Protocol.VERSION, "tester" + index);
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            assertEquals(Protocol.VERSION, in.readInt());
            assertTrue(in.readBoolean());
            in.readUTF();
            in.readInt();
            pose = Protocol.Pose.read(in);
            in.readUTF();
            in.readLong();
            in.readInt();
            ModelLibrary.read(in);
            inventory();
            for (int i = in.readInt(); i > 0; i--) Protocol.Edit.read(in);
            for (int i = in.readInt(); i > 0; i--) join();
            for (int i = in.readInt(); i > 0; i--) ItemDrop.read(in);
            CityFrame.read(in);
            out.writeByte(Protocol.READY);
            out.flush();
            assertEquals(Protocol.READY, in.readUnsignedByte());
            reader = new FutureTask<>(() -> {
                int receipts = 0;
                while (receipts < count) {
                    switch (in.readUnsignedByte()) {
                        case Protocol.JOIN -> join();
                        case Protocol.MOVE -> Protocol.Pose.read(in);
                        case Protocol.INVENTORY -> inventory();
                        case Protocol.CITY_STATE -> CityFrame.read(in);
                        case Protocol.BLOCK -> Protocol.Edit.read(in);
                        case Protocol.DROP -> ItemDrop.read(in);
                        case Protocol.LEAVE -> leaves.add(in.readInt());
                        case Protocol.EDIT_RESULT -> {
                            assertEquals(++receipts, in.readInt());
                            boolean accepted = index == 0 && receipts == 1;
                            assertEquals(accepted, in.readBoolean());
                            var edit = Protocol.Edit.read(in);
                            var cell = Protocol.CellState.read(in);
                            assertEquals(target(accepted), edit);
                            assertEquals(edit.x(), cell.x());
                            assertEquals(edit.y(), cell.y());
                            assertEquals(edit.z(), cell.z());
                            assertTrue(cell.tree().leaves().isEmpty());
                            probe.edit.add(System.nanoTime() - requests.remove());
                        }
                        default -> fail("Unexpected tag");
                    }
                }
                return null;
            });
            new Thread(reader).start();
        }

        Protocol.Edit target(boolean dig) {
            return new Protocol.Edit((int) pose.x(), (int) pose.y() + (dig ? -1 : 12), (int) pose.z(), 0);
        }
        void inventory() throws IOException {
            Inventory.read(in, true);
            in.readUnsignedByte();
        }
        void join() throws IOException {
            Protocol.Pose.read(in);
            in.readUTF();
        }
        void send(int index, int round) throws IOException {
            for (int i = 0; i < 3; i++) {
                out.writeByte(Protocol.MOVE);
                pose.write(out);
            }
            if (round % 5 == 4) {
                requests.add(System.nanoTime());
                out.writeByte(Protocol.BLOCK);
                new Protocol.BlockRequest(round / 5 + 1, pose, target(index == 0 && round == 4)).write(out);
            }
            out.flush();
        }
        public void close() throws IOException { socket.close(); }
    }

    @RepeatedTest(3) void trial() throws Exception {
        var probe = new Probe();
        start(probe);
        List<Reader> peers = new ArrayList<>();
        try {
            for (int i = 0; i < 8; i++) peers.add(new Reader(this, i, 20, probe));
            Thread.sleep(150);
            synchronized (probe) { probe.start = System.nanoTime(); }
            for (int round = 0; round < 100; round++) {
                for (int i = 0; i < peers.size(); i++) peers.get(i).send(i, round);
                Thread.sleep(40);
            }
            for (var peer : peers) peer.reader.get(5, TimeUnit.SECONDS);
            var m = server.metricsSnapshot();
            assertEquals(2400, m.received().get(ServerMetrics.Family.MOVE).messages());
            assertEquals(160, m.received().get(ServerMetrics.Family.BLOCK).messages());
            assertEquals(159, m.rejected().get(ServerMetrics.Rejection.EDIT_DENIED));
            assertEquals(160, m.sent().get(ServerMetrics.Family.EDIT_RESULT).messages());
            System.out.println(m.backlog());
            synchronized (probe) {
                System.out.printf("Trial ms=%d events=%d flushes=%d queue99us=%d pending99us=%d edit99us=%d%n",
                        (System.nanoTime() - probe.start) / 1000000, probe.queue.n, probe.flushes,
                        probe.queue.p99us(), probe.pending.p99us(), probe.edit.p99us());
            }
        } finally {
            for (var peer : peers) peer.close();
        }
    }
}
