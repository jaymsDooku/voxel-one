package dev.jayms.net;

import dev.jayms.net.city.*;
import dev.jayms.net.mobile.Json;
import java.io.*;
import java.net.ServerSocket;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicIntegerArray;

import static dev.jayms.GameIdentity.SANDBOX;
import static dev.jayms.net.AdmissionStage.check;
import static dev.jayms.net.BaselineHost.*;
import static dev.jayms.net.MixedTrial.*;
import static java.lang.System.*;

/** One world in a disposable, packed test JVM. */
public class ScaleTrial {
    final int GROUP, HZ, N;
    static final long MS = 1_000_000, SECOND = 1000*MS;
    static final PrintStream evidence = out;
    static final long origin = nanoTime();
    static long epoch, steady, finish;
    static String phase;
    static WorldDirectory directory;
    WorldWorker worker;
    final long[] lookup = new long[250];
    final Meter meter = new Meter();

    static final class Meter implements TrialRelay.Meter {
        long up, down, lag;
        public synchronized void sent(boolean upstream, int bytes, long delay) {
            if (upstream) up+=bytes;
            else down+=bytes;
            lag=Math.max(lag,delay);
        }
        synchronized Map<String,Long> read() {
            var result=Map.of("up",up,"down",down,"lagUs",(lag+999)/1000);
            up=down=lag=0;
            return result;
        }
    }

    int base(int i) { return 100+96*(i/GROUP); }

    Protocol.Pose pose(int i,int id,int seq) {
        float dx=i%GROUP==0?1.1f:2.2f+.1f*(i%GROUP);
        return new Protocol.Pose(id,base(i)+.5f+dx,HEIGHT+.01f,
                100.5f+.24f*(float)Math.sin(seq*Math.PI/HZ),seq,0);
    }

    List<Protocol.Edit> fixture() {
        var edits=new ArrayList<Protocol.Edit>();
        for (int i=0;i<N;i+=GROUP) {
            for (int x=-3;x<=7;x++) for (int z=96;z<=104;z++)
                edits.add(new Protocol.Edit(base(i)+x,HEIGHT-1,z,Blocks.STONE));
            edits.add(new Protocol.Edit(base(i),HEIGHT,100,Blocks.STONE));
        }
        return edits;
    }

    final String password = UUID.randomUUID().toString();
    final MultiplayerClient[] clients;
    final int[] cells;
    final long[] attempts, interactive;
    final Path root = Path.of(".").toAbsolutePath();
    final String id;
    final boolean restore;
    final long seed;
    String pin;
    TrialRelay relay;
    MultiplayerServer server;

    ScaleTrial(int index) {
        this(index,250,5,8,phase.equals("restore"));
    }

    ScaleTrial(int index,int players,int group,int hz,boolean restore) {
        N=players;
        GROUP=group;
        HZ=hz;
        clients=new MultiplayerClient[N];
        cells=new int[N];
        attempts=new long[N];
        interactive=new long[N];
        wire=new AtomicIntegerArray(N);
        id="scale"+index;
        this.restore=restore;
        seed=SEED+index;
    }

    void record(String event, Map<String,?> data) {
        evidence.println(Json.write(Map.of("event",event,"utc",currentTimeMillis(),
                "mono",(nanoTime()-origin)/1_000_000,"id",id,"data",data)));
    }

    void cell(int i, Protocol.Edit edit) {
        if (edit.x()==base(i) && edit.y()==HEIGHT && edit.z()==100) cells[i]=edit.type();
    }

    void poll(int i) {
        var c = clients[i];
        c.poll(p -> {
            if (p.chunkX()==base(i)>>4 && p.chunkZ()==100>>4 && p.chunkY()==HEIGHT>>4) cells[i]=-1;
        }, e -> cell(i,e));
        check(c.connected(),"disconnect "+i);
    }

    String name(int i) { return id+"p"+i; }

    void join(int i, long start) throws Exception {
        attempts[i]=(nanoTime()-start)/MS;
        long began=nanoTime();
        String home=worker.readHome(name(i));
        check(restore ? id.equals(home) : home==null,"home");
        var entry=directory.lookup(SANDBOX,restore ? home : id);
        lookup[i]=(nanoTime()-began+999)/1000;
        int port=entry.port();
        var c = clients[i] = new MultiplayerClient(HOST,port,name(i),password.toCharArray(),
                false,pin,15000,SessionProfile.MIXED256,directory,SANDBOX);
        check(c.username.equals(name(i)) && c.seed==seed && c.serverProtocol==SessionProfile.MIXED256.version,"profile");
        cells[i]=-1;
        for (var e:c.initialEdits) cell(i,e);
        c.move(pose(i,c.id,0));
        long deadline=nanoTime()+10_000_000_000L;
        do {
            poll(i);
            Thread.sleep(5);
            check(nanoTime()<deadline,"spawn "+i);
        } while (!c.covers(base(i),100) || cells[i]!=(restore && i<8*GROUP?Blocks.AIR:Blocks.STONE));
        inventory(c.inventory,i,restore);
        interactive[i]=(nanoTime()-start)/1_000_000;
    }

    void admit() throws Exception {
        long start=nanoTime();
        var jobs=new ArrayList<Future<?>>();
        var pool=Executors.newFixedThreadPool(4);
        try {
            var random = new Random(seed);
            for (int i=0;i<N;i++) {
                int k=i;
                long due=start+(restore ? i*180_000_000L+random.nextInt(180_000_000) : 0);
                jobs.add(pool.submit(() -> { until(due); join(k,start); return null; }));
            }
            long keep=0;
            while (true) {
                int done=0;
                boolean send=nanoTime()>keep;
                if (send) keep=nanoTime()+1_000_000_000L;
                for (int i=0;i<N;i++) if (jobs.get(i).isDone()) {
                    jobs.get(i).get();
                    done++;
                    poll(i);
                    if (send) clients[i].move(pose(i,clients[i].id,0));
                }
                if (done==N) break;
                Thread.sleep(10);
            }
        } finally { pool.shutdownNow(); }
        active();
        verify(restore);
        reportAdmission(start);
    }

    void reportAdmission(long start) {
        record("interactive",Map.of("lookupUs",Arrays.stream(lookup).boxed().toList(),
                "network",meter.read(),"elapsedMs",(nanoTime()-start)/MS,"attempts",Arrays.stream(attempts).boxed().toList(),
                "names",Arrays.stream(clients).map(c -> c.username).toList(),
                "ready",Arrays.stream(interactive).boxed().toList(),"seed",seed,"players",N));
    }

    void active() {
        var metrics=server.metricsSnapshot();
        check(metrics.activeSessions()==N && metrics.reservedSessions()==N && server.writerCount()==N,"sessions");
        check(relay.failure==null && relay.readErrors==0 && relay.writeErrors==0,"network");
    }

    void inventory(Inventory inv, int i, boolean broken) {
        int expected=broken && i%GROUP==0 && i<8*GROUP ? 1 : 0;
        check(inv!=null && inv.countType(Blocks.STONE)==expected,"stone "+i);
        for (int j=0;j<Inventory.SIZE;j++)
            check(inv.count(j)==(j==0?expected:0),"inventory "+i);
    }

    void verify(boolean broken) {
        int type=broken?Blocks.AIR:Blocks.STONE;
        server.inspect(() -> {
            var items=(Map<?,?>)MixedHost.field(server,"inventories");
            var world=(WorldVoxels)MixedHost.field(server,"voxels");
            check(((Map<?,?>)MixedHost.field(server,"drops")).isEmpty(),"drops");
            for (int i=0;i<N;i++) {
                inventory((Inventory)items.get(name(i)),i,broken);
                check(world.type(base(i),HEIGHT,100)==(i<8*GROUP?type:Blocks.STONE),"world");
            }
            return null;
        });
        for (int i=0;i<N;i++) {
            poll(i);
            inventory(clients[i].inventory,i,broken);
            check(cells[i]==(i<8*GROUP?type:Blocks.STONE) && clients[i].drops.isEmpty(),"observer "+i);
        }
    }

    static class Histogram extends TreeMap<Long,Integer> {
        void add(long ns) { merge((ns+MS-1)/MS,1,Integer::sum); }
    }
    final Histogram latency=new Histogram(), dispatch=new Histogram();
    long from, to;

    void edit(int i, MixedReceipt receipt, int seq) {
        var c=clients[i];
        long now=nanoTime();
        if (receipt.pending()) {
            check(now-receipt.due()<=MixedReceipt.DEADLINE,"receipt");
            if (c.pending(new Protocol.Edit(base(i),HEIGHT,100,0))) return;
            check(c.lastEditAccepted(),"rejected");
            if (receipt.accepted==0) receipt.accepted=now;
            long elapsed=now-receipt.due();
            boolean counted=receipt.due()>=from && receipt.due()<to;
            if (receipt.observe(now,cells[i],c.inventory.countType(Blocks.STONE),c.drops.isEmpty()) && counted)
                latency.add(elapsed);
        }
        if (receipt.ready(now)) {
            receipt.dispatch(now);
            check(c.edit(new Protocol.Edit(base(i),HEIGHT,100,receipt.type()),pose(i,c.id,seq),0),"edit");
        }
    }

    final AtomicIntegerArray wire;

    int neighbor(int i) { return i/GROUP*GROUP+(i%GROUP+1)%GROUP; }

    long flushedMoves() {
        return server.metricsSnapshot().sent().get(ServerMetrics.Family.MOVE).messages();
    }

    // Prime each direction at its measured cadence up to the common boundary.
    // Negative sequence numbers distinguish warmup from measured movement.
    Map<String,Long> prime(long start) {
        long flushed=flushedMoves();
        for (int i=0;i<N;i++) {
            int index=i, source=clients[neighbor(i)].id;
            wire.set(i,Integer.MIN_VALUE);
            clients[i].probe=(type,p) -> {
                if (type==Protocol.MOVE && p.id()==source) wire.set(index,(int)p.yaw());
            };
        }
        int ticks=Math.toIntExact((start-nanoTime())*HZ/SECOND);
        check(ticks>=3*HZ,"short pre-roll");
        for (int tick=-ticks;tick<0;tick++) {
            for (int stripe=0;stripe<25;stripe++) {
                until(start+tick*SECOND/HZ+stripe*SECOND/(25*HZ));
                for (int i=stripe;i<N;i+=25) {
                    poll(i);
                    var c=clients[i];
                    check(c.offerMove(pose(i,c.id,tick)),"prime");
                }
            }
        }
        until(start);
        active();
        int oldest=0;
        for (int i=0;i<N;i++) {
            int value=wire.get(i);
            if (value>=0 || value< -3*HZ) stale(i,0,value,0);
            oldest=Math.min(oldest,value);
        }
        return Map.of("ticks",(long)ticks,"flushedMoves",flushedMoves()-flushed,
                "oldestWireTick",(long)oldest);
    }

    void stale(int i,int tick,float yaw,long lag) {
        int source=clients[neighbor(i)].id;
        var latest=clients[i].players.get(source);
        int received=wire.get(i);
        var owner=server.inspect(() -> {
            var players=(Map<?,?>)MixedHost.field(server,"peers");
            var peer=players.get(source);
            return peer==null ? Integer.MIN_VALUE : (int)((Protocol.Pose)MixedHost.field(peer,"pose")).yaw();
        });
        record("stale",Map.of("client",i,"tick",tick,"sampled",yaw,"wire",received,
                "polled",latest==null?Integer.MIN_VALUE:(int)latest.yaw(),"owner",owner,"flushedMoves",flushedMoves(),
                "relayLagNs",relay.maxLag,"dispatchLagNs",lag,"traffic",meter.read()));
        throw new AssertionError("stale "+i+" "+tick+" "+yaw+" "+relay.maxLag+" "+lag);
    }

    void play() {
        long utc=currentTimeMillis(), now=nanoTime();
        boolean preflight=phase.equals("preflight");
        // Prime for fourteen seconds plus the time to the next aligned boundary.
        utc+=14000;
        now+=14*SECOND;
        long end=preflight ? utc+30000 : phase.equals("victim") ? steady+10000 : finish;
        int windows=Math.toIntExact((end-utc)/10000);
        long begin=end-windows*10000L;
        check(windows>=1 && (preflight || begin<=(restore?finish-60000:epoch-30000)),"late");
        long start=now+(begin-utc)*MS;
        from=start+(epoch-begin)*MS;
        to=start+(steady-begin)*MS;
        int total=restore ? 0 : windows*10-3;
        var edits=new MixedReceipt[8];
        // Align each editor with its own poll but separate bursts across packed worlds.
        int firstMs=switch ((int)(seed-SEED)%3) {
            case 0 -> 125;
            case 1 -> 500;
            default -> 750;
        };
        for (int g=0;g<8;g++) edits[g]=new MixedReceipt(start+(firstMs+g*25)*MS,total);
        var primed=prime(start);
        meter.read();
        record("start",Map.of("windows",windows,"begin",begin,"hz",HZ,"prime",primed,"editOffsetMs",firstMs));
        float[] last=new float[N];
        for (int w=0;w<windows;w++) {
            long lag=0;
            int[] moved=new int[N], progress=new int[N];
            for (int tick=w*10*HZ;tick<(w+1)*10*HZ;tick++) {
                for (int stripe=0;stripe<25;stripe++) {
                    long due=start+tick*SECOND/HZ+stripe*SECOND/(25*HZ);
                    until(due);
                    for (int i=stripe;i<N;i+=25) {
                        poll(i);
                        var c=clients[i];
                        long delay=nanoTime()-due;
                        if (due>=from && due<to) dispatch.add(delay);
                        lag=Math.max(lag,delay);
                        check(c.offerMove(pose(i,c.id,tick+1)),"move");
                        moved[i]++;
                        if (i%GROUP==0 && i<8*GROUP) edit(i,edits[i/GROUP],tick+1);
                        int peer=neighbor(i);
                        var remote=c.remotePlayers.get(clients[peer].id);
                        if (tick>=2*HZ) {
                            check(remote!=null,"peer "+i);
                            float yaw=remote.sample(nanoTime()).yaw();
                            if (!(yaw<=tick+2 && yaw>=tick-3*HZ)) stale(i,tick,yaw,lag);
                            if (yaw>last[i]) progress[i]++;
                            last[i]=yaw;
                        }
                    }
                }
                if (tick%HZ==HZ-1) active();
            }
            until(start+(w+1)*10_000_000_000L);
            record("sample",Map.of("players",server.metricsSnapshot().activeSessions(),"errors",
                    relay.readErrors+relay.writeErrors,"lagMs",lag/1_000_000,
                    "minMovePoll",Arrays.stream(moved).min().orElseThrow(),
                    "minPeer",Arrays.stream(progress).min().orElseThrow(),
                    "network",meter.read(),
                    "receipts",Arrays.stream(edits).map(e -> e.completed).toList()));
        }
        for (var e:edits) check(e.done(),"unfinished");
        verify(true);
        active();
        record("verified",Map.of("inventories",N,"cells",8,"drops",0,
                "dispatch",dispatch,"edits",latency));
    }

    // MIXED readers can pause after eight unconsumed city updates. Do not
    // suspend polling on the first world while the other finishes login.
    void awaitAdmissions(CountDownLatch ready) throws InterruptedException {
        ready.countDown();
        long next=nanoTime();
        while (!ready.await(25,TimeUnit.MILLISECONDS)) {
            boolean send=nanoTime()>=next;
            if (send) next=nanoTime()+SECOND;
            for (int i=0;i<N;i++) {
                poll(i);
                var c=clients[i];
                if (send) check(c.offerMove(pose(i,c.id,0)),"waiting");
            }
        }
    }

    void run(CyclicBarrier barrier,CountDownLatch ready) throws Exception {
        long launched=nanoTime();
        var tls=SecureTransport.server(root.resolve("tls-"+id));
        pin=tls.fingerprint();
        int port;
        try (var sock=new ServerSocket(0,1,java.net.InetAddress.getByName(HOST))) { port=sock.getLocalPort(); }
        worker=new WorldWorker(new WorldDirectory.Entry(SANDBOX,id,HOST,port,pin,N),root,!restore);
        try (var host=server=MultiplayerServer.launch(worker,HOST,tls,restore?-1:seed,GameConfig.sandbox(),
                ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,SessionProfile.MIXED256,Subscriptions.Mode.FILTER,false);
             var network=relay=new TrialRelay(port,1,32)) {
            network.rotateLast=true;
            network.meter=meter;
            if (!restore) {
                host.applyCityEdits(fixture());
                host.persist();
            }
            record("launched",Map.of("us",(nanoTime()-launched)/1000,"fallback",restore?-1:seed));
            AdmissionStage.background(() -> {
                try { host.run(); } catch (IOException e) { throw new UncheckedIOException(e); }
            });
            barrier.await();
            admit();
            awaitAdmissions(ready);
            play();
            long before=nanoTime();
            host.persist();
            long us=(nanoTime()-before)/1000;
            active();
            record("checkpoint",Map.of("us",us,"sessions",N,"bytes",Files.size(worker.save())));
            if (phase.equals("victim")) {
                barrier.await();
                active();
                record("armed",Map.of("sessions",N));
                evidence.flush();
                for (;;) Thread.sleep(1000);
            }
            for (var c:clients) c.close();
            long deadline=nanoTime()+10*SECOND;
            while (host.metricsSnapshot().reservedSessions()!=0 || host.writerCount()!=0) {
                check(nanoTime()<deadline,"drain");
                Thread.sleep(10);
            }
        }
        record("stopped",Map.of("sessions",server.metricsSnapshot().reservedSessions()));
    }

    static void routes(List<ScaleTrial> worlds) {
        if (directory!=null) return;
        try {
            var rows=new ArrayList<String>();
            for (var w:worlds)
                rows.add("sandbox "+w.id+" "+HOST+" "+w.relay.ports[0]+" "+w.pin+" "+w.N);
            directory=new WorldDirectory(Files.write(Path.of("routes"),rows));
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public static void main(String[] args) throws Exception {
        setOut(err);
        phase=args[0];
        epoch=Long.parseLong(args[1]);
        steady=Long.parseLong(args[2]);
        finish=Long.parseLong(args[3]);
        var worlds=Arrays.stream(args).skip(4).map(x -> new ScaleTrial(Integer.parseInt(x))).toList();
        long start=nanoTime();
        var accounts=new AccountStore(Path.of("sandbox/accounts.db"));
        var pool=Executors.newFixedThreadPool(4);
        try {
            var jobs=new ArrayList<Future<?>>();
            for (var w:worlds) for (int i=0;i<w.N;i++) {
                String name=w.name(i);
                jobs.add(pool.submit(() -> {
                    check(accounts.register(name,w.password.toCharArray()),"register");
                    return null;
                }));
            }
            for (var job:jobs) job.get();
        }
        finally { pool.shutdownNow(); }
        worlds.get(0).record("provision",Map.of("us",(nanoTime()-start)/1000,"phase",phase));
        var barrier=new CyclicBarrier(worlds.size(),() -> routes(worlds));
        var ready=new CountDownLatch(worlds.size());
        var threads=new ArrayList<Thread>();
        for (var w:worlds) threads.add(new Thread(() -> {
            try { w.run(barrier,ready); }
            catch (Throwable t) { t.printStackTrace(); exit(1); }
        }));
        for (var t:threads) t.start();
        for (var t:threads) t.join();
    }
}
