package dev.jayms.net;

import dev.jayms.net.mobile.Json;
import dev.jayms.net.TrialStats.Histogram;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;

import static dev.jayms.net.AdmissionStage.check;
import static dev.jayms.net.BaselineHost.*;
import static java.lang.System.nanoTime;

/** Explicit opt-in. No external endpoints, accounts, profiles or world paths accepted. */
public class SustainedTrial {
    static final long STEP = 50_000_000L;
    static final String PASSWORD = UUID.randomUUID().toString();
    final MultiplayerClient[] clients = new MultiplayerClient[128];
    final int[][] cells = new int[128][16];
    static final int HISTORY = 256;
    final long[][] times = new long[128][HISTORY];
    final long[] dispatched = new long[128];
    final int[] expected = new int[128];
    String pin;
    TrialRelay relay;
    PrintWriter input;
    BufferedReader output;
    int size, capacity, gateway;
    long keepAlive;
    final boolean pilot;
    boolean accepted = true;

    SustainedTrial(boolean pilot) { this.pilot = pilot; }

    static void log(String phase, Object data) {
        System.out.println(Json.write(Map.of("phase",phase,"data",data)));
        if (System.out.checkError()) throw new UncheckedIOException(new IOException("Output unavailable"));
    }

    String command(String command) throws IOException {
        input.println(command);
        var response = output.readLine();
        if (response == null) throw new EOFException("Host stopped");
        return response;
    }

    Map<String,Object> sample() throws IOException { return Json.object(command("sample")); }

    void await(int n) throws Exception {
        long end = nanoTime()+5_000_000_000L;
        while (true) {
            var s = sample();
            if (Json.integer(s,"active")==n && Json.integer(s,"reserved")==n && Json.integer(s,"writers")==n) {
                if (n==0) log("drain",s);
                return;
            }
            check(nanoTime()<end,"active/reserved/writers");
            Thread.sleep(25);
        }
    }

    Protocol.Pose position(int i, int id, int sequence) {
        float dx = i%4==0 ? 1.1f : 2+i%4;
        return new Protocol.Pose(id,x(i)+.5f+dx,HEIGHT+.01f,
                z(i)+.5f+.35f*(float)Math.sin(sequence*.15),sequence,0);
    }

    Protocol.Edit cell(int i, int type) { return new Protocol.Edit(x(i),HEIGHT,z(i),type); }

    void observe(int i, List<Protocol.Edit> updates) {
        for (var e : updates)
            if (e.y()==HEIGHT && e.x()%12==0 && e.z()%12==0 && e.z()<48)
                cells[i][e.z()/12*4+e.x()/12]=e.type();
    }

    void poll(int n) {
        if (relay.failure!=null) throw new AssertionError("relay",relay.failure);
        for (int i=0;i<n;i++) {
            var c = clients[i];
            observe(i,c.poll());
            if (!c.connected()) throw new AssertionError("lost "+i+" "+c.status());
            check(c.notice().isEmpty(),"server notice");
        }
    }

    void maintain() throws Exception {
        poll(size);
        if (nanoTime()>=keepAlive) {
            for (int i=0;i<size;i++) clients[i].move(position(i,clients[i].id,-1));
            keepAlive=nanoTime()+1_000_000_000L;
        }
        Thread.sleep(5);
    }

    MultiplayerClient join(int i, boolean register) throws IOException {
        var c = new MultiplayerClient(HOST,relay.ports[i],"soak"+i,PASSWORD.toCharArray(),register,pin);
        check(c.sessionLimit==capacity && c.serverProtocol==(capacity==64?31:30),"wire profile");
        return c;
    }

    void converge() throws Exception {
        long end=nanoTime()+5_000_000_000L;
        while (true) {
            maintain();
            boolean ready=true;
            for (int i=0;i<size;i++) {
                var c=clients[i];
                if (c.players.size()!=size-1 || c.remotePlayers.size()!=size-1 || c.names.size()!=size-1)
                    ready=false;
                for (int j=0;j<size;j++) if (j!=i) {
                    var p=c.players.get(clients[j].id);
                    if (p==null || p.yaw()!=-1 || !clients[j].username.equals(c.names.get(p.id()))) ready=false;
                }
            }
            if (ready) return;
            check(nanoTime()<end,"interactive roster");
        }
    }

    void admit(boolean register) throws Exception {
        var login=new Histogram();
        while (size<capacity) {
            int wave=Math.min(4,capacity-size);
            var barrier=new CyclicBarrier(wave);
            var tasks=new ArrayList<FutureTask<MultiplayerClient>>();
            long start=nanoTime();
            for (int i=size;i<size+wave;i++) {
                int index=i;
                var task=new FutureTask<>(() -> { barrier.await(); return join(index,register); });
                tasks.add(task);
                AdmissionStage.background(task);
            }
            while (!tasks.stream().allMatch(FutureTask::isDone)) {
                maintain();
                check(nanoTime()-start<30_000_000_000L,"join timeout");
            }
            for (var task:tasks) {
                var c=task.get();
                clients[size]=c;
                Arrays.fill(cells[size],-1);
                observe(size++,c.initialEdits);
            }
            keepAlive=0;
            converge();
            await(size);
            long elapsed=nanoTime()-start;
            for (int i=0;i<wave;i++) login.add(elapsed);
            log("wave",Map.of("active",size,"interactiveMs",elapsed/1e6));
        }
        log("login"+capacity,login.report());
        accepted &= login.percentile(95)<=5000;
    }

    void verify(int n) {
        for (int i=0;i<n;i++) {
            var c=clients[i];
            check(c.inventory.countType(Blocks.STONE)==expected[i],"inventory "+i);
            check(c.drops.isEmpty(),"unclaimed drops on peer "+i+": "+c.drops.size());
            for (int j=0;j<16;j++)
                check(cells[i][j]==(expected[j*4]==1 ? Blocks.AIR : Blocks.STONE),"cell mismatch "+i+"/"+j);
        }
    }

    // A pending dig or placement prevents another request for that cell. Keep every
    // original deadline and reject sustained backlog instead of skipping an action.
    static final class EditSchedule {
        long first;
        int outstanding;
        void schedule(long due) {
            if (outstanding==0) first=due;
            check(outstanding<4 && due==first+outstanding*1_000_000_000L,"edit backlog");
            outstanding++;
        }
        long dispatch() {
            check(outstanding>0,"unscheduled edit");
            long due=first;
            outstanding--;
            first+=1_000_000_000L;
            return due;
        }
    }

    static final class Work {
        final Histogram lag=new Histogram(), edits=new Histogram(), pose=new Histogram(), farPose=new Histogram();
        final TrialStats stats=new TrialStats();
        final long[] pending=new long[128], sent=new long[128];
        final EditSchedule[] schedule=new EditSchedule[128];
        final Histogram editLag=new Histogram(), fromClick=new Histogram();
        long deferred;
        Work() { Arrays.setAll(schedule,i -> new EditSchedule()); }
        final int[] moves=new int[128];
        long stale, invalid, late, actions;
        int slowestReceiver;
        long worstAge;
        final long[] maxAge=new long[128], staleCount=new long[128], above3200=new long[128];
        Map<String,Object> byReceiver(int n) {
            var rows=new TreeMap<String,Object>();
            for (int i=0;i<n;i++) if (maxAge[i]!=0)
                rows.put(String.valueOf(i),Map.of("maxMs",maxAge[i]/1e6,
                        "above200",staleCount[i],"above3200",above3200[i]));
            return rows;
        }
    }

    int editorStride() { return 4; }
    int poseStart() { return 6; }

    void receive(Work w,int n) {
        poll(n);
        for (int i=0;i<n;i+=editorStride()) {
            if (w.pending[i]==0 || clients[i].pending(cell(i,0))) continue;
            long now=nanoTime();
            w.edits.add(now-w.pending[i]);
            w.fromClick.add(now-w.sent[i]);
            w.pending[i]=0;
            check(cells[i][i/editorStride()]==(expected[i]==1?0:Blocks.STONE),"wrong receipt");
        }
    }

    void move(Work w,int i,int tick,long due,boolean fault) {
        var c=clients[i];
        int sequence=(int)++dispatched[i];
        var p=position(i,c.id,sequence);
        long now=nanoTime();
        w.lag.add(now-due);
        if (now-due>=STEP) w.late++;
        times[i][sequence%HISTORY]=now;
        c.move(p);
        w.moves[i]++;
        var schedule=w.schedule[i];
        boolean ready=i%editorStride()==0 && w.pending[i]==0 && c.inventory.countType(Blocks.STONE)==expected[i];
        if (i%editorStride()==0 && tick%20==i/editorStride()) {
            if (!ready || schedule.outstanding!=0) w.deferred++;
            schedule.schedule(due);
        }
        if (ready && schedule.outstanding>0) {
            int type=expected[i]==0?0:Blocks.STONE;
            int slot=0;
            if (type!=0) while (slot<Inventory.HOTBAR && c.inventory.type(slot)!=type) slot++;
            w.pending[i]=schedule.dispatch();
            w.sent[i]=nanoTime();
            w.editLag.add(w.sent[i]-w.pending[i]);
            check(slot<Inventory.HOTBAR && c.edit(cell(i,type),p,slot),"edit request");
            expected[i]^=1;
            w.actions++;
        }
        if (tick<poseStart() || (fault && i>=62)) return;
        samplePose(w,i,i^1,now,false);
    }

    void samplePose(Work w, int i, int other, long now, boolean far) {
        var remote=clients[i].remotePlayers.get(clients[other].id);
        var sample=remote==null?null:remote.sample(now);
        double yaw=sample==null?Double.NaN:sample.yaw();
        int a=(int)yaw, b=(int)Math.ceil(yaw);
        if (!Double.isFinite(yaw) || a<=0 || b>dispatched[other] || dispatched[other]-a>=HISTORY) {
            w.invalid++;
            return;
        }
        long t=times[other][a%HISTORY];
        long age=now-t-(long)((times[other][b%HISTORY]-t)*(yaw-a));
        if (far) {
            w.farPose.add(age);
            return;
        }
        if (age>w.worstAge) {
            w.worstAge=age;
            w.slowestReceiver=i;
        }
        w.maxAge[i]=Math.max(w.maxAge[i],age);
        if (age>3_200_000_000L) w.above3200[i]++;
        if (age>200_000_000L) {
            w.staleCount[i]++;
            w.stale++;
        }
        w.pose.add(age);
    }

    static Map<String,Long> cpu() throws IOException {
        var result=new TreeMap<String,Long>();
        var path=Path.of("/sys/fs/cgroup/cpu.stat");
        if (Files.exists(path)) for (var line:Files.readAllLines(path)) {
            var fields=line.split(" ");
            result.put(fields[0],Long.parseLong(fields[1]));
        }
        var kernel=Path.of("/proc/stat");
        if (Files.exists(kernel)) for (var line:Files.readAllLines(kernel)) {
            if (line.startsWith("ctxt ")) result.put("contextSwitches",Long.parseLong(line.substring(5)));
            if (!line.startsWith("cpu")) continue;
            var fields=line.trim().split("\\s+");
            if (fields.length<9) continue;
            // CPU times in USER_HZ. Guest time is already included in user and nice.
            long total=0;
            for (int i=1;i<=8;i++) total+=Long.parseLong(fields[i]);
            result.put(fields[0]+"Ticks",total);
            result.put(fields[0]+"Steal",Long.parseLong(fields[8]));
            result.put(fields[0]+"Busy",total-Long.parseLong(fields[4])-Long.parseLong(fields[5])
                    -Long.parseLong(fields[8]));
        }
        return result;
    }

    Map<String,Object> record(String phase,Work w,int n) throws Exception {
        var host=sample();
        var data=new TreeMap<String,Object>();
        data.put("host",host);
        data.put("generator",w.stats.process());
        data.put("cpuStat",cpu());
        data.put("relayMaxLagMs",relay.maxLag/1e6);
        var delay=relay.delay;
        synchronized (delay) { data.put("relayLagMs",delay.report()); }
        data.put("relayChunks",relay.forwarded);
        data.put("minMoves",Arrays.stream(w.moves,0,n).min().orElseThrow());
        data.put("lagMs",w.lag.report());
        data.put("lateByPeriod",w.late);
        data.put("edits",w.actions);
        data.put("editMs",w.edits.report());
        data.put("clickToReceiptMs",w.fromClick.report());
        data.put("editDispatchLagMs",w.editLag.report());
        data.put("deferred",w.deferred);
        data.put("outstanding",Arrays.stream(w.schedule).mapToInt(item -> item.outstanding).sum());
        data.put("pending",Arrays.stream(w.pending).filter(time -> time!=0).count());
        data.put("poseMs",w.pose.report());
        data.put("slowestReceiver",w.slowestReceiver);
        if (!phase.endsWith("Minute")) data.put("byReceiver",w.byReceiver(n));
        data.put("stale",w.stale);
        data.put("invalid",w.invalid);
        observations(data,w,n);
        log(phase,data);
        return host;
    }

    void observations(Map<String,Object> data, Work w, int n) {}

    static long deadline(long start,int cohort) { return start+cohort*(STEP/4); }

    static boolean meetsTargets(Work w, int seconds, boolean fault, Map<?,?> ticks) {
        int players = fault ? 63 : 64;
        if (w.edits.count != seconds*16 || w.invalid != 0 || w.lag.count != seconds*20*players
                || w.pose.count != (seconds*20-6)*(fault ? 62 : 64)) return false;
        for (int i=0;i<players;i++) if (w.moves[i] != seconds*20) return false;
        // Tick gaps are conservatively treated as above budget, never dropped from the gate.
        return w.edits.percentile(95)<=150 && w.edits.percentile(99)<=300
                && w.pose.percentile(95)<=200 && ((Number)ticks.get("p99")).intValue()<=35
                && w.lag.percentile(99)<50;
    }

    void play(String phase,int seconds,boolean fault) throws Exception {
        var w=new Work();
        int n=fault?63:64;
        check(command(phase.equals("steady")?"measure":"start").equals("ok"),"start");
        w.stats.process();
        log(phase+"Start",cpu());
        if (fault) relay.stall=true;
        relay.maxLag=0;
        relay.delay=new Histogram();
        try {
            schedule(phase,seconds,fault,w,n);
        } catch (Exception | AssertionError e) {
            log(phase+"Interrupted",cpu());
            try { record(phase+"Partial",w,n); }
            catch (Exception failure) { e.addSuppressed(failure); }
            throw e;
        }
    }

    boolean caughtUp(Work w,int n) {
        for (int i=0;i<n;i++) {
            var c=clients[i];
            if (w.pending[i]!=0 || !c.drops.isEmpty()
                    || c.inventory.countType(Blocks.STONE)!=expected[i]) return false;
            for (int j=0;j<16;j++)
                if (cells[i][j]!=(expected[j*4]==1?0:Blocks.STONE)) return false;
            // Also require the last movement of every healthy sender at each other peer.
            for (int j=0;j<n;j++) if (i!=j) {
                var p=c.players.get(clients[j].id);
                if (p==null || p.yaw()!=dispatched[j]) return false;
            }
        }
        return true;
    }

    void schedule(String phase,int seconds,boolean fault,Work w,int n) throws Exception {
        long start=nanoTime();
        for (int cohort=0;cohort<=seconds*80;cohort++) {
            long due=deadline(start,cohort);
            do {
                receive(w,n);
                LockSupport.parkNanos(Math.min(5_000_000L,due-nanoTime()));
            } while (nanoTime()<due);
            if (cohort==seconds*80) break;
            for (int i=cohort%4;i<n;i+=4) move(w,i,cohort/4,due,fault);
            if (fault && cohort%4==3 && clients[63].connected()) clients[63].move(clients[63].spawn);
            if ((cohort+1)%4800==0) record(phase+"Minute",w,n);
        }
        // No more actions until the server counters, receipts, drops and replicas settle.
        long stopped=nanoTime();
        do {
            receive(w,n);
            if (nanoTime()-stopped>10_000_000_000L) {
                verify(n);
                throw new AssertionError("movement or receipt convergence");
            }
            Thread.sleep(5);
        } while (!caughtUp(w,n));
        log(phase+"DrainMs",(nanoTime()-stopped)/1e6);
        var host=record(phase,w,n);
        verify(n);
        finish(phase,seconds,fault,w,n,host);
    }

    void finish(String phase,int seconds,boolean fault,Work w,int n,Map<String,Object> host) throws Exception {
        check(w.actions==seconds*16 && w.edits.count==w.actions && Json.integer(host,"BLOCK")==w.actions,"edits");
        if (!fault) {
            check(Json.integer(host,"MOVE")==seconds*1280 && Json.integer(host,"minActive")==64,"moves or sessions");
            check(((Map<?,?>)host.get("rejects")).isEmpty(),"unexpected rejects");
        }
        var ticks=(Map<?,?>)host.get("tickMs");
        if (!phase.equals("warmup")) {
            accepted &= meetsTargets(w,seconds,fault,ticks);
        }
        if (phase.equals("steady")) {
            check(Json.integer(host,"CHECKPOINT")>=seconds/60,"missing save");
            accepted &= ((Number)((Map<?,?>)host.get("server")).get("cores")).doubleValue()<.70*OS.getAvailableProcessors();
        }
        if (fault) {
            await(63);
            check(Json.integer(host,"active")==63 && ((Map<?,?>)host.get("rejects")).equals(Map.of("OUTPUT_QUEUE",1.0)),
                    "slow reader not evicted");
            relay.stall=false;
            clients[--size].close();
        }
    }

    void closeClients() throws Exception {
        while (size>0) clients[--size].close();
        await(0);
    }

    void mobile() throws Exception {
        var b=new Baseline("gateway",1);
        command("start");
        try (var phone=new BaselineGateway(b,gateway,"phone"+capacity,PASSWORD)) {
            var state=phone.post("state",Map.of());
            check(state.contains("\"sessionLimit\":"+capacity) && state.contains("\"gatewayLimit\":"+capacity)
                    && state.contains("\"serverProtocol\":"+(capacity==64?31:30)),"mobile state");
            if (capacity==64) phone.run(b,64);
            Baseline.stats(b.result,"login",b.joins);
            b.result.put("server",sample());
            log("gateway"+capacity,b.result);
            if (capacity==64) {
                check(Json.integer(b.result,"edits")==10,"gateway edits");
                accepted &= Json.number(b.result,"edit95")<=500;
            }
        }
        await(0);
    }

    void exercise(boolean staging) throws Exception {
        capacity=staging?64:32;
        if (!staging) mobile();
        admit(staging);
        verify(size);
        Thread.sleep(300);
        if (staging) {
            var ramp = new TrialStats();
            command("start");
            log("rampStart",cpu());
            for (int t=0;t<200;t++) {
                for (int i=0;i<64;i++) clients[i].move(position(i,clients[i].id,-1));
                for (int j=0;j<10;j++) { poll(64); Thread.sleep(5); }
            }
            Thread.sleep(500);
            log("ramp",Map.of("host",sample(),"generator",ramp.process(),"cpuStat",cpu()));
            play("warmup",pilot?10:600,false);
            play("steady",pilot?60:7200,false);
            // Negotiate a small TCP receive window on a new connection, after all
            // steady observations are complete. No impaired socket participates in steady.
            clients[--size].close();
            await(size);
            relay.prepareFault=true;
            admit(false);
            relay.prepareFault=false;
            verify(size);
            Thread.sleep(300);
            play("impaired",61,true);
            admit(false);
            verify(size);
        } else {
            try (var unexpected=join(32,false)) {
                throw new AssertionError("admitted 33");
            } catch (MultiplayerClient.AuthenticationException e) {
                check(SessionProfile.FULL.equals(e.getMessage()),"wrong refusal");
                log("defaultRefusal",e.getMessage());
            }
        }
        clients[--size].close();
        await(size);
        admit(false);
        verify(size);
        log("recovered",Map.of("sessions",size,"remoteEach",size-1,"verifiedCells",16));
        closeClients();
        if (staging) mobile();
        log("savedBytes",Long.parseLong(command("save")));
    }

    // After the desktop fault there was an odd number of dig/place cycles. Check the
    // entire save, including the accounts outside the smaller post-restart roster.
    void verifySave(Path root, boolean staging) throws IOException {
        try (var in=new DataInputStream(Files.newInputStream(root.resolve("world.dat")))) {
            check(in.readInt()==Protocol.MAGIC && in.readInt()==-8 && in.readLong()==SEED
                    && in.readInt()==Terrain.CURRENT_VERSION,"save header");
            dev.jayms.net.model.ModelLibrary.read(in);
            var cells=new HashMap<String,Protocol.Edit>();
            for (var e:fixture(false,68)) cells.put(e.key(),e);
            for (int i=0;i<64;i+=4) {
                var e=cell(i,0);
                cells.put(e.key(),e);
            }
            for (int i=0;i<10;i++) {
                var e=Baseline.cell(64,i);
                cells.put(e.key(),e);
            }
            int count=in.readInt();
            check(count==cells.size(),"saved cell count");
            for (int i=0;i<count;i++) {
                var e=Protocol.Edit.read(in);
                check(e.equals(cells.remove(e.key())),"saved cell mismatch");
            }
            var players=new HashMap<String,Integer>();
            for (int i=0;i<64;i++) players.put("soak"+i,expected[i]);
            players.put("phone64",10);
            if (!staging) players.put("phone32",0);
            int accounts=in.readInt();
            check(accounts==players.size(),"saved accounts");
            for (int i=0;i<accounts;i++) {
                Integer stones=players.remove(in.readUTF());
                var inventory=Inventory.read(in,true);
                int total=0;
                for (int slot=0;slot<Inventory.SIZE;slot++) total+=inventory.count(slot);
                check(stones!=null && stones==total && inventory.countType(Blocks.STONE)==total,"saved inventory");
                in.readUnsignedByte();
            }
            check(in.readInt()==0 && in.read()==-1,"unexpected persisted drops");
            log("verifiedSave",Map.of("cells",count,"inventories",accounts,"drops",0));
        }
    }

    void host(Path root,boolean staging) throws Exception {
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-Xmx1g","-cp",System.getProperty("java.class.path"),SustainedHost.class.getName(),
                staging?"stage":"default").directory(root.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var lines=process.inputReader(); var writer=new PrintWriter(process.getOutputStream(),true)) {
            output=lines;
            input=writer;
            var ready=Objects.requireNonNull(lines.readLine(),"host startup").split(" ");
            pin=ready[1];
            try (var network=new TrialRelay(Integer.parseInt(ready[0]))) {
                relay=network;
                gateway=Integer.parseInt(command(""+relay.ports[64]));
                try { exercise(staging); }
                finally { for (var c:clients) if (c!=null) c.close(); }
            }
            input.println("stop");
            check(process.waitFor(15,TimeUnit.SECONDS) && process.exitValue()==0,"host termination");
            verifySave(root,staging);
        } finally {
            if (!process.waitFor(10,TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length!=1 || !Set.of("pilot","full").contains(args[0])) throw new IllegalArgumentException("pilot|full");
        var run=new SustainedTrial(args[0].equals("pilot"));
        var root=Files.createTempDirectory("net06-");
        try {
            log("run",Map.of("mode",args[0],"utc",java.time.Instant.now().toString(),"jdk",Runtime.version().toString(),"seed",SEED));
            run.host(root,true);
            run.host(root,false);
            log("complete",Map.of("mode",args[0],"utc",java.time.Instant.now().toString(),"passed",run.accepted));
            check(run.accepted,"target failure");
        } finally {
            try (var paths=Files.walk(root)) {
                for (var p:paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }
}
