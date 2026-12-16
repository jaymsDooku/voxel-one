package dev.jayms.net;

import dev.jayms.net.city.*;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static dev.jayms.net.AdmissionStage.check;
import static dev.jayms.net.BaselineHost.*;
import static dev.jayms.net.MixedTrial.until;
import static java.lang.System.*;

/** One disposable world/JVM. Reuse the NET-19 client oracle and paced admissions,
 * with groups of four so every tier has identical neighbor counts. */
public final class CeilingTrial extends ScaleTrial {
    static final int WARMUP = 12;
    final int seconds;
    final SessionProfile profile;
    final CeilingProfile probes = new CeilingProfile();
    final int[] previous;
    final long[][] offered;
    final List<Long> acknowledgements=new ArrayList<>();
    Instant begin;
    long idleCheckpoint;

    final MixedReceipt[] edits = new MixedReceipt[8];

    CeilingTrial(int n,int hz,int seconds) {
        super(0,n,4,hz,false);
        check(seconds==15 || seconds==60,"duration");
        this.seconds=seconds;
        check(hz==8 || hz==20,"cadence");
        profile = switch(n) {
            case 64,256 -> SessionProfile.MIXED256;
            case 512 -> SessionProfile.TRIAL512;
            case 1000 -> SessionProfile.TRIAL1000;
            default -> throw new IllegalArgumentException();
        };
        previous = new int[n];
        offered = new long[n][(seconds+WARMUP)*HZ+1];
    }

    @Override void join(int i,long start) throws Exception {
        long entered=nanoTime();
        var c = clients[i] = new MultiplayerClient(HOST,relay.ports[i%128],name(i),
                password.toCharArray(),true,pin,15000,profile);
        check(c.seed==seed && c.username.equals(name(i)) && c.sessionLimit==profile.capacity
                && c.serverProtocol==profile.version,"profile");
        cells[i]=-1;
        for (var e:c.initialEdits) cell(i,e);
        c.move(pose(i,c.id,0));
        long deadline=nanoTime()+10*SECOND;
        do {
            poll(i);
            Thread.sleep(5);
            check(nanoTime()<deadline,"spawn");
        } while (!c.covers(base(i),100) || cells[i]!=Blocks.STONE);
        interactive[i]=nanoTime()-entered;
    }

    @Override void reportAdmission(long start) {
        record("ready",Map.of("players",N,"hz",HZ,"ms",(nanoTime()-start)/MS,
                "idleCheckpointNs",idleCheckpoint,"joinNs",Arrays.stream(interactive).boxed().toList(),
                "version",profile.version,"seed",seed,"cpus",Runtime.getRuntime().availableProcessors()));
        for (int i=0;i<N;i++) {
            int receiver=i, source=clients[neighbor(i)].id;
            wire.set(i,Integer.MIN_VALUE);
            clients[i].probe=(tag,p) -> {
                if (tag==Protocol.MOVE && p.id()==source) wire.set(receiver,(int)p.yaw());
            };
        }
    }

    record Mark(long time,long cpu,ServerMetrics.Snapshot metrics) {}
    Mark mark() { return new Mark(nanoTime(),OS.getProcessCpuTime(),server.metricsSnapshot()); }

    private void observe(int i,int seq,int[] updates,TrialStats.Histogram age,TrialStats.Histogram render) {
        int seen=wire.get(i);
        int peer=neighbor(i);
        var remote=clients[i].remotePlayers.get(clients[peer].id);
        check(remote!=null && seen>0 && seen<=seq,"missing neighbor");
        long now=nanoTime();
        age.add(now-offered[peer][seen]);
        // Interpolate source timestamps using the client's actual playback cursor.
        float cursor=remote.sample(now).yaw();
        int lower=(int)cursor;
        check(lower>0 && cursor<=seq,"missing playback");
        long sent=offered[peer][lower];
        if (cursor>lower) sent+=(long)((cursor-lower)*(offered[peer][lower+1]-sent));
        render.add(now-sent);
        if (seen>previous[i]) updates[i]++;
        previous[i]=seen;
    }

    @Override void edit(int i,MixedReceipt receipt,int seq) {
        if (receipt.pending() && receipt.accepted==0 &&
                !clients[i].pending(new Protocol.Edit(base(i),HEIGHT,100,0)))
            acknowledgements.add(nanoTime()-receipt.sent);
        super.edit(i,receipt,seq);
    }

    private Mark second(int sec,Mark start) {
        var lag = new TrialStats.Histogram();
        var render = new TrialStats.Histogram();
        var age = new TrialStats.Histogram();
        int[] updates = new int[N];
        for (int tick=sec*HZ;tick<(sec+1)*HZ;tick++) {
            for (int stripe=0;stripe<16;stripe++) {
                long due=from+tick*SECOND/HZ+stripe*SECOND/(16*HZ);
                until(due);
                for (int i=stripe;i<N;i+=16) {
                    poll(i);
                    var c=clients[i];
                    lag.add(Math.max(0,nanoTime()-due));
                    int seq=tick+WARMUP*HZ+1;
                    offered[i][seq]=nanoTime();
                    check(c.offerMove(pose(i,c.id,seq)),"offer");
                    if (sec<0) continue;
                    observe(i,seq,updates,age,render);
                    if (i%GROUP==0 && i<GROUP*edits.length) edit(i,edits[i/GROUP],seq);
                }
            }
        }
        until(from+(sec+1)*SECOND);
        active();
        var end=mark();
        var a=start.metrics;
        var b=end.metrics;
        var data=new TreeMap<String,Object>(probes.take());
        data.put("second",sec);
        data.put("wallNs",end.time-start.time);
        data.put("cpuNs",end.cpu-start.cpu);
        data.put("gcMs",b.gcMillis()-a.gcMillis());
        data.put("threads",ManagementFactory.getThreadMXBean().getThreadCount());
        data.put("heap",ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
        data.put("dispatch",lag.report());
        data.put("age",age.report());
        data.put("render",render.report());
        data.put("ackNs",List.copyOf(acknowledgements));
        acknowledgements.clear();
        data.put("updates",Arrays.stream(updates).boxed().toList());
        data.put("received",b.received().get(ServerMetrics.Family.MOVE).messages()
                -a.received().get(ServerMetrics.Family.MOVE).messages());
        data.put("flushed",b.sent().get(ServerMetrics.Family.MOVE).messages()
                -a.sent().get(ServerMetrics.Family.MOVE).messages());
        data.put("network",meter.read());
        data.put("receipts",Arrays.stream(edits).map(e -> e.completed).toList());
        var storage=ServerMetrics.Operation.CHECKPOINT;
        var capture=ServerMetrics.Operation.CAPTURE;
        data.put("captureNs",b.activity().get(capture).work().totalNanos()
                -a.activity().get(capture).work().totalNanos());
        data.put("saves",b.activity().get(storage).work().completed()
                -a.activity().get(storage).work().completed());
        check(b.activity().get(storage).work().failures()==0,"storage failure");
        data.put("storageNs",b.activity().get(storage).work().totalNanos()
                -a.activity().get(storage).work().totalNanos());
        record("sample",data);
        return end;
    }

    private void measure() throws Exception {
        from=nanoTime()+WARMUP*SECOND;
        to=from+seconds*SECOND;
        for (int i=0;i<edits.length;i++)
            edits[i]=new MixedReceipt(from+(125+i*25)*MS,seconds==15 ? 11 : 55);
        var saved=new FutureTask<Long>(() -> {
            long before=nanoTime();
            server.persist();
            return nanoTime()-before;
        });
        probes.take();
        meter.read();
        Mark mark=mark();
        for (int sec=-WARMUP;sec<seconds;sec++) {
            if (sec==0) begin=Instant.now();
            if (sec==seconds/2) new Thread(saved,"checkpoint").start();
            mark=second(sec,mark);
        }
        for (var e:edits) check(e.done(),"unfinished");
        verify(true);
        active();
        record("verified",Map.of("players",N,"edits",latency,"checkpointNs",saved.get(10,TimeUnit.SECONDS)));
    }

    private void runProfile() throws Exception {
        try (var recording=CeilingProfile.start()) {
            begin=Instant.now();
            try {
                admit();
                begin=Instant.now();
                measure();
            } catch (Throwable failure) {
                var metrics=server.metricsSnapshot();
                record("failure",Map.of("players",metrics.activeSessions(),
                        "received",metrics.received().get(ServerMetrics.Family.MOVE).messages(),
                        "rejected",metrics.rejected(),"network",meter.read(),"owner",probes.take()));
                throw failure;
            } finally {
                record("profile",CeilingProfile.samples(recording,begin));
            }
        }
    }

    private void execute() throws Exception {
        var tls=SecureTransport.server(root.resolve("tls"));
        pin=tls.fingerprint();
        try (var host=server=new MultiplayerServer(HOST,0,root.resolve("world.dat"),new AccountStore(null),
                tls.context(),seed,GameConfig.sandbox(),ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,
                probes,profile,Subscriptions.Mode.FILTER);
             var network=relay=new TrialRelay(host.port(),128,128)) {
            network.meter=meter;
            host.applyCityEdits(fixture());
            long start=nanoTime();
            host.persist();
            idleCheckpoint=nanoTime()-start;
            AdmissionStage.background(() -> {
                try { host.run(); } catch (IOException e) { throw new UncheckedIOException(e); }
            });
            runProfile();
            for (var c:clients) c.close();
        }
        record("stopped",Map.of("sessions",server.metricsSnapshot().reservedSessions()));
    }

    public static void main(String[] args) throws Exception {
        setOut(err);
        new CeilingTrial(Integer.parseInt(args[0]),Integer.parseInt(args[1]),Integer.parseInt(args[2])).execute();
    }
}
