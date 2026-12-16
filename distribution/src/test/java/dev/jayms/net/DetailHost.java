package dev.jayms.net;

import dev.jayms.net.city.*;
import dev.jayms.net.mobile.Json;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static dev.jayms.net.BaselineHost.*;
import static dev.jayms.net.ServerMetrics.Family.*;

/** Only the isolated detail trial installs these counters. One writer per recipient. */
final class DetailHost implements MultiplayerServer.Streams {
    private static class Bytes {
        volatile long near, far, ordered, self, corrections, respawn;
        List<Long> report() { return List.of(near,far,ordered,self,corrections,respawn); }
    }
    private static class Phase {
        final Bytes[] recipients = new Bytes[129];
        volatile long views, near, far, overflow;
        Phase() { Arrays.setAll(recipients,i -> new Bytes()); }
    }
    private volatile Phase phase = new Phase();

    public void flushed(int id, Outbox.Frame frame) {
        var b=phase.recipients[id];
        int length=frame.bytes().length;
        if (frame.family()==MOVE) {
            if (id==frame.entity()) b.self+=length;
            else if (!frame.replaceable()) b.ordered+=length;
            else if (frame.distant()) b.far+=length;
            else b.near+=length;
        } else if (frame.family()==EDIT_RESULT) b.corrections+=length;
        else if (frame.family()==RESPAWN) b.respawn+=length;
    }

    public void visibility(int near,int far) {
        var p=phase;
        p.views++;
        p.near+=near;
        p.far+=far;
        p.overflow+=Math.max(0,near-DetailBudget.NEAR);
    }

    void report(MultiplayerServer server, SustainedHost monitor, PrintStream out) {
        var result=monitor.report();
        server.inspect(() -> {
            result.put("visibility",List.of(phase.views,phase.near,phase.far,phase.overflow));
            return null;
        });
        var rows=new TreeMap<Integer,List<Long>>();
        for (int i=1;i<=128;i++) rows.put(i,phase.recipients[i].report());
        result.put("delivered",rows);
        out.println(Json.write(result));
    }

    public static void main(String[] args) throws Exception {
        var out=System.out;
        System.setOut(System.err);
        var save=Path.of("world.dat");
        seed(save,false,DetailTrial.fixture());
        var tls=SecureTransport.server(Path.of("tls"));
        var probe=new DetailHost();
        var accounts=new AccountStore(Path.of("accounts.dat").toAbsolutePath());
        try (var server=new MultiplayerServer(HOST,0,save,accounts,tls.context(),SEED,
                GameConfig.sandbox(),ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,
                probe,SessionProfile.DETAIL,Subscriptions.Mode.FILTER)) {
            AdmissionStage.background(() -> {
                try { server.run(); } catch (IOException e) { throw new UncheckedIOException(e); }
            });
            var commands=new LinkedBlockingQueue<String>();
            AdmissionStage.background(() -> {
                try (var in=new BufferedReader(new InputStreamReader(System.in))) {
                    for (String line;(line=in.readLine())!=null;) commands.add(line);
                } catch (IOException ignored) {
                } finally { commands.add("stop"); }
            });
            var monitor=new SustainedHost(server);
            out.println(server.port()+" "+tls.fingerprint());
            long saveAt=Long.MAX_VALUE;
            while (true) {
                String command=commands.poll(20,TimeUnit.MILLISECONDS);
                monitor.sample();
                if (System.nanoTime()>=saveAt) {
                    server.persist();
                    saveAt=Long.MAX_VALUE;
                }
                if (command==null) continue;
                switch (command) {
                    case "stop" -> { return; }
                    case "measure" -> {
                        monitor=server.inspect(() -> {
                            probe.phase=new Phase();
                            return new SustainedHost(server);
                        });
                        saveAt=System.nanoTime()+2_000_000_000L;
                        out.println("ok");
                    }
                    case "sample" -> probe.report(server,monitor,out);
                    default -> throw new IllegalArgumentException();
                }
            }
        }
    }
}
