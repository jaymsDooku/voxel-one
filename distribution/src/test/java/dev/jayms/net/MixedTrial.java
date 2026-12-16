package dev.jayms.net;

import dev.jayms.net.city.*;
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

/** Explicit opt-in headless workload. No external hosts or save-file arguments. */
public class MixedTrial {
    final String password=UUID.randomUUID().toString();
    final String game;
    final int n;
    final boolean city,full;
    final MultiplayerClient[] desktop=new MultiplayerClient[256];
    final MixedPhone[] phones=new MixedPhone[256];
    final int[] cells=new int[256];
    final long[][] stamp=new long[256][256];
    final Histogram loginD=new Histogram(),loginM=new Histogram();
    final ExecutorService pool=Executors.newCachedThreadPool();
    TrialRelay relay;
    String pin;
    int port;
    Host server,gateway;
    final List<Integer> desks=new ArrayList<>(), mobiles=new ArrayList<>();
    final Path root;

    MixedTrial(String[] args)throws IOException{
        full=args[0].equals("full");
        game=args[1];
        city=game.equals("city");
        n=Integer.parseInt(args[2]);
        check(args[0].equals("plaza") && Set.of(64,128,256).contains(n) || Set.of("pilot","full").contains(args[0]) && (city || game.equals("sandbox"))
                && (n==256 || city && n==128),"scenario");
        for(int i=0;i<n;i++){
            int local=i%16;
            boolean phone=local==1 || local==2 || local==(i/16%2==0?0:3) || local==4 && i/16%4==0;
            (phone?mobiles:desks).add(i);
        }
        root=Files.createTempDirectory("voxel-mixed");
    }

    int capacity(){return n;}
    static int base(int i){return 100+96*(i/16);}
    static List<Protocol.Edit> fixture(int n){
        var edits=new ArrayList<Protocol.Edit>();
        for(int i=0;i<n;i+=16){
            for(int x=-16;x<=20;x++)for(int z=84;z<=116;z++)
                edits.add(new Protocol.Edit(base(i)+x,HEIGHT-1,z,Blocks.STONE));
            edits.add(new Protocol.Edit(base(i),HEIGHT,100,Blocks.STONE));
        }
        return edits;
    }

    static Protocol.Pose pose(int i,int id,int seq){
        float dx=i%16==0?1.1f:2.2f+.1f*(i%16);
        return new Protocol.Pose(id,base(i)+.5f+dx,HEIGHT+.01f,
                100.5f+.24f*(float)Math.sin(seq*Math.PI/20),seq,0);
    }
    static void log(String phase,Object data){
        System.out.println(Json.write(Map.of("phase",phase,"utc",java.time.Instant.now().toString(),"data",data)));
    }

    final class Host implements AutoCloseable{
        final Process process;
        final PrintWriter writer;
        final BufferedReader reader;
        Host(String name,String arg)throws IOException{
            process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                    "-Xmx3g","-cp",System.getProperty("java.class.path"),MixedHost.class.getName(),name,""+capacity(),arg)
                    .directory(root.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            writer=new PrintWriter(process.getOutputStream(),true);
            reader=process.inputReader();
            if(name.equals("gateway"))writer.println(pin);
        }
        String read()throws IOException{return Objects.requireNonNull(reader.readLine(),"host stopped");}
        synchronized Map<String,Object> command(String line)throws IOException{writer.println(line);return Json.response(read());}
        public void close()throws Exception{
            writer.println("stop");
            if(!process.waitFor(30,TimeUnit.SECONDS))process.destroyForcibly();
            check(process.waitFor()==0,"child exit");
        }
    }

    void poll(int i){
        var c=desktop[i];
        c.poll(p->{if(p.chunkX()==base(i)>>4 && p.chunkZ()==100>>4 && p.chunkY()==HEIGHT>>4)cells[i]=-1;},
                e->{if(e.x()==base(i) && e.y()==HEIGHT && e.z()==100)cells[i]=e.type();});
        check(c.connected(),"lost "+i+" "+c.status());
    }

    void join(int i,boolean register)throws Exception{
        long start=nanoTime();
        if(mobiles.contains(i)){
            var p=phones[i]=new MixedPhone(port,i);
            p.login(game,password,register,n);
            p.move(pose(i,0,0));
            p.state();
            check(p.cell()==(register?Blocks.STONE:0),"phone interactive spawn");
            synchronized(loginM){loginM.add(nanoTime()-start);}
        }else{
            var c=desktop[i]=new MultiplayerClient(HOST,relay.ports[i],"mixed"+i,password.toCharArray(),register,pin);
            check(c.serverProtocol==SessionProfile.parse("mixed"+n).version,"profile");
            cells[i]=-1;
            c.move(pose(i,c.id,0));
            while(!c.covers(base(i),100) || cells[i]!=(register?Blocks.STONE:0)){
                poll(i);Thread.sleep(3);
                check(nanoTime()-start<10_000_000_000L,"desktop interactive spawn "+i);
            }
            synchronized(loginD){loginD.add(nanoTime()-start);}
        }
    }

    long keep;
    void drain(int limit){
        boolean send=nanoTime()>keep;
        if(send)keep=nanoTime()+1_000_000_000L;
        for(int i:desks)if(i<limit && desktop[i]!=null){
            poll(i);
            if(send)desktop[i].move(pose(i,desktop[i].id,0));
        }
    }

    void waves()throws Exception{
        for(int j=0;j<n;j+=4){
            var tasks=new ArrayList<Future<?>>();
            for(int i=j;i<j+4;i++){
                int k=i;
                tasks.add(pool.submit(()->{join(k,true);return null;}));
            }
            while(tasks.stream().anyMatch(f->!f.isDone())){drain(j);Thread.sleep(8);}
            for(var f:tasks)f.get();
        }
        waitFor(n);
    }

    void admit()throws Exception{
        waves();
        // Spread first movement and JIT compilation before the timed workload.
        long start=nanoTime();
        for(int tick=0;tick<200;tick++){
            for(int stripe=0;stripe<4;stripe++){
                until(start+tick*50_000_000L+stripe*12_500_000L);
                for(int i:desks)if(i%4==stripe){
                    poll(i);
                    desktop[i].move(pose(i,desktop[i].id,0));
                }
            }
        }
        // Early HTTP connections can age out while later admission waves hash.
        for(int i:mobiles)phones[i].open(port);
        log("admit",Map.of("desktopMs",loginD.report(),"mobileMs",loginM.report()));
    }

    static void until(long due){
        while(nanoTime()<due)LockSupport.parkNanos(Math.max(1,due-nanoTime()));
    }

    final class Window {
        final Histogram clicks=new Histogram(), poseAge=new Histogram(), lag=new Histogram(),
                actions=new Histogram(), phoneLag=new Histogram(), states=new Histogram(), moves=new Histogram();
        final MixedReceipt[] edits=new MixedReceipt[n];
        final int[] sent=new int[n];
        final List<Future<?>> jobs=new ArrayList<>();
        final Histogram dispatch=new Histogram(), accepted=new Histogram(), pickup=new Histogram();
        int history,roads,initialRoads,request;
        volatile String diagnostic="";

        void probe(int i,MixedReceipt receipt,String reason){
            if(receipt==null || (receipt.diagnosed && reason.equals("slow")))return;
            receipt.diagnosed=true;
            var info=new TreeMap<String,Object>();
            info.put("reason",reason);
            info.put("editor",i);
            info.put("ordinal",receipt.completed);
            info.put("type",receipt.type());
            info.put("elapsedMs",(nanoTime()-receipt.due())/1e6);
            info.put("dispatchLagMs",receipt.sent==0?-1:(receipt.sent-receipt.due())/1e6);
            info.put("ackMs",receipt.accepted==0?-1:(receipt.accepted-receipt.due())/1e6);
            info.put("reads",receipt.reads);
            info.put("readAgeMs",MixedHost.age(receipt.lastRead));
            info.put("gc",MixedHost.gc());
            info.put("relayMaxLagMs",relay.maxLag/1e6);
            try{
                if(phones[i]!=null){
                    var p=phones[i];
                    info.put("phoneSlot",((List<?>)p.previous.get("inventory")).get(0));
                    info.put("phoneCell",p.cell());
                    info.put("phoneDrops",((List<?>)p.previous.get("drops")).size());
                    info.put("gateway",gateway.command("probe "+i));
                }else{
                    info.put("desktopCell",cells[i]);
                    info.put("desktopInventory",desktop[i].inventory.countType(Blocks.STONE));
                }
                info.put("server",server.command("probe "+i));
            }catch(Exception e){info.put("probeError",e.getClass().getSimpleName());}
            diagnostic=Json.write(info);
            System.err.println("Mixed diagnostic "+Json.write(info));
        }

        void phone(int i,int seconds,long start)throws Exception{
            var p=phones[i];
            int offset=3+i/64;
            var r=i%64==0?new MixedReceipt(start+100_000_000L*offset+i*90_000_000L/n,seconds):null;
            try{
                for(int tick=0;tick<seconds*10 || r!=null && !r.done();tick++){
                    long due=start+100_000_000L*tick+i*90_000_000L/n;
                    until(due);
                    boolean scheduled=tick<seconds*10;
                    if(scheduled){
                        long before=nanoTime();
                        p.move(pose(i,0,tick*2));
                        synchronized(moves){phoneLag.add(before-due);moves.add(nanoTime()-before);}
                    }
                    // Continue sending scheduled moves while a pickup is outstanding.
                    // Reuse periodic reads. Only read again, never replay the mutation.
                    boolean periodic=scheduled && tick%15==i%15;
                    if(periodic || r!=null && r.pending()){
                        long before=nanoTime();
                        p.state();
                        if(periodic)synchronized(states){states.add(nanoTime()-before);}
                        if(r!=null && r.pending()){
                            r.reads++;
                            r.lastRead=nanoTime();
                            observePhone(i,r,p);
                        }
                    }
                    // Use the scheduled tick, not current wall time, for eligibility.
                    // A delayed worker still owes every intervening move and edit.
                    if(r!=null && r.ready(due)){
                        r.dispatch(nanoTime());
                        p.edit(r.type());
                        r.accepted=nanoTime();
                        observePhone(i,r,p);
                    }
                }
            }catch(Exception | AssertionError failure){
                probe(i,r,"failure");
                throw failure;
            }
        }

        void observePhone(int i,MixedReceipt r,MixedPhone p){
            int slotCount=p.count();
            var inventory=(List<?>)p.previous.get("inventory");
            for(int j=1;j<inventory.size();j++)
                check((double)((List<?>)inventory.get(j)).get(1)==0,"unexpected inventory slot");
            long now=nanoTime(),due=r.due(),ack=r.accepted,send=r.sent;
            boolean breaking=r.type()==Blocks.AIR;
            if(now-due>=900_000_000L)probe(i,r,"slow");
            if(r.observe(now,p.cell(),slotCount,((List<?>)p.previous.get("drops")).isEmpty())){
                synchronized(actions){
                    dispatch.add(send-due);
                    accepted.add(ack-due);
                    if(breaking)pickup.add(now-ack);
                    actions.add(now-due);
                }
            }
        }

        void receive(){
            for(int i:desks){
                poll(i);
                var r=edits[i];
                if(r==null || !r.pending())continue;
                try{
                    long now=nanoTime();
                    if(now-r.due()>=900_000_000L)probe(i,r,"slow");
                    if(r.accepted==0){
                        if(desktop[i].pending(new Protocol.Edit(base(i),HEIGHT,100,0))){
                            check(now-r.due()<=MixedReceipt.DEADLINE,"desktop receipt timeout");
                            continue;
                        }
                        check(desktop[i].lastEditAccepted(),"desktop edit rejected");
                        r.accepted=now;
                        clicks.add(now-r.due());
                    }
                    r.observe(now,cells[i],desktop[i].inventory.countType(Blocks.STONE),desktop[i].drops.isEmpty());
                }catch(AssertionError e){probe(i,r,"failure");throw e;}
            }
        }

        void dispatchDesktop(int i,long due){
            var r=edits[i];
            if(r==null || !r.ready(due))return;
            var c=desktop[i];
            int type=r.type();
            check(cells[i]!=type && c.inventory.countType(Blocks.STONE)==(type==0?0:1),"desktop inventory");
            r.dispatch(nanoTime());
            check(c.edit(new Protocol.Edit(base(i),HEIGHT,100,type),pose(i,c.id,sent[i]),0),"edit");
        }

        void step(int i,int tick,long due){
            var c=desktop[i];
            int seq=tick+1;
            var next=pose(i,c.id,seq);
            long now=nanoTime();
            lag.add(now-due);
            stamp[i][seq%256]=now;
            check(c.offerMove(next),"desktop send");
            sent[i]++;
            dispatchDesktop(i,due);
            if(tick>=20){
                int other=i/16*16+(i%16==14?15:14);
                var peer=c.remotePlayers.get(desktop[other].id);
                check(peer!=null,"missing peer");
                double yaw=peer.sample(now).yaw();
                int a=(int)yaw,b=(int)Math.ceil(yaw);
                check(a>0 && b<=sent[other] && sent[other]-a<256,"sequence");
                long t=stamp[other][a%256];
                poseAge.add(now-t-(long)((stamp[other][b%256]-t)*(yaw-a)));
            }
        }
        void cityWork(int tick,boolean warm){
            var c=desktop[15];
            if(tick==20){
                initialRoads=c.city.roads().size();
                int z=24,x=warm?44:60;
                check(c.cityCommand(new CityCommand(CityCommand.ROAD,1,
                        List.of(new Polygon.Point(x,z),new Polygon.Point(x+16,z))),reply->{check(reply.contains(" built:"),"paving rejected");roads++;}),"road");
            }
            if(tick%100==40){
                if(history>0)check(c.historyReply!=null && c.historyReply.request()==request,"history receipt");
                history++;request++;
                check(c.historyQuery(new HistoryWire.Request(null,request,List.of("population.total"),0,30,1,100)),"history");
            }
        }

        void run(boolean warm,int seconds)throws Exception{
            request=warm?0:1000;
            String phase=warm?"warmup":"steady";
            var process=new TrialStats();
            process.process();
            server.command("start");
            log(phase+"Start",gateway.command("start"));
            relay.delay=new Histogram();
            long start=nanoTime()+50_000_000L;
            for(int i:desks)if(i%64==16)
                edits[i]=new MixedReceipt(start+(i/64+4)*50_000_000L+(i%4)*12_500_000L,seconds);
            for(int i:mobiles)jobs.add(pool.submit(()->{phone(i,seconds,start);return null;}));
            for(int tick=0;tick<seconds*20;tick++){
                for(int cohort=0;cohort<4;cohort++){
                    long due=start+tick*50_000_000L+cohort*12_500_000L;
                    until(due);
                    receive();
                    for(int i:desks)if(i%4==cohort)step(i,tick,due);
                }
                if(city)cityWork(tick,warm);
                if(tick%20==0){
                    if(relay.failure!=null)throw new AssertionError("relay",relay.failure);
                    for(var job:jobs)if(job.isDone())job.get();
                }
                if(tick%1200==1199)report(phase+"Sample",process,tick/20+1);
            }
            for(var job:jobs)job.get();
            long until=nanoTime()+3_000_000_000L;
            for(;;){
                receive();
                for(int i:desks)dispatchDesktop(i,nanoTime());
                if(desks.stream().allMatch(i->(edits[i]==null || edits[i].done()) && cells[i]==Blocks.STONE
                        && desktop[i].drops.isEmpty() && desktop[i].players.size()==15
                        && desktop[i].inventory.countType(Blocks.STONE)==0))break;
                check(nanoTime()<until,"catchup");
                Thread.sleep(5);
            }
            if(city){
                var c=desktop[15];
                check(roads==1 && c.city.roads().size()>initialRoads,"paving");
                check(c.historyReply!=null && c.historyReply.request()==request,"history");
            }
            Thread.sleep(100);
            report(phase,process,seconds);
        }

        void report(String phase,TrialStats process,int seconds)throws Exception{
            var data=server.command("sample");
            data.putAll(gateway.command("sample"));
            data.put("generator",process.process());
            data.put("seconds",seconds);
            data.put("desktopEditMs",clicks.report());
            data.put("desktopLagMs",lag.report());
            data.put("nearPoseMs",poseAge.report());
            synchronized(actions){
                data.put("mobileEditMs",actions.report());
                data.put("mobileDispatchMs",dispatch.report());
                data.put("mobileAcceptedMs",accepted.report());
                data.put("pickupAfterAckMs",pickup.report());
            }
            if(!diagnostic.isEmpty())data.put("lastDiagnostic",Json.response(diagnostic));
            synchronized(states){data.put("stateMs",states.report());}
            synchronized(moves){data.put("moveMs",moves.report());data.put("mobileLagMs",phoneLag.report());}
            synchronized(relay.delay){data.put("relayLagMs",relay.delay.report());}
            data.put("history",history);
            data.put("historyId",request);
            data.put("minCells",mobiles.stream().mapToInt(i->phones[i].minCells).min().orElseThrow());
            data.put("minBaselineBytes",mobiles.stream().mapToInt(i->phones[i].minBaseline).min().orElseThrow());
            data.put("roads",roads);
            if(city){
                data.put("newRoadCells",desktop[15].city.roads().size()-initialRoads);
                data.put("historyReplyId",desktop[15].historyReply.request());
            }
            log(phase,data);
        }
    }

    void waitFor(int count)throws Exception{
        long end=nanoTime()+10_000_000_000L;
        for(;;){
            var status=server.command("count");
            if(Json.integer(status,"sessions")==count && Json.integer(status,"writers")==count)return;
            check(nanoTime()<end,"active count");
            Thread.sleep(20);
        }
    }
    void verify()throws Exception{
        var authority=server.command("verify");
        var p=phones[0];
        p.state();
        check(p.cell()==0 && p.count()==1 && authority.get("slots").equals(p.previous.get("inventory"))
                && ((List<?>)p.previous.get("drops")).isEmpty(),"rejoin");
        poll(15);
        check(cells[15]==0 && desktop[15].drops.isEmpty(),"observer");
    }

    void run(boolean fresh)throws Exception{
        try(var host=server=new Host(game,fresh?"seed":"reload")){
            var info=host.read().split(" ");
            pin=info[1];
            try(var network=relay=new TrialRelay(Integer.parseInt(info[0]),n+1,32)){
                relay.rotateLast=true;
                relay.prepareFault=true;
                try(var adapter=gateway=new Host("gateway",""+relay.ports[n])){
                    port=Integer.parseInt(adapter.read());
                    if(fresh){
                        admit();
                        new Window().run(true,full?600:30);
                        new Window().run(false,full?7200:30);
                        relay.stall=true;
                        long end=nanoTime()+3_000_000_000L;
                        while(nanoTime()<end){keep=0;drain(n);Thread.sleep(50);}
                        waitFor(n);
                        check(relay.sawStall,"reader never blocked");
                        desktop[63].close();desktop[63]=null;
                        waitFor(n-1);
                        phones[0].edit(0);
                        Thread.sleep(400);
                        verify();
                        phones[0].logout(true);
                        waitFor(n-2);
                        join(0,false);
                        verify();
                        log("rejoin",Map.of("oldTokenStatus",401,"stalledSeconds",3,"blocked",relay.sawStall,"observer",true,"slots",36));
                    }else{
                        join(15,false);
                        join(0,false);
                        verify();
                        log("restart",Map.of("observer",true,"slots",36));
                    }
                    for(var p:phones)if(p!=null)p.logout(false);
                    for(var c:desktop)if(c!=null)c.close();
                    waitFor(0);
                    host.command("save");
                    log("drain",Map.of("server",host.command("count"),"gateway",adapter.command("sample")));
                    Arrays.fill(desktop,null);
                    Arrays.fill(phones,null);
                }
            }
        }
    }

    public static void main(String[] args)throws Exception{
        var trial=new MixedTrial(args);
        try{
            log("run",Map.of("mode",args[0],"game",args[1],"n",trial.n,"mobile",trial.mobiles.size(),"seed",SEED,
                    "fixture",fixture(trial.n).size(),"jdk",Runtime.version().toString()));
            trial.run(true);
            trial.run(false);
            log("complete",Map.of("game",args[1],"n",trial.n));
        }finally{
            trial.pool.shutdownNow();
            try(var paths=Files.walk(trial.root)){
                for(var p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);
            }
        }
    }
}
