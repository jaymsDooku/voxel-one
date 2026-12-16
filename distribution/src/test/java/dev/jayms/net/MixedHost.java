package dev.jayms.net;

import dev.jayms.net.city.*;
import dev.jayms.net.mobile.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static dev.jayms.net.BaselineHost.*;

/** Private subprocess control on inherited pipes only. */
public final class MixedHost {
    static final PrintStream out=System.out;
    static final BufferedReader in=new BufferedReader(new InputStreamReader(System.in));
    static final Path save=Path.of("world.dat");

    // Sample only the isolated fixture on a slow or failed edit. No tokens, names
    // or raw game data appear in the trace. All ages use the emitting JVM clock.
    static Map<String,Long> gc(){
        long total=0, end=-1, duration=-1;
        for(var bean:java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()){
            total+=Math.max(0,bean.getCollectionTime());
            if(bean instanceof com.sun.management.GarbageCollectorMXBean collector){
                var info=collector.getLastGcInfo();
                if(info!=null && info.getEndTime()>end){
                    end=info.getEndTime();
                    duration=info.getDuration();
                }
            }
        }
        long uptime=java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime();
        return Map.of("totalMs",total,"lastDurationMs",duration,"lastAgeMs",end<0?-1:uptime-end);
    }
    static double age(long stamp){return stamp==0?-1:(System.nanoTime()-stamp)/1e6;}

    static final class Delivery implements MultiplayerServer.Streams {
        final PlazaMetrics metrics=new PlazaMetrics();
        public void crowd(WorldOwner.Window window,CrowdWork.Sample sample){metrics.add(window,sample);}
        private final Map<Integer,Long> inventory=new ConcurrentHashMap<>(), edit=new ConcurrentHashMap<>();
        public void flushed(int id, Outbox.Frame frame){
            if(frame.family()==ServerMetrics.Family.INVENTORY)inventory.put(id,System.nanoTime());
            if(frame.family()==ServerMetrics.Family.EDIT_RESULT)edit.put(id,System.nanoTime());
        }
        Map<String,Object> inspect(MultiplayerServer server,int i)throws Exception{
            var report=new TreeMap<String,Object>();
            server.inspect(() -> {
                var inventories=(Map<?,?>)field(server,"inventories");
                var holders=new TreeMap<Integer,Integer>();
                for(int j=i;j<i+16;j++){
                    var inv=(Inventory)inventories.get("mixed"+j);
                    if(inv!=null && inv.countType(Blocks.STONE)>0)holders.put(j,inv.countType(Blocks.STONE));
                }
                report.put("holders",holders);
                int x=MixedTrial.base(i);
                var world=(WorldVoxels)field(server,"voxels");
                report.put("cell",world.type(x,HEIGHT,100));
                var drops=new ArrayList<>();
                for(Object raw:((Map<?,?>)field(server,"drops")).values()){
                    ItemDrop drop=(ItemDrop)raw;
                    if(Math.abs(drop.x()-x)<8)drops.add(List.of(drop.x(),drop.y(),drop.z(),drop.count()));
                }
                report.put("drops",drops);
                report.put("tickAgeMs",age((long)field(server,"lastTick")));
                for(Object peer:((Map<?,?>)field(server,"peers")).values()){
                    if(!("mixed"+i).equals(field(peer,"name")))continue;
                    var pose=(Protocol.Pose)field(peer,"pose");
                    report.put("pose",List.of(pose.x(),pose.y(),pose.z()));
                    report.put("inventoryFlushAgeMs",age(inventory.getOrDefault(pose.id(),0L)));
                    report.put("editFlushAgeMs",age(edit.getOrDefault(pose.id(),0L)));
                }
            return null;
            });
            var stats=server.metricsSnapshot();
            report.put("pendingMs",stats.backlog().oldestPendingNanos()/1e6);
            report.put("tickCount",stats.activity().get(ServerMetrics.Operation.TICK).work().completed());
            report.put("gc",gc());
            return report;
        }
    }

    static Map<String,Object> phone(MobileGateway gateway,int i)throws Exception{
        var result=new TreeMap<String,Object>();
        result.put("gc",gc());
        result.put("http",gateway.metrics());
        for(var session:((Map<?,?>)field(gateway,"sessions")).values()){
            var client=(MultiplayerClient)field(session,"client");
            if(!client.username.equals("mixed"+i))continue;
            synchronized(session){
                result.put("stones",client.inventory.countType(Blocks.STONE));
                result.put("drops",client.drops.size());
                result.put("connected",client.connected());
                result.put("events",((Queue<?>)field(client,"events")).size());
                result.put("outgoing",((Queue<?>)field(client,"outgoing")).size());
            }
        }
        return result;
    }

    static void gateway(SessionProfile profile,int port) throws Exception {
        var target=new MobileGateway.Target(HOST,port,in.readLine());
        try(var adapter=new MobileGateway(0,target,target,profile)){
            adapter.start();
            out.println(adapter.port());
            var process=new TrialStats();
            for(String line;(line=in.readLine())!=null;){
                if(line.equals("stop"))return;
                if(line.startsWith("probe ")){
                    out.println(Json.write(phone(adapter,Integer.parseInt(line.substring(6)))));
                    continue;
                }
                if(line.equals("start"))process=new TrialStats();
                out.println(Json.write(Map.of("gateway",process.process(),"http",adapter.metrics())));
            }
        }
    }

    static Object field(Object server,String name) throws IOException {
        try {
        var f=server.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(server);
        } catch (ReflectiveOperationException e) { throw new IOException(e); }
    }

    static void checkWorld(MultiplayerServer server) throws Exception {
        out.println(server.inspect(() -> {
            var inv=(Inventory)((Map<?,?>)field(server,"inventories")).get("mixed0");
            var world=(WorldVoxels)field(server,"voxels");
            if(world.type(MixedTrial.base(0),HEIGHT,100)!=0 || inv.countType(Blocks.STONE)!=1
                    || !((Map<?,?>)field(server,"drops")).isEmpty()) throw new AssertionError("authority");
            var slots=new ArrayList<>();
            for(int i=0;i<36;i++)slots.add(List.of(inv.type(i),inv.count(i)));
            return Json.write(Map.of("slots",slots,"cell",0,"drops",0));
        }));
    }

    public static void main(String[] args) throws Exception {
        System.setOut(System.err);
        var profile=SessionProfile.parse("mixed"+args[1]);
        if(args[0].equals("gateway")){gateway(profile,Integer.parseInt(args[2]));return;}
        boolean city=args[0].equals("city");
        if(args[2].equals("seed"))seed(save,false,MixedTrial.fixture(profile.capacity));
        if(args[2].startsWith("plaza"))seed(save,false,Plaza.fixture(Integer.parseInt(args[2].substring(5))));
        var tls=SecureTransport.server(Path.of("tls"));
        var accounts=new AccountStore(Path.of("accounts.dat").toAbsolutePath());
        var delivery=new Delivery();
        try(var server=new MultiplayerServer(HOST,0,save,accounts,tls.context(),SEED,
                city?GameConfig.cityGame():GameConfig.sandbox(),ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,
                delivery,profile,Subscriptions.Mode.FILTER)){
            AdmissionStage.background(()->{
                try{server.run();}catch(IOException e){throw new UncheckedIOException(e);}
            });
            var commands=new LinkedBlockingQueue<String>();
            AdmissionStage.background(()->{
                try{for(String line;(line=in.readLine())!=null;)commands.add(line);}
                catch(IOException ignored){}finally{commands.add("stop");}
            });
            out.println(server.port()+" "+tls.fingerprint());
            var monitor=new SustainedHost(server);
            for(;;){
                String line=commands.poll(20,TimeUnit.MILLISECONDS);
                monitor.sample();
                if(line==null)continue;
                if(line.startsWith("probe ")){
                    out.println(Json.write(delivery.inspect(server,Integer.parseInt(line.substring(6)))));
                    continue;
                }
                switch(line){
                    case "stop" -> {return;}
                    case "save" -> {server.persist();out.println("{}");}
                    case "begin" -> {delivery.metrics.begin();out.println("{}");}
                    case "backlog" -> {
                        var snapshot=server.metricsSnapshot();
                        var backlog=snapshot.backlog();
                        var result=new TreeMap<String,Object>();
                        result.put("queued",backlog.queued());
                        result.put("writing",backlog.writing());
                        result.put("pendingMs",backlog.oldestPendingNanos()/1e6);
                        result.put("bytes",backlog.outstandingBytes());
                        result.put("active",snapshot.activeSessions());
                        result.put("receivedBlocks",SustainedHost.count(snapshot,ServerMetrics.Family.BLOCK));
                        result.put("receivedAcks",SustainedHost.count(snapshot,ServerMetrics.Family.CHUNK_ACK));
                        result.put("repairs",SustainedHost.count(snapshot,ServerMetrics.Family.CHUNK_REQUEST));
                        result.put("chunkBytes",snapshot.sent().get(ServerMetrics.Family.CHUNK_PAGE).bytes());
                        result.put("transport",Objects.toString(server.transportFailure(),"NONE"));
                        var rejected=new TreeMap<String,Long>();
                        snapshot.rejected().forEach((key,value)->{if(value>0)rejected.put(key.name(),value);});
                        result.put("rejected",rejected);
                        out.println(Json.write(result));
                    }
                    case "work" -> out.println(Json.write(delivery.metrics.end()));
                    case "final" -> out.println(Json.write(Plaza.verifyWorld(server,Integer.parseInt(args[2].substring(5)))));
                    case "verify" -> checkWorld(server);
                    case "start" -> {monitor=new SustainedHost(server);out.println("{}");}
                    case "sample" -> out.println(Json.write(monitor.report()));
                    case "count" -> out.println(Json.write(Map.of("sessions",server.metricsSnapshot().reservedSessions(),
                            "writers",server.writerCount())));
                    default -> throw new AssertionError();
                }
            }
        }
    }
}
