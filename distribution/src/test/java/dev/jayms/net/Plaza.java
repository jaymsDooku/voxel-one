package dev.jayms.net;

import dev.jayms.net.mobile.Json;
import dev.jayms.net.TrialStats.Histogram;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static dev.jayms.net.AdmissionStage.check;
import static dev.jayms.net.BaselineHost.*;
import static java.lang.System.nanoTime;

/** Single-owner Sandbox market. Dedicated temporary accounts and world, loopback only. */
public final class Plaza extends MixedTrial {
    static final int WARM=Integer.getInteger("plaza.warm",10), SECONDS=Integer.getInteger("plaza.seconds",30);
    static final int TOTAL=(WARM+SECONDS)*20;
    // At x < 128 a float ULP is at most 2^-17. Preserve unique transmitted values
    // and keep the body at least .05 clear of the target, even after 900 seconds.
    static final int SCALE=Math.min(131072,Integer.highestOneBit(TOTAL*8-1)*2);
    final AtomicLongArray[] times=new AtomicLongArray[256];
    // Keep individual millisecond bins even if diagnostic settlement takes minutes.
    static Histogram longHistogram(){return new Histogram(400_000);}
    final Histogram receipt=longHistogram();
    final long[] issued=new long[256];
    final Histogram lag=new Histogram(),mobileLag=new Histogram(),http=new Histogram();
    int busy,limited,unavailable,busyWarm,observerMiss,reads;
    final PlazaSight held=new PlazaSight();
    final PlazaSight phoneView=new PlazaSight(),glView=new PlazaSight();
    final int[] builder=new int[64],pending=new int[256];
    static final boolean STRESS="1".equals(System.getenv("PLAZA_STRESS"));
    static final int HEIGHT=STRESS?84:80, OBSERVER=2, DESKTOP_HZ=Integer.getInteger("plaza.hz",20);
    final int[] nextAction=new int[256];
    final Histogram observerLag=new Histogram();
    int edits,blocked,pickups,late,lateBreak,lateCollision,latePlacement;
    volatile int driverTicks,observerTicks;
    String stage="admission";
    long desktopEnd;
    int confirmedAtDriverEnd;
    long start;

    Plaza(String count)throws IOException{
        super(new String[]{"plaza","sandbox",count});
        check(WARM>=4 && WARM<=600 && SECONDS>=8 && SECONDS<=300 && SECONDS%2==0,"timing");
        check(DESKTOP_HZ==10 || DESKTOP_HZ==20,"frequency");
        desks.clear();mobiles.clear();
        for(int i=0;i<n;i++){
            (i%4==3 && i/4%5!=4?mobiles:desks).add(i);
            times[i]=new AtomicLongArray(TOTAL+1);
        }
    }
    int capacity(){return 256;}
    // First sixteen stalls fill the center. The rest extend out across the seam.
    static final List<Integer> layout=new ArrayList<>();
    static {
        for(int j=0;j<64;j++)layout.add(j);
        layout.sort(Comparator.comparingInt(j->Math.max(Math.abs(2*(j%8)-7),Math.abs(2*(j/8)-7))));
    }
    static int axis(int a){return 96+new int[]{-29,-21,-10,-4,2,8,20,28}[a];}
    static int x(int i){return axis(layout.get(i/4)%8);}
    static int z(int i){return axis(layout.get(i/4)/8);}
    static Protocol.Pose pose(int i,int id,int seq){
        int k=i%4;
        return new Protocol.Pose(id,x(i)+.5f+(k==0?-1: k==1?1:0)+(float)seq/SCALE,
                HEIGHT+.01f,z(i)+.5f+(k==2?-2.4f:k==3?2.4f:0),seq%360,0);
    }
    static List<Protocol.Edit> fixture(int n){
        var cells=new ArrayList<Protocol.Edit>();
        for(int a=46;a<=146;a++)for(int b=46;b<=146;b++)
            cells.add(new Protocol.Edit(a,HEIGHT-1,b,Blocks.STONE));
        for(int i=0;i<n;i+=4)cells.add(new Protocol.Edit(x(i),HEIGHT,z(i),Blocks.STONE));
        return cells;
    }
    static Map<String,Object> verifyWorld(MultiplayerServer server,int n){
        return server.inspect(()->{
            var world=(WorldVoxels)MixedHost.field(server,"voxels");
            var inv=(Map<?,?>)MixedHost.field(server,"inventories");
            check(((Map<?,?>)MixedHost.field(server,"drops")).isEmpty(),"stray drops");
            for(int i=0;i<n;i++){
                check(world.type(x(i),HEIGHT,z(i))==Blocks.STONE,"final stall");
                check(((Inventory)inv.get("mixed"+i)).countType(Blocks.STONE)==0,"duplicate");
            }
            return Map.of("cells",n/4,"inventories",n);
        });
    }
    void apply(int i,Protocol.Edit e){
        if(e.x()==x(i) && e.y()==HEIGHT && e.z()==z(i))cells[i]=e.type();
    }
    void poll(int i){
        var c=desktop[i];
        c.poll(p->{if(p.chunkX()==x(i)>>4 && p.chunkZ()==z(i)>>4 && p.chunkY()==HEIGHT>>4)cells[i]=-1;},
                e->apply(i,e));
        check(c.connected(),"lost "+i+" "+c.status());
    }
    void join(int i,boolean register)throws Exception{
        long before=nanoTime();
        times[i].set(0,before);
        if(mobiles.contains(i)){
            var p=phones[i]=new MixedPhone(port,i);
            p.login(game,password,true,capacity());
            p.move(pose(i,0,0));p.state();
            synchronized(loginM){loginM.add(nanoTime()-before);}
        }else{
            var c=desktop[i]=new MultiplayerClient(HOST,relay.ports[i],"mixed"+i,password.toCharArray(),true,pin);
            check(c.sessionLimit==capacity(),"wrong capacity");
            // The westernmost stalls can already be covered by the login baseline.
            c.initialEdits.forEach(e->apply(i,e));
            c.move(pose(i,c.id,0));
            while(!c.covers(x(i),z(i)) || cells[i]!=Blocks.STONE){
                poll(i);Thread.sleep(5);
                check(nanoTime()-before<15_000_000_000L,"spawn "+i+" cell "+cells[i]+" covered "+c.covers(x(i),z(i)));
            }
            synchronized(loginD){loginD.add(nanoTime()-before);}
        }
    }
    void drain(int limit){
        boolean send=nanoTime()>keep;
        if(send)keep=nanoTime()+1_000_000_000L;
        for(int i:desks)if(i<limit){
            poll(i);
            if(send)desktop[i].move(pose(i,desktop[i].id,start==0?0:TOTAL));
        }
    }
    void phone(int i)throws Exception{
        var p=phones[i];
        for(int tick=0;tick<TOTAL;tick+=2){
            long due=start+tick*50_000_000L+i*90_000_000L/n;
            until(due);
            long now=nanoTime();
            times[i].set(tick+1,now);
            p.move(pose(i,0,tick+1));
            if(tick>=WARM*20)synchronized(mobileLag){mobileLag.add(now-due);}
            // Same cadence as GameController, except for one faster probe.
            if(i==7 && tick>=WARM*20)held.phone(this,p,nanoTime());
            int period=i==3?5:15;
            if((tick/2)%period==i%period){
                long before=nanoTime();
                try{p.state();}
                catch(MixedPhone.BusyRead refusal){
                    synchronized(http){
                        if(tick<WARM*20)busyWarm++;
                        else{
                            reads++;
                            if(refusal.status==429)limited++;
                            else if(refusal.status==409)unavailable++;
                            else busy++;
                            if(i==3)observerMiss++;
                        }
                    }
                    continue;
                }
                long end=nanoTime();
                if(tick>=WARM*20)synchronized(http){
                    reads++;http.add(end-before);
                    if(i==3)phoneView.phone(this,p,end);
                }
            }
        }
    }
    void checkReceipt(int i){
        if(pending[i]==0)return;
        var c=desktop[i];
        if(c.editPending())return;
        boolean collision=pending[i]==3;
        check(c.lastEditAccepted()!=collision,"wrong edit decision "+i+" "+pending[i]);
        if(!collision){
            int count=pending[i]==1?1:0;
            if(cells[i]!=(count==1?0:Blocks.STONE) || c.inventory.countType(Blocks.STONE)!=count)return;
            edits++;pickups+=count;
        }else blocked++;
        long observed=nanoTime();
        if(!collision)receipt.add(observed-issued[i]);
        int budget=switch(pending[i]){case 1->12;case 3->8;default->20;};
        if(observed>issued[i]+budget*50_000_000L){
            late++;
            if(pending[i]==1)lateBreak++;
            else if(collision)lateCollision++;
            else latePlacement++;
        }
        pending[i]=0;
    }
    void step(int i,int tick,long due){
        var c=desktop[i];
        var pose=pose(i,c.id,tick+1);
        long now=nanoTime();
        times[i].set(tick+1,now);
        if(tick>=WARM*20)(i==OBSERVER?observerLag:lag).add(now-due);
        if(DESKTOP_HZ==20 || tick%2==1)check(c.offerMove(pose),"send");
        if(i!=builder[i/4])return;
        dispatch(i,tick,pose);
    }

    // Retain the original due time even when the preceding receipt is late.
    // Never resubmit a pending action. Record every missed dependency deadline.
    void dispatch(int i,int tick,Protocol.Pose pose){
        var c=desktop[i];
        checkReceipt(i);
        int ordinal=nextAction[i];
        if(ordinal>=SECONDS/2*3 || pending[i]!=0)return;
        int phase=switch(ordinal%3){case 0->0;case 1->12;default->20;};
        int target=WARM*20+(i/4)%(STRESS?8:20)+ordinal/3*40+phase;
        if(tick<target)return;
        nextAction[i]++;
        long due=start+target*50_000_000L;
        if(phase==12){
            check(desktop[i^1].inventory.countType(Blocks.STONE)==0,"double pickup");
        }
        issued[i]=due;
        pending[i]=phase==0?1:phase==12?3:2;
        int dx=phase==12?(i%4==0?1:-1):0;
        check(c.edit(new Protocol.Edit(x(i)+dx,HEIGHT,z(i),phase==0?0:Blocks.STONE),pose,0),"edit");
    }
    // Each driver keeps polling its own clients if another class finishes
    // late. A heartbeat repeats the final pose and never replays an edit.
    void keepAlive(int i,boolean heartbeat){
        poll(i);
        checkReceipt(i);
        if(heartbeat)check(desktop[i].offerMove(pose(i,desktop[i].id,TOTAL)),"heartbeat");
    }

    void workload(PlazaRender render)throws Exception{
        stage="workload";
        var jobs=new ArrayList<Future<?>>();
        for(int i:mobiles)phones[i].open(port);
        for(int i=0;i<n;i+=4)builder[i/4]=desktop[i].id<desktop[i+1].id?i:i+1;
        start=nanoTime()+200_000_000L;
        for(int i:mobiles)jobs.add(pool.submit(()->{phone(i);return null;}));
        var rendering=new AtomicBoolean(true);
        var drivers=pool.submit(()->{
            for(int tick=0;tick<TOTAL;tick++){
                long due=start+tick*50_000_000L;
                until(due);
                if(tick==WARM*20){server.command("begin");relay.delay=new Histogram();}
                for(int i:desks)if(i!=OBSERVER)poll(i);
                for(int i:desks)if(i!=OBSERVER)step(i,tick,due);
                driverTicks=tick+1;
            }
            desktopEnd=nanoTime();
            confirmedAtDriverEnd=edits+blocked;
            long heartbeat=desktopEnd+1_000_000_000L;
            while(rendering.get() || jobs.stream().anyMatch(job->!job.isDone())){
                boolean send=nanoTime()>=heartbeat;
                if(send)heartbeat=nanoTime()+1_000_000_000L;
                for(int i:desks)if(i!=OBSERVER)keepAlive(i,send);
                Thread.sleep(10);
            }
            return null;
        });
        // Only this thread touches the GL observer. Never make the other
        // generators wait for a buffer swap or for llvmpipe.
        for(int tick=0;tick<TOTAL;tick++){
            long due=start+tick*50_000_000L;
            until(due);
            if(tick%20==0){
                if(drivers.isDone())drivers.get();
                for(var job:jobs)if(job.isDone())job.get();
            }
            poll(OBSERVER);
            step(OBSERVER,tick,due);
            render.frame(this,tick,tick>=WARM*20);
            observerTicks=tick+1;
            check(relay.failure==null,"relay");
        }
        rendering.set(false);
        stage="generator_wait";
        long heartbeat=nanoTime()+1_000_000_000L;
        while(!drivers.isDone()){
            boolean send=nanoTime()>=heartbeat;
            if(send)heartbeat=nanoTime()+1_000_000_000L;
            keepAlive(OBSERVER,send);
            Thread.sleep(10);
        }
        drivers.get();
        until(start+TOTAL*50_000_000L);
        for(var job:jobs)job.get();
        stage="window";
        // All drivers have stopped. Observe the final responses before the
        // server report, without dispatching deferred actions until settlement.
        for(int i:desks)keepAlive(i,false);
        long observedEnd=nanoTime();
        var data=server.command("work");
        data.put("desktopHz",DESKTOP_HZ);
        data.put("driverMs",(desktopEnd-start-WARM*1_000_000_000L)/1e6);
        data.put("confirmedAtDriverEnd",confirmedAtDriverEnd);
        data.put("confirmedWhileWaiting",edits+blocked-confirmedAtDriverEnd);
        data.put("receiptCutoffMs",(observedEnd-start-WARM*1_000_000_000L)/1e6);
        data.put("outstanding",n/4*SECONDS*3/2-edits-blocked);
        data.put("observerLagMs",observerLag.report());
        data.put("receiptMs",receipt.report());
        data.put("edits",edits);data.put("blocked",blocked);data.put("pickupsWon",pickups);
        data.put("desktopLagMs",lag.report());data.put("phoneLagMs",mobileLag.report());
        data.put("reads",Map.of("attempts",reads,"busy503",busy,"limited429",limited,"unavailable409",unavailable,
                "warmMiss",busyWarm,"probeMiss",observerMiss));
        data.put("held",held.report());
        data.put("stateMs",http.report());
        synchronized(relay.delay){data.put("relayLagMs",relay.delay.report());}
        data.put("desktop",glView.report());data.put("phone",phoneView.report());
        data.put("graphics",render.report());
        data.put("elapsedMs",(nanoTime()-start-WARM*1_000_000_000L)/1e6);
        data.put("diagnostic",diagnostic());
        log("window",data);
        stage="settlement";
        data=new TreeMap<>();
        long end=nanoTime();
        boolean missed=false;
        while(edits+blocked<n/4*SECONDS*3/2 || desks.stream().anyMatch(i->cells[i]!=Blocks.STONE)){
            if(!missed && nanoTime()-end>=15_000_000_000L){
                missed=true;
                log("failedDrain",diagnostic());
            }
            if(nanoTime()-end>=90_000_000_000L){
                log("unresolved",diagnostic());
                throw new AssertionError("unresolved receipts");
            }
            drain(n);
            for(int j=0;j<n/4;j++){
                int i=builder[j];
                dispatch(i,TOTAL,pose(i,desktop[i].id,TOTAL));
            }
            Thread.sleep(10);
        }
        stage="verification";
        data.put("drainMs",(nanoTime()-end)/1e6);
        data.put("failedDrain",missed);
        waitFor(n);
        drain(n);
        for(int i:desks){
            checkReceipt(i);
            check(pending[i]==0 && cells[i]==Blocks.STONE && desktop[i].inventory.countType(Blocks.STONE)==0,"final receipt");
        }
        check(edits==n/4*SECONDS && blocked==edits/2 && pickups==blocked,"accounting");
        data.put("final",server.command("final"));
        data.put("sessions",server.command("count"));
        data.put("late",Map.of("total",late,"break",lateBreak,"placement",latePlacement,"collision",lateCollision));
        // Drain every gateway client through an additional untimed read.
        // Keep desktop connections live while the gateway scans the final floor.
        for(int i:mobiles){
            drain(n);
            phones[i].open(port); // previous keep-alive may have expired during settlement
            phones[i].state();
            check(phones[i].count()==0 && ((List<?>)phones[i].previous.get("drops")).isEmpty(),"phone settlement");
        }
        data.put("receiptMs",receipt.report());
        data.put("edits",edits);data.put("blocked",blocked);data.put("pickupsWon",pickups);
        data.put("phonesDrained",mobiles.size());
        log("measured",data);
        stage="capture";
        render.capture(this);
        stage="challenge";
        data.put("hiddenBlock",n>64 && hiddenBlock());
        data.put("restored",server.command("final"));
        log("challenge",Map.of("hiddenBlock",data.get("hiddenBlock"),"restored",data.get("restored")));
    }
    Map<String,Object> diagnostic()throws IOException{
        var report=server.command("backlog");
        int notSent=0,receiptPending=0,cell=0,inventory=0,drops=0,finished=0;
        var phases=new int[4];
        for(int j=0;j<n/4;j++){
            int i=builder[j];
            var c=desktop[i];
            notSent+=SECONDS/2*3-nextAction[i];
            if(!c.drops.isEmpty())drops++;
            if(pending[i]==0){
                if(nextAction[i]==SECONDS/2*3)finished++;
                continue;
            }
            phases[pending[i]]++;
            if(c.editPending())receiptPending++;
            else if(pending[i]!=3){
                if(cells[i]!=(pending[i]==1?0:Blocks.STONE))cell++;
                if(c.inventory.countType(Blocks.STONE)!=(pending[i]==1?1:0))inventory++;
            }
        }
        report.put("completed",edits+blocked);
        report.put("notSent",notSent);
        report.put("finishedBuilders",finished);
        report.put("pending",Map.of("break",phases[1],"placement",phases[2],"collision",phases[3]));
        report.put("receiptPending",receiptPending);
        report.put("wrongCell",cell);
        report.put("wrongInventory",inventory);
        report.put("buildersSeeingDrops",drops);
        report.put("desktopsAwaitingStone",desks.stream().filter(i->cells[i]!=Blocks.STONE).count());
        return report;
    }
    void waitEdit(int i,boolean accepted,int stones)throws Exception{
        long deadline=nanoTime()+3_000_000_000L;
        var c=desktop[i];
        do{
            drain(n);
            if(!c.editPending() && c.inventory.countType(Blocks.STONE)==stones){
                check(c.lastEditAccepted()==accepted,"hidden edit decision");
                return;
            }
            Thread.sleep(10);
        }while(nanoTime()<deadline);
        throw new AssertionError("hidden edit timeout");
    }

    // Separate untimed overlap fixture. Move a blocker into reach, behind
    // 64 closer avatars. Keep the cell empty and the builder funded.
    boolean hiddenBlock()throws Exception{
        int i=builder[0],other=i^1;
        var c=desktop[i];
        var eye=pose(i,c.id,TOTAL);
        int target=x(i)+(i==0?-3:3), targetZ=z(i)+3;
        check(c.edit(new Protocol.Edit(x(i),HEIGHT,z(i),0),eye,0),"fund");
        waitEdit(i,true,1);
        var occupied=new Protocol.Edit(target,HEIGHT,targetZ,Blocks.STONE);
        var blocker=desktop[other];
        blocker.move(new Protocol.Pose(blocker.id,target+.5f,HEIGHT+.01f,targetZ+.5f,0,0));
        int moved=0;
        for(int j:desks)if(j>=4 && moved++<64)
            desktop[j].move(new Protocol.Pose(desktop[j].id,eye.x(),eye.y(),eye.z()+2,0,0));
        long deadline=nanoTime()+5_000_000_000L;
        // Do not reset these poses during the probe.
        keep=deadline+10_000_000_000L;
        for(;;){
            drain(n);
            var p=c.players.get(blocker.id);
            long now=nanoTime();
            var poses=c.remotePlayers.values().stream().map(remote->remote.sample(now))
                    .filter(Objects::nonNull).toList();
            var view=CrowdView.select(eye,poses,true);
            if(p!=null && p.x()==target+.5f && poses.contains(p)
                    && !view.full().contains(p) && !view.simple().contains(p))break;
            check(nanoTime()<deadline,"blocker still visible");
            Thread.sleep(10);
        }
        check(c.edit(occupied,eye,0),"hidden placement");
        waitEdit(i,false,1);
        check(c.edit(new Protocol.Edit(x(i),HEIGHT,z(i),Blocks.STONE),eye,0),"restore");
        waitEdit(i,true,0);
        return true;
    }

    void run()throws Exception{
        log("run",Map.of("n",n,"mobile",mobiles.size(),"seed",SEED,"warm",WARM,"seconds",SECONDS,
                "jdk",Runtime.version().toString(),"rttMs",50,"stress",STRESS));
        try(var host=server=new Host(game,"plaza"+n)){
            var info=host.read().split(" ");
            pin=info[1];
            try(var network=relay=new TrialRelay(Integer.parseInt(info[0]),n+1,32,25_000_000)){
                relay.rotateLast=true;
                try(var adapter=gateway=new Host("gateway",""+relay.ports[n])){
                    port=Integer.parseInt(adapter.read());
                    try{
                        waves();
                        log("admit",Map.of("desktopMs",loginD.report(),"mobileMs",loginM.report()));
                        try(var render=new PlazaRender(desktop[OBSERVER])){workload(render);}
                        stage="logout";
                        for(int i:mobiles)phones[i].logout(false);
                        for(int i:desks)desktop[i].close();
                        waitFor(0);
                    }catch(Exception | AssertionError failure){
                        log("failure",PlazaFailure.describe(this,failure));
                        throw failure;
                    }
                }
            }
        }
        log("complete",Map.of("n",n));
    }
    public static void main(String[] args)throws Exception{
        var trial=new Plaza(args[0]);
        try{trial.run();}
        finally{
            trial.pool.shutdownNow();
            trial.pool.awaitTermination(5,TimeUnit.SECONDS);
            try(var paths=Files.walk(trial.root)){
                for(var p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);
            }
        }
    }
}
