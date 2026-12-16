package dev.jayms.net;

import dev.jayms.net.city.*;
import dev.jayms.net.mobile.Json;
import java.io.*;
import java.net.ServerSocket;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

import static dev.jayms.GameIdentity.SANDBOX;
import static dev.jayms.net.AdmissionStage.check;
import static dev.jayms.net.BaselineHost.*;
import static dev.jayms.net.MixedTrial.*;
import static java.lang.System.*;

/** One isolated worker lifetime. Only deploy/fleet chooses the synthetic working directory. */
public final class FleetTrial {
    static final int N = 125;
    final String password = UUID.randomUUID().toString();
    final MultiplayerClient[] clients = new MultiplayerClient[N];
    final int[] cells = new int[N];
    final long[] attempts = new long[N], interactive = new long[N];
    final Path root = Path.of(".").toAbsolutePath();
    final String id;
    final boolean restore;
    final long seed, end, latest;
    final PrintStream evidence = out;
    final long origin = nanoTime();
    String pin;
    TrialRelay relay;
    MultiplayerServer server;

    FleetTrial(String[] args) {
        id = args[0];
        restore = args[1].equals("restore");
        seed = SEED + Integer.parseInt(id.substring(5));
        end = Long.parseLong(args[2]);
        latest = Long.parseLong(args[3]);
    }

    void record(String event, Map<String,?> data) {
        evidence.println(Json.write(Map.of("event",event,"utc",currentTimeMillis(),
                "mono",(nanoTime()-origin)/1_000_000,"id",id,"data",data)));
    }

    WorldDirectory directory(int port) throws IOException {
        var file = root.resolve("directory-"+port);
        Files.writeString(file,"sandbox "+id+" "+HOST+" "+port+" "+pin+" "+N+"\n");
        return new WorldDirectory(file);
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
        int port = relay.ports[i];
        var dir = directory(port);
        attempts[i]=(nanoTime()-start)/1_000_000;
        var c = clients[i] = new MultiplayerClient(HOST,port,name(i),password.toCharArray(),
                false,pin,15000,SessionProfile.MIXED128,dir,SANDBOX);
        check(c.username.equals(name(i)) && c.seed==seed && c.serverProtocol==SessionProfile.MIXED128.version,"profile");
        cells[i]=-1;
        for (var e:c.initialEdits) cell(i,e);
        c.move(pose(i,c.id,0));
        long deadline=nanoTime()+10_000_000_000L;
        do {
            poll(i);
            Thread.sleep(5);
            check(nanoTime()<deadline,"spawn "+i);
        } while (!c.covers(base(i),100) || cells[i]!=(restore?Blocks.AIR:Blocks.STONE));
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
                long due=start+(restore ? i*175_000_000L+random.nextInt(175_000_000) : 0);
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
        record("interactive",Map.of("attempts",Arrays.stream(attempts).boxed().toList(),
                "names",Arrays.stream(clients).map(c -> c.username).toList(),
                "ready",Arrays.stream(interactive).boxed().toList(),"seed",seed,"players",N));
    }

    void active() {
        var metrics=server.metricsSnapshot();
        check(metrics.activeSessions()==N && metrics.reservedSessions()==N && server.writerCount()==N,"sessions");
        check(relay.failure==null && relay.readErrors==0 && relay.writeErrors==0,"network");
    }

    static void inventory(Inventory inv, int i, boolean broken) {
        int expected=broken && i%16==0 ? 1 : 0;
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
                check(world.type(base(i),HEIGHT,100)==type,"world");
            }
            return null;
        });
        for (int i=0;i<N;i++) {
            poll(i);
            inventory(clients[i].inventory,i,broken);
            check(cells[i]==type && clients[i].drops.isEmpty(),"observer "+i);
        }
    }

    final TrialStats.Histogram latency=new TrialStats.Histogram(), dispatch=new TrialStats.Histogram();

    void edit(int i, MixedReceipt receipt, int seq) {
        var c=clients[i];
        long now=nanoTime();
        if (receipt.pending()) {
            check(now-receipt.due()<=MixedReceipt.DEADLINE,"receipt");
            if (c.pending(new Protocol.Edit(base(i),HEIGHT,100,0))) return;
            check(c.lastEditAccepted(),"rejected");
            if (receipt.accepted==0) receipt.accepted=now;
            long elapsed=now-receipt.due();
            if (receipt.observe(now,cells[i],c.inventory.countType(Blocks.STONE),c.drops.isEmpty()))
                latency.add(elapsed);
        }
        if (receipt.ready(now)) {
            receipt.dispatch(now);
            check(c.edit(new Protocol.Edit(base(i),HEIGHT,100,receipt.type()),pose(i,c.id,seq),0),"edit");
        }
    }

    void play() {
        check(latest==0 || currentTimeMillis()<latest,"late admission");
        // Extend to the next complete sample. Leave three seconds for the final odd receipt.
        int windows=Math.max(1,Math.toIntExact((end-currentTimeMillis()+9999)/10000));
        long start=nanoTime();
        int total=restore ? 0 : windows*10-3;
        var edits=new MixedReceipt[8];
        for (int g=0;g<8;g++) edits[g]=new MixedReceipt(start+300_000_000L+g*50_000_000L,total);
        record("start",Map.of("windows",windows));
        float[] last=new float[N];
        for (int w=0;w<windows;w++) {
            long lag=0;
            int[] moved=new int[N], progress=new int[N];
            for (int tick=w*200;tick<(w+1)*200;tick++) {
                for (int stripe=0;stripe<4;stripe++) {
                    long due=start+tick*50_000_000L+stripe*12_500_000L;
                    until(due);
                    for (int i=stripe;i<N;i+=4) {
                        poll(i);
                        var c=clients[i];
                        long delay=nanoTime()-due;
                        dispatch.add(delay);
                        lag=Math.max(lag,delay);
                        check(c.offerMove(pose(i,c.id,tick+1)),"move");
                        moved[i]++;
                        if (i%16==0) edit(i,edits[i/16],tick+1);
                        int peer=i/16*16+(i%16+1)%Math.min(16,N-i/16*16);
                        var remote=c.remotePlayers.get(clients[peer].id);
                        if (tick>=20) {
                            check(remote!=null,"peer "+i);
                            float yaw=remote.sample(nanoTime()).yaw();
                            check(yaw<=tick+2 && yaw>=tick-60,"stale "+i);
                            if (yaw>last[i]) progress[i]++;
                            last[i]=yaw;
                        }
                    }
                }
                if (tick%20==19) active();
            }
            until(start+(w+1)*10_000_000_000L);
            record("sample",Map.of("players",server.metricsSnapshot().activeSessions(),"errors",
                    relay.readErrors+relay.writeErrors,"lagMs",lag/1_000_000,
                    "minMovePoll",Arrays.stream(moved).min().orElseThrow(),
                    "minPeer",Arrays.stream(progress).min().orElseThrow(),
                    "receiptMs",latency.report(),"dispatchMs",dispatch.report(),
                    "receipts",Arrays.stream(edits).map(e -> e.completed).toList()));
        }
        for (var e:edits) check(e.done(),"unfinished");
        verify(true);
        active();
        record("drain",Map.of("inventories",N,"cells",8,"drops",0));
    }

    void run() throws Exception {
        record("boot",Map.of("restore",restore));
        var tls=SecureTransport.server(root.resolve("tls-"+UUID.randomUUID()));
        pin=tls.fingerprint();
        int port;
        try (var sock=new ServerSocket(0,1,java.net.InetAddress.getByName(HOST))) { port=sock.getLocalPort(); }
        var worker=new WorldWorker(directory(port).lookup(SANDBOX,id),root,!restore);
        if (!Files.exists(worker.accounts())) {
            var accounts=new AccountStore(worker.accounts());
            for (int i=0;i<N;i++) check(accounts.register(name(i),password.toCharArray()),"account");
        } else throw new IOException("Expected fresh credentials");
        try (var host=server=MultiplayerServer.launch(worker,HOST,tls,restore?-1:seed,GameConfig.sandbox(),
                ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,SessionProfile.MIXED128,Subscriptions.Mode.FILTER,false);
             var network=relay=new TrialRelay(port,N,32)) {
            if (!restore) {
                host.applyCityEdits(fixture(N));
                host.persist();
            }
            AdmissionStage.background(() -> {
                try { host.run(); } catch (IOException e) { throw new UncheckedIOException(e); }
            });
            admit();
            play();
            for (var c:clients) c.close();
            long deadline=nanoTime()+10_000_000_000L;
            while (host.metricsSnapshot().reservedSessions()!=0 || host.writerCount()!=0) {
                check(nanoTime()<deadline,"drain");
                Thread.sleep(10);
            }
        }
        record("stopped",Map.of("sessions",server.metricsSnapshot().reservedSessions()));
    }

    public static void main(String[] args) {
        var trial=new FleetTrial(args);
        setOut(err);
        try { trial.run(); }
        catch (Throwable failure) {
            failure.printStackTrace();
            exit(1);
        }
    }
}
