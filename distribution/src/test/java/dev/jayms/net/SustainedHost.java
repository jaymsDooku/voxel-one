package dev.jayms.net;

import dev.jayms.net.ServerMetrics.*;
import dev.jayms.net.city.*;
import dev.jayms.net.mobile.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

import static dev.jayms.net.BaselineHost.*;
import static java.lang.System.nanoTime;

/** Isolated staging server. A fresh process opens the same files under default policy. */
public final class SustainedHost {
    private static final PrintStream control = System.out;
    private final MultiplayerServer server;
    private final TrialStats.Histogram ticks = new TrialStats.Histogram();
    private final TrialStats process = new TrialStats();
    private final Snapshot first;
    private Timing previous;
    private long oldest, missed;
    private int low;

    SustainedHost(MultiplayerServer server) {
        this.server = server;
        first = server.metricsSnapshot();
        low = first.activeSessions();
        previous = first.activity().get(Operation.TICK).work();
        process.process();
    }

    Snapshot sample() {
        var s = server.metricsSnapshot();
        var t = s.activity().get(Operation.TICK).work();
        long delta = t.completed() - previous.completed();
        if (delta == 1) ticks.add(t.totalNanos() - previous.totalNanos());
        else {
            missed += delta;
            for (long i=0;i<delta;i++) ticks.add(10_001_000_000L);
        }
        previous = t;
        oldest = Math.max(oldest,s.backlog().oldestPendingNanos());
        low = Math.min(low,s.activeSessions());
        return s;
    }

    static long count(Snapshot s, Family family) { return s.received().get(family).messages(); }

    Map<String,Object> report() {
        var s = sample();
        var result = new TreeMap<String,Object>();
        result.put("server",process.process());
        result.put("active",s.activeSessions());
        result.put("minActive",low);
        result.put("reserved",s.reservedSessions());
        result.put("writers",server.writerCount());
        result.put("tickMs",ticks.report());
        result.put("missedTicks",missed);
        result.put("pendingPeakMs",oldest/1e6);
        oldest = 0;
        result.put("queuedBytes",s.backlog().outstandingBytes());
        result.put("peakPeerBytes",s.backlog().peakPeerBytes());
        result.put("flushes",s.backlog().writerFlushes()-first.backlog().writerFlushes());
        result.put("coalesced",s.backlog().coalesced()-first.backlog().coalesced());
        result.put("gc",s.gcCollections()-first.gcCollections());
        result.put("gcMs",s.gcMillis()-first.gcMillis());
        var sent = new TreeMap<String,Long>();
        var received = new TreeMap<String,Long>();
        for (var family : Family.values()) {
            long bytes = s.sent().get(family).bytes()-first.sent().get(family).bytes();
            if (bytes != 0) sent.put(family.name(),bytes);
            bytes = s.received().get(family).bytes()-first.received().get(family).bytes();
            if (bytes != 0) received.put(family.name(),bytes);
        }
        result.put("sentBytes",sent);
        result.put("receivedBytes",received);
        for (var family : List.of(Family.MOVE, Family.BLOCK))
            result.put(family.name(),count(s,family)-count(first,family));
        for (var op : Operation.values()) {
            var a = first.activity().get(op).work();
            var b = s.activity().get(op).work();
            if (a.failures() != b.failures()) throw new AssertionError(op);
            result.put(op.name(),b.completed()-a.completed());
            result.put(op+"WaitMs",(s.activity().get(op).lockWait().totalNanos()
                    -first.activity().get(op).lockWait().totalNanos())/1e6);
            result.put(op+"ms",(b.totalNanos()-a.totalNanos())/1e6);
        }
        var rejects = new TreeMap<String,Long>();
        s.rejected().forEach((key,n) -> {
            long delta = n-first.rejected().get(key);
            if (delta != 0) rejects.put(key.name(),delta);
        });
        result.put("rejects",rejects);
        return result;
    }

    static void serve(MultiplayerServer server, String pin, boolean staging) throws Exception {
        AdmissionStage.background(() -> {
            try { server.run(); } catch (IOException e) { throw new UncheckedIOException(e); }
        });
        var commands = new LinkedBlockingQueue<String>();
        AdmissionStage.background(() -> {
            try (var in = new BufferedReader(new InputStreamReader(System.in))) {
                for (String line; (line = in.readLine()) != null;) commands.add(line);
            } catch (IOException ignored) {
            } finally { commands.add("stop"); }
        });
        control.println(server.port()+" "+pin);
        String port = commands.take();
        if (port.equals("stop")) return;
        var target = new MobileGateway.Target(HOST,Integer.parseInt(port),pin);
        try (var gateway = staging ? new MobileGateway(0,target,target,SessionProfile.STAGING)
                : new MobileGateway(0,target,target)) {
            gateway.start();
            control.println(gateway.port());
            var monitor = new SustainedHost(server);
            long saveAt = Long.MAX_VALUE;
            for (;;) {
                String command = commands.poll(20,TimeUnit.MILLISECONDS);
                monitor.sample();
                if (nanoTime() >= saveAt) {
                    server.persist();
                    saveAt = Long.MAX_VALUE;
                }
                if (command == null) continue;
                switch (command) {
                    case "stop" -> { return; }
                    case "start", "measure" -> {
                        monitor = new SustainedHost(server);
                        if (command.equals("measure")) saveAt = nanoTime()+2_000_000_000L;
                        control.println("ok");
                    }
                    case "sample" -> control.println(Json.write(monitor.report()));
                    case "save" -> {
                        server.persist();
                        control.println(Files.size(Path.of("world.dat")));
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        System.setOut(System.err); // Reserve the reply pipe for control traffic.
        var save = Path.of("world.dat");
        boolean staging = args[0].equals("stage");
        if (staging) seed(save,false,fixture(false,68));
        else verify(save,false);
        var tls = SecureTransport.server(Path.of("tls"));
        var accounts = new AccountStore(Path.of("accounts.dat").toAbsolutePath());
        try (var server = staging ? new MultiplayerServer(HOST,0,save,accounts,tls.context(),SEED,
                GameConfig.sandbox(),ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,SessionProfile.STAGING)
                : new MultiplayerServer(HOST,0,save,accounts,tls.context(),SEED,GameConfig.sandbox())) {
            serve(server,tls.fingerprint(),staging);
        }
    }
}
