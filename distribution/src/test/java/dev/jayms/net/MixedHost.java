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

    static void gateway(SessionProfile profile,int port) throws Exception {
        var target=new MobileGateway.Target(HOST,port,in.readLine());
        try(var adapter=new MobileGateway(0,target,target,profile)){
            adapter.start();
            out.println(adapter.port());
            var process=new TrialStats();
            for(String line;(line=in.readLine())!=null;){
                if(line.equals("stop"))return;
                if(line.equals("start"))process=new TrialStats();
                out.println(Json.write(Map.of("gateway",process.process(),"http",adapter.metrics())));
            }
        }
    }

    static Object field(MultiplayerServer server,String name) throws Exception {
        var f=MultiplayerServer.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(server);
    }

    static void checkWorld(MultiplayerServer server) throws Exception {
        synchronized(server){
            var inv=(Inventory)((Map<?,?>)field(server,"inventories")).get("mixed0");
            var world=(WorldVoxels)field(server,"voxels");
            if(world.type(MixedTrial.base(0),HEIGHT,100)!=0 || inv.countType(Blocks.STONE)!=1
                    || !((Map<?,?>)field(server,"drops")).isEmpty()) throw new AssertionError("authority");
            var slots=new ArrayList<>();
            for(int i=0;i<36;i++)slots.add(List.of(inv.type(i),inv.count(i)));
            out.println(Json.write(Map.of("slots",slots,"cell",0,"drops",0)));
        }
    }

    public static void main(String[] args) throws Exception {
        System.setOut(System.err);
        var profile=SessionProfile.parse("mixed"+args[1]);
        if(args[0].equals("gateway")){gateway(profile,Integer.parseInt(args[2]));return;}
        boolean city=args[0].equals("city");
        if(args[2].equals("seed"))seed(save,false,MixedTrial.fixture(profile.capacity));
        var tls=SecureTransport.server(Path.of("tls"));
        var accounts=new AccountStore(Path.of("accounts.dat").toAbsolutePath());
        try(var server=new MultiplayerServer(HOST,0,save,accounts,tls.context(),SEED,
                city?GameConfig.cityGame():GameConfig.sandbox(),ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,
                new MultiplayerServer.Streams(){},profile,Subscriptions.Mode.FILTER)){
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
                switch(line){
                    case "stop" -> {return;}
                    case "save" -> {server.persist();out.println("{}");}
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
