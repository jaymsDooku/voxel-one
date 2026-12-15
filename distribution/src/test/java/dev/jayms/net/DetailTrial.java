package dev.jayms.net;

import dev.jayms.net.mobile.Json;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static dev.jayms.net.AdmissionStage.check;
import static dev.jayms.net.BaselineHost.*;
import static java.lang.System.nanoTime;

/** Two disjoint squares of 64 clients each, on one persistent loopback host. */
public final class DetailTrial extends SustainedTrial {
    DetailTrial(boolean pilot) { super(pilot); }
    static int baseX(int i) { return 100+100*(i/64)+20*(i/16%2); }
    static int baseZ(int i) { return 100+20*(i/32%2); }
    static List<Protocol.Edit> fixture() {
        var edits=new ArrayList<Protocol.Edit>();
        for (int i=0;i<128;i+=16) {
            int x=baseX(i),z=baseZ(i);
            for (int j=0;j<5;j++) edits.add(new Protocol.Edit(x+j,HEIGHT-1,z,Blocks.STONE));
            edits.add(new Protocol.Edit(x,HEIGHT,z,Blocks.STONE));
        }
        return edits;
    }

    @Override int editorStride() { return 16; }
    @Override int poseStart() { return 20; }
    @Override Protocol.Edit cell(int i,int type) {
        return new Protocol.Edit(baseX(i),HEIGHT,baseZ(i),type);
    }
    @Override Protocol.Pose position(int i,int id,int sequence) {
        float offset=i%16==0 ? 1.1f : 2.2f+.05f*(i%16);
        return new Protocol.Pose(id,baseX(i)+.5f+offset,HEIGHT+.01f,
                baseZ(i)+.5f+.24f*(float)Math.sin((sequence%200)*Math.PI/20),sequence,0);
    }
    @Override void observe(int i,List<Protocol.Edit> updates) {
        for (var e:updates) if (e.y()==HEIGHT)
            for (int j=0;j<128;j+=16)
                if (e.x()==baseX(j) && e.z()==baseZ(j)) cells[i][j/16]=e.type();
    }

    @Override MultiplayerClient join(int i,boolean register) throws IOException {
        var c=new MultiplayerClient(HOST,relay.ports[i],"detail"+i,PASSWORD.toCharArray(),register,pin);
        check(c.sessionLimit==128 && c.serverProtocol==33,"detail negotiation");
        return c;
    }

    boolean roster(int i,boolean moving) {
        var c=clients[i];
        int start=i/64*64,end=Math.min(size,start+64);
        int others=end-start-1;
        if (c.players.size()!=others || c.names.size()!=others || c.remotePlayers.size()!=others) return false;
        for (int j=start;j<end;j++) if (j!=i) {
            var p=c.players.get(clients[j].id);
            if (p==null || p.yaw()!=(moving?dispatched[j]:-1)
                    || !clients[j].username.equals(c.names.get(p.id()))) return false;
        }
        return true;
    }

    @Override void converge() throws Exception {
        long end=nanoTime()+10_000_000_000L;
        while (true) {
            maintain();
            int i=0;
            while (i<size && roster(i,false)) i++;
            if (i==size) return;
            check(nanoTime()<end,"interactive roster "+i);
        }
    }

    @Override boolean caughtUp(Work w,int n) {
        for (int i=0;i<n;i++) {
            var c=clients[i];
            if (w.pending[i]!=0 || !c.drops.isEmpty() || c.inventory.countType(Blocks.STONE)!=expected[i]
                    || !roster(i,true)) return false;
            for (int j=0;j<8;j++)
                if (cells[i][j]!=(expected[j*16]==1?0:Blocks.STONE)) return false;
        }
        return true;
    }

    @Override void verify(int n) {
        check(caughtUp(new Work(),n),"inventory, drops, edits or final sequence");
    }

    @Override void move(Work w,int i,int tick,long due,boolean fault) {
        super.move(w,i,tick,due,fault);
        if (tick>=poseStart()) samplePose(w,i,i^48,nanoTime(),true);
    }

    private class Decode implements MultiplayerClient.Probe {
        final int receiver;
        volatile long moves,foreign,respawns;
        volatile double maxCorrection;
        Decode(int i) { receiver=i; }
        public void received(int type,Protocol.Pose pose) {
            if ((pose.id()-1)/64!=receiver/64) foreign++;
            if (type==Protocol.MOVE) moves++;
            else {
                respawns++;
                var p=position(receiver,pose.id(),(int)dispatched[receiver]);
                maxCorrection=Math.max(maxCorrection,Math.hypot(Math.hypot(p.x()-pose.x(),p.z()-pose.z()),p.y()-pose.y()));
            }
        }
    }
    private final Decode[] decoded=new Decode[128];
    private final long[] baseline=new long[64];
    private int baselineSeconds;

    @Override void observations(Map<String,Object> data,Work w,int n) {
        data.put("farPoseMs",w.farPose.report());
        var rows=new ArrayList<List<Number>>();
        for (int i=0;i<n;i++) {
            var d=decoded[i];
            rows.add(List.of(clients[i].id,d.moves,d.foreign,d.respawns,d.maxCorrection,clients[i].players.size()));
        }
        data.put("decoded",rows);
    }

    @Override void finish(String phase,int seconds,boolean fault,Work w,int n,Map<String,Object> host) {
        check(w.actions==seconds*n/16 && w.edits.count==w.actions && Json.integer(host,"BLOCK")==w.actions,"edits");
        check(Json.integer(host,"MOVE")==seconds*n*20 && Json.integer(host,"minActive")==n,"activity");
        check(((Map<?,?>)host.get("rejects")).isEmpty() && Json.integer(host,"CHECKPOINT")>=seconds/60,"rejects/saves");
        check(w.invalid==0 && w.pose.count==(seconds*20-20)*n && w.farPose.count==(seconds*20-20)*n,"pose samples");
        for (int i=0;i<n;i++) check(w.moves[i]==seconds*20,"per player moves");
        if (!phase.equals("warmup")) {
            accepted &= w.edits.percentile(95)<=150 && w.edits.percentile(99)<=300
                    && w.pose.percentile(95)<=200 && w.lag.percentile(99)<50
                    && ((Number)((Map<?,?>)host.get("tickMs")).get("p99")).intValue()<=35
                    && ((Number)((Map<?,?>)host.get("server")).get("cores")).doubleValue()<2.8;
        }
        var delivered=(Map<?,?>)host.get("delivered");
        long total=0;
        double growth=-1;
        for (int i=0;i<n;i++) {
            var row=(List<?>)delivered.get(String.valueOf(clients[i].id));
            long bytes=0;
            for (int k=0;k<4;k++) bytes+=((Number)row.get(k)).longValue();
            total+=bytes;
            check(((Number)row.get(0)).longValue()>=44L*seconds*24*16
                    && ((Number)row.get(1)).longValue()>=44L*seconds*39*4,"delivery cadence "+i);
            var d=decoded[i];
            check(bytes>0 && bytes==d.moves*44 && d.foreign==0 && d.respawns==0,"delivery "+i);
            if (phase.equals("baseline")) {
                baseline[i]=bytes;
                baselineSeconds=seconds;
            } else if (phase.equals("steady") && i<64)
                growth=Math.max(growth,(double)bytes*baselineSeconds/(baseline[i]*seconds)-1);
        }
        var sent=(Map<?,?>)host.get("sentBytes");
        check(total==((Number)sent.get("MOVE")).longValue(),"movement bytes");
        if (phase.equals("steady")) {
            log("maxGrowth",growth);
            accepted &= growth<.10;
        }
    }

    void measure(String phase,int seconds) throws Exception {
        // Settle the last keepalive and drain both TLS directions before zeroing counters.
        for (int i=0;i<size;i++) clients[i].probe=null;
        keepAlive=0;
        converge();
        Thread.sleep(500);
        poll(size);
        Arrays.fill(dispatched,0);
        for (int i=0;i<size;i++) clients[i].probe=decoded[i]=new Decode(i);
        check(command("measure").equals("ok"),"start");
        var w=new Work();
        w.stats.process();
        log(phase+"Start",cpu());
        relay.maxLag=0;
        relay.delay=new TrialStats.Histogram();
        try { schedule(phase,seconds,false,w,size); }
        catch (Exception | AssertionError e) {
            try { record(phase+"Partial",w,size); }
            catch (Exception failure) { e.addSuppressed(failure); }
            throw e;
        }
    }

    void run(Path root) throws Exception {
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-Xmx1g","-cp",System.getProperty("java.class.path"),DetailHost.class.getName())
                .directory(root.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var lines=process.inputReader();var writer=new PrintWriter(process.getOutputStream(),true)) {
            input=writer;
            output=lines;
            var ready=Objects.requireNonNull(lines.readLine(),"startup").split(" ");
            pin=ready[1];
            try (var network=new TrialRelay(Integer.parseInt(ready[0]),128,8)) {
                relay=network;
                capacity=64;
                admit(true);
                measure("warmup",pilot?10:600);
                measure("baseline",pilot?20:600);
                capacity=128;
                admit(true);
                measure("steady",pilot?60:7200);
                closeClients();
            } finally { for (var c:clients) if (c!=null) c.close(); }
            input.println("stop");
            check(process.waitFor(15,java.util.concurrent.TimeUnit.SECONDS) && process.exitValue()==0,"host exit");
        } finally {
            if (!process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length!=1 || !Set.of("pilot","full").contains(args[0])) throw new IllegalArgumentException("pilot|full");
        var run=new DetailTrial(args[0].equals("pilot"));
        var root=Files.createTempDirectory("net09-");
        try {
            log("run",Map.of("mode",args[0],"utc",java.time.Instant.now().toString(),"jdk",Runtime.version().toString(),"seed",SEED));
            run.run(root);
            log("complete",Map.of("mode",args[0],"utc",java.time.Instant.now().toString(),"passed",run.accepted));
            check(run.accepted,"target failure");
        } finally {
            try (var paths=Files.walk(root)) {
                for (var p:paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }
}
