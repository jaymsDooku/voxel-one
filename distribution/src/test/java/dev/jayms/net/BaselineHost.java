package dev.jayms.net;

import com.sun.management.OperatingSystemMXBean;
import dev.jayms.net.ServerMetrics.*;
import dev.jayms.net.city.GameConfig;
import dev.jayms.net.mobile.Json;
import dev.jayms.net.mobile.MobileGateway;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;

/** One isolated server process per trial. Control messages only travel down inherited pipes. */
public final class BaselineHost {
    static final int HEIGHT = 84, SEED = 42;
    static final String HOST = "127.0.0.1";
    static final OperatingSystemMXBean OS = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);

    static int x(int i) { return 12 * ((i / 4) % 4); }
    static int z(int i) { return 12 * (i / 16); }

    static List<Protocol.Edit> fixture(boolean old) {
        return fixture(old, 32);
    }

    static List<Protocol.Edit> fixture(boolean old, int players) {
        var cells = new ArrayList<Protocol.Edit>();
        for (int i = 0; i < players; i += 4)
            for (int j = 0; j < 12; j++)
                for (int y = HEIGHT - 1; y <= HEIGHT; y++)
                    cells.add(new Protocol.Edit(x(i) + j % 6, y, z(i) + j / 6, Blocks.STONE));
        if (old) for (int j = 0; j < 10000; j++)
            cells.add(new Protocol.Edit(5000 + j % 100, HEIGHT, 5000 + j / 100, Blocks.STONE));
        return cells;
    }

    static void seed(Path save, boolean old) throws IOException {
        seed(save, old, fixture(old));
    }

    static void seed(Path save, boolean old, List<Protocol.Edit> cells) throws IOException {
        try (var out = new DataOutputStream(Files.newOutputStream(save, StandardOpenOption.CREATE_NEW))) {
            out.writeInt(Protocol.MAGIC);
            out.writeInt(old ? -7 : -8);
            out.writeLong(SEED);
            out.writeInt(Terrain.CURRENT_VERSION);
            new ModelLibrary().write(out);
            out.writeInt(cells.size());
            for (var e : cells) e.write(out);
            out.writeInt(0);
            out.writeInt(0);
        }
    }

    static void verify(Path save, boolean old) throws IOException {
        try (var in = new DataInputStream(Files.newInputStream(save))) {
            if (in.readInt() != Protocol.MAGIC || in.readInt() != -8 || in.readLong() != SEED
                    || in.readInt() != Terrain.CURRENT_VERSION) throw new IOException("Bad migrated header");
            ModelLibrary.read(in);
            int count = in.readInt();
            if (old) {
                var remaining = new HashSet<>(fixture(true));
                if (count != remaining.size()) throw new IOException("Unexpected old-world edit count");
                for (int i = 0; i < count; i++) remaining.remove(Protocol.Edit.read(in));
                if (!remaining.isEmpty()) throw new IOException("Missing migrated edits");
            }
        }
    }

    static long bytes(Snapshot s) {
        return s.sent().values().stream().mapToLong(Traffic::bytes).sum();
    }

    static void measure(MultiplayerServer server, BufferedReader control, Path save, boolean old) throws Exception {
        var result = new TreeMap<String,Object>();
        var ticks = new ArrayList<Long>();
        long heap = 0, pending = 0;
        var before = server.metricsSnapshot();
        long start = System.nanoTime(), cpu = OS.getProcessCpuTime();
        var last = before.activity().get(Operation.TICK).work();
        System.out.println("GO");
        boolean saved = false;
        while (!control.ready()) {
            // A disconnected controller may leave ready() false at EOF.
            if (System.nanoTime() - start > 60_000_000_000L) throw new IOException("Trial timed out");
            if (!saved && System.nanoTime() - start > 5_000_000_000L) {
                server.persist();
                saved = true;
            }
            var snapshot = server.metricsSnapshot();
            if (snapshot.activeSessions() != before.activeSessions()) throw new IOException("Session lost");
            var tick = snapshot.activity().get(Operation.TICK).work();
            // A snapshot gap spanning multiple ticks cannot give individual durations.
            if (tick.completed() == last.completed() + 1) ticks.add(tick.totalNanos() - last.totalNanos());
            last = tick;
            heap = Math.max(heap, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
            pending = Math.max(pending, snapshot.backlog().oldestPendingNanos());
            Thread.sleep(10);
        }
        if (!"STOP".equals(control.readLine()) || !saved) throw new IOException("Interrupted trial");
        var after = server.metricsSnapshot();
        long elapsed = System.nanoTime() - start;
        result.put("cpuCores", (OS.getProcessCpuTime() - cpu) / (double) elapsed);
        result.put("seconds", elapsed / 1e9);
        result.put("sessions", after.activeSessions());
        result.put("heapPeakMiB", heap / 1048576.);
        result.put("pendingMaxMs", pending / 1e6);
        result.put("gcCount", after.gcCollections() - before.gcCollections());
        result.put("gcMs", after.gcMillis() - before.gcMillis());
        result.put("bytes", bytes(after) - bytes(before));
        result.put("moveBytes", after.sent().get(Family.MOVE).bytes() - before.sent().get(Family.MOVE).bytes());
        for (var family : List.of(Family.MOVE, Family.BLOCK))
            result.put(family.name(), after.received().get(family).messages() - before.received().get(family).messages());
        after.rejected().forEach((k,v) -> { if (v != 0) result.put(k.name(), v); });
        for (var op : Operation.values()) {
            var a = before.activity().get(op);
            var b = after.activity().get(op);
            result.put(op + "Count", b.work().completed() - a.work().completed());
            result.put(op + "WorkMs", (b.work().totalNanos() - a.work().totalNanos()) / 1e6);
            result.put(op + "WaitMs", (b.lockWait().totalNanos() - a.lockWait().totalNanos()) / 1e6);
            if (b.work().failures() != a.work().failures()) throw new IOException("Failed " + op);
        }
        Baseline.stats(result, "tick", ticks);
        verify(save, old);
        result.put("saveBytes", Files.size(save));
        System.out.println(Json.write(result));
    }

    public static void main(String[] args) throws Exception {
        boolean old = args[0].equals("old");
        Path root = Files.createTempDirectory("baseline-");
        try {
            Path save = root.resolve("world.dat");
            seed(save, old);
            var tls = SecureTransport.server(root.resolve("tls"));
            try (var server = new MultiplayerServer(HOST, 0, save, new AccountStore(null),
                    tls.context(), SEED, GameConfig.sandbox())) {
                var thread = new Thread(() -> {
                    try { server.run(); } catch (IOException e) { throw new UncheckedIOException(e); }
                });
                thread.setDaemon(true);
                thread.start();
                var target = new MobileGateway.Target(HOST, server.port(), tls.fingerprint());
                try (var gateway = args[0].equals("gateway") ? new MobileGateway(0, target, target) : null) {
                    if (gateway != null) gateway.start();
                    System.out.println("READY " + server.port() + " " + tls.fingerprint()
                            + " " + (gateway == null ? 0 : gateway.port()));
                    var input = new BufferedReader(new InputStreamReader(System.in));
                    if ("START".equals(input.readLine())) {
                        measure(server, input, save, old);
                        input.readLine();
                    }
                }
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (var p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }
}
