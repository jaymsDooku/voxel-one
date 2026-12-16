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
    final Histogram receipt=new Histogram();
    final long[] issued=new long[256];
    final Histogram lag=new Histogram(),mobileLag=new Histogram(),http=new Histogram();
    final PlazaSight phoneView=new PlazaSight(),glView=new PlazaSight();
    final int[] builder=new int[64],pending=new int[256];
    int edits,blocked,pickups;
    long start;

    Plaza(String count)throws IOException{
        super(new String[]{"plaza","sandbox",count});
        check(WARM>=4 && WARM<=600 && SECONDS>=8 && SECONDS<=300 && SECONDS%2==0,"timing");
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
            if(tick%10==2*(i%5)){
                long before=nanoTime();
                p.state();
                long end=nanoTime();
                if(tick>=WARM*20)synchronized(http){
                    http.add(end-before);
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
            receipt.add(nanoTime()-issued[i]);
            edits++;pickups+=count;
        }else blocked++;
        pending[i]=0;
    }
    void step(int i,int tick,long due){
        var c=desktop[i];
        var pose=pose(i,c.id,tick+1);
        long now=nanoTime();
        times[i].set(tick+1,now);
        if(tick>=WARM*20)lag.add(now-due);
        check(c.offerMove(pose),"send");
        if(i!=builder[i/4])return;
        checkReceipt(i);
        int elapsed=tick-WARM*20-(i/4)%8;
        if(elapsed<0)return;
        int phase=elapsed%40;
        if(phase!=0 && phase!=12 && phase!=20)return;
        check(pending[i]==0,"late receipt "+i+" "+pending[i]+" at "+elapsed);
        if(phase==12){
            check(desktop[i^1].inventory.countType(Blocks.STONE)==0,"double pickup");
        }
        issued[i]=due;
        pending[i]=phase==0?1:phase==12?3:2;
        int dx=phase==12?(i%4==0?1:-1):0;
        check(c.edit(new Protocol.Edit(x(i)+dx,HEIGHT,z(i),phase==0?0:Blocks.STONE),pose,0),"edit");
    }
    void workload(PlazaRender render)throws Exception{
        var jobs=new ArrayList<Future<?>>();
        for(int i:mobiles)phones[i].open(port);
        for(int i=0;i<n;i+=4)builder[i/4]=desktop[i].id<desktop[i+1].id?i:i+1;
        start=nanoTime()+200_000_000L;
        for(int i:mobiles)jobs.add(pool.submit(()->{phone(i);return null;}));
        for(int tick=0;tick<TOTAL;tick++){
            long due=start+tick*50_000_000L;
            until(due);
            if(tick==WARM*20){server.command("begin");relay.delay=new Histogram();}
            if(tick%20==0)for(var job:jobs)if(job.isDone())job.get();
            for(int i:desks)poll(i);
            for(int i:desks)step(i,tick,due);
            render.frame(this,tick,tick>=WARM*20);
            check(relay.failure==null,"relay");
        }
        until(start+TOTAL*50_000_000L);
        for(var job:jobs)job.get();
        var data=server.command("work");
        waitFor(n);
        drain(n);
        for(int i:desks){
            checkReceipt(i);
            check(pending[i]==0 && cells[i]==Blocks.STONE && desktop[i].inventory.countType(Blocks.STONE)==0,"final receipt");
        }
        check(edits==n/4*SECONDS && blocked==edits/2 && pickups==blocked,"accounting");
        data.put("final",server.command("final"));
        data.put("sessions",server.command("count"));
        data.put("receiptMs",receipt.report());
        data.put("edits",edits);data.put("blocked",blocked);data.put("pickupsWon",pickups);
        data.put("desktopLagMs",lag.report());data.put("phoneLagMs",mobileLag.report());
        data.put("stateMs",http.report());data.put("relayLagMs",relay.delay.report());
        data.put("desktop",glView.report());data.put("phone",phoneView.report());
        data.put("graphics",render.report());
        data.put("elapsedMs",(nanoTime()-start-WARM*1_000_000_000L)/1e6);
        render.capture(this);
        data.put("hiddenBlock",n>64 && hiddenBlock());
        data.put("restored",server.command("final"));
        log("plaza",data);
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
                "jdk",Runtime.version().toString(),"rttMs",50));
        try(var host=server=new Host(game,"plaza"+n)){
            var info=host.read().split(" ");
            pin=info[1];
            try(var network=relay=new TrialRelay(Integer.parseInt(info[0]),n+1,32,25_000_000)){
                relay.rotateLast=true;
                try(var adapter=gateway=new Host("gateway",""+relay.ports[n])){
                    port=Integer.parseInt(adapter.read());
                    waves();
                    log("admit",Map.of("desktopMs",loginD.report(),"mobileMs",loginM.report()));
                    try(var render=new PlazaRender(desktop[0])){workload(render);}
                    for(int i:mobiles)phones[i].logout(false);
                    for(int i:desks)desktop[i].close();
                    waitFor(0);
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
