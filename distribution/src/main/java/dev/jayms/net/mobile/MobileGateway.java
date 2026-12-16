package dev.jayms.net.mobile;

import com.sun.net.httpserver.*;
import dev.jayms.net.*;
import dev.jayms.net.city.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Loopback HTTP adapter. An HTTPS reverse proxy is required for phone access.
 * Each bearer owns one ordinary pinned-TLS multiplayer client. No new world rules or account DB. */
public final class MobileGateway implements AutoCloseable {
    public record Target(String host, int port, String fingerprint) {
        public Target { if(host==null || port<1 || port>65535 || fingerprint==null || fingerprint.isBlank())throw new IllegalArgumentException("Pinned server target required"); }
    }
    private final SessionProfile profile;
    private final HttpServer server;
    private final ThreadPoolExecutor executor=new ThreadPoolExecutor(16,16,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128));
    private final ExecutorService maintenance=new ThreadPoolExecutor(4,4,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256));
    // At most ten workers in read/login admission or service. Four action
    // workers and two other workers remain outside that budget.
    private final Semaphore snapshots=new Semaphore(6,true), stateWaiters=new Semaphore(4), actions=new Semaphore(4);
    private final LongAdder queuedReads=new LongAdder(), queueFull=new LongAdder(), queueTimeout=new LongAdder();
    private final LongAdder hits=new LongAdder(), misses=new LongAdder(), visits=new LongAdder(),
            bytes=new LongAdder(), omitted=new LongAdder(), moves=new LongAdder(), failures=new LongAdder();
    private final AtomicLong gap=new AtomicLong(), peakQueue=new AtomicLong();
    public Map<String,Long> metrics(){
        return Map.ofEntries(Map.entry("sessions",(long)sessions.size()),Map.entry("hits",hits.sum()),
                Map.entry("misses",misses.sum()),Map.entry("visits",visits.sum()),Map.entry("bytes",bytes.sum()),
                Map.entry("omitted",omitted.sum()),Map.entry("moves",moves.sum()),Map.entry("failures",failures.sum()),
                Map.entry("heartbeatGapNs",gap.get()),Map.entry("peakQueue",peakQueue.get()),
                Map.entry("queuedReads",queuedReads.sum()),Map.entry("queueFull",queueFull.sum()),
                Map.entry("queueTimeout",queueTimeout.sum()));
    }
    private final ScheduledExecutorService cleanup=Executors.newScheduledThreadPool(2);
    private final Map<String,Session> sessions=new ConcurrentHashMap<>();
    private final Map<String,ArrayDeque<Long>> attempts=new LinkedHashMap<>();
    private final SecureRandom random=new SecureRandom();
    private final Target sandbox,city;
    private final java.util.function.Function<Target,MultiplayerServer.TransportFailure> fixtureFailure;
    private final java.util.function.Function<Target,MultiplayerServer.CityCommandStage> fixtureCityStage;
    private final long idleNanos=Duration.ofMinutes(15).toNanos();
    private final java.util.concurrent.atomic.AtomicInteger connecting=new java.util.concurrent.atomic.AtomicInteger();
    public MobileGateway(int port, Target sandbox, Target city) throws IOException {
        this(port,sandbox,city,SessionProfile.STANDARD);
    }
    public MobileGateway(int port, Target sandbox, Target city, SessionProfile profile) throws IOException {
        this(port,sandbox,city,profile,target->null,target->null);
    }
    // Only the isolated fixture supplies server diagnostics. Production returns generic safe errors.
    MobileGateway(int port, Target sandbox, Target city, SessionProfile profile, java.util.function.Function<Target,MultiplayerServer.TransportFailure> fixtureFailure, java.util.function.Function<Target,MultiplayerServer.CityCommandStage> fixtureCityStage) throws IOException {
        this.profile=Objects.requireNonNull(profile);
        this.sandbox=sandbox;this.city=city;this.fixtureFailure=fixtureFailure;this.fixtureCityStage=fixtureCityStage;
        server=HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(),port),32);
        server.createContext("/mobile/v1/",this::handle);server.setExecutor(task->{
            executor.execute(task);
            peakQueue.accumulateAndGet(executor.getQueue().size(),Math::max);
        });
        cleanup.scheduleAtFixedRate(this::maintain,1,1,TimeUnit.SECONDS);
        cleanup.scheduleAtFixedRate(()->sessions.values().forEach(Session::heartbeat),250,250,TimeUnit.MILLISECONDS);
    }
    public int port(){return server.getAddress().getPort();}
    public void start(){server.start();}
    private void maintain(){
        for(var e:sessions.entrySet()){
            Session session=e.getValue();
            if(!session.scheduled.compareAndSet(false,true))continue;
            try {
                maintenance.execute(()->{
                    try {
                        synchronized(session){
                            if(System.nanoTime()-session.lastUsed>idleNanos){
                                if(sessions.remove(e.getKey(),session))session.close();
                            }else if(session.client.connected())session.poll();
                        }
                    } finally {session.scheduled.set(false);}
                });
            } catch(RejectedExecutionException busy){session.scheduled.set(false);}
        }
    }
    private synchronized boolean authAllowed(String ip){
        long now=System.nanoTime();var list=attempts.computeIfAbsent(ip,k->new ArrayDeque<>());
        while(!list.isEmpty() && now-list.peekFirst()>Duration.ofMinutes(1).toNanos())list.removeFirst();
        if(attempts.size()>1024){var first=attempts.keySet().iterator();first.next();first.remove();}
        if(list.size()>=10)return false;list.addLast(now);return true;
    }
    // Wait before locking any session. Timed acquisition (even at zero)
    // respects the fair semaphore so new requests cannot jump the queue.
    private boolean acquireState() throws InterruptedException {
        if(snapshots.tryAcquire(0,TimeUnit.MILLISECONDS))return true;
        if(!stateWaiters.tryAcquire()){
            queueFull.increment();
            return false;
        }
        try {
            queuedReads.increment();
            if(snapshots.tryAcquire(200,TimeUnit.MILLISECONDS))return true;
            queueTimeout.increment();
            return false;
        } finally {stateWaiters.release();}
    }

    private void handle(HttpExchange exchange)throws IOException{
        int code=200;Object result;
        String login=null;
        Semaphore permit=null;
        try {
        try{
            if(!exchange.getRequestMethod().equals("POST"))throw new Failure(405,"Use POST");
            if(exchange.getRequestHeaders().containsKey("Origin"))throw new Failure(403,"Native clients only");
            byte[] bytes=exchange.getRequestBody().readNBytes(8193);
            if(bytes.length>8192)throw new Failure(413,"Request too large");
            var request=Json.object(new String(bytes,StandardCharsets.UTF_8));
            String path=exchange.getRequestURI().getPath();
            if(path.equals("/mobile/v1/login")){
                if(!snapshots.tryAcquire(0,TimeUnit.MILLISECONDS))throw new Failure(503,"Snapshot busy");
                permit=snapshots;
                if(!authAllowed(exchange.getRemoteAddress().getAddress().getHostAddress()))throw new Failure(429,"Too many sign-in attempts; wait a minute");
                if(connecting.incrementAndGet()>4){connecting.decrementAndGet();throw new Failure(503,"Sign-in busy");}
                try{
                    synchronized(sessions){if(sessions.size()>=profile.capacity)throw new Failure(503,"Server full");}
                    String game=Json.text(request,"game");Target target=game.equals("sandbox")?sandbox:game.equals("city")?city:null;
                    if(target==null)throw new Failure(400,"Choose a game");
                    String name=Json.text(request,"username");char[] password=Json.text(request,"password").toCharArray();
                    MultiplayerClient client;
                    try{client=new MultiplayerClient(target.host(),target.port(),name,password,Boolean.TRUE.equals(request.get("register")),target.fingerprint(),45000,profile,
                            WorldDirectory.configured(),dev.jayms.GameIdentity.parse(game));}
                    catch(MultiplayerClient.AuthenticationException e){
                        if(SessionProfile.FULL.equals(e.getMessage()))throw new Failure(503,"Server full");
                        if(SessionProfile.SNAPSHOT_BUSY.equals(e.getMessage()))throw new Failure(503,"Sign-in busy");
                        throw new Failure(401,"Sign-in failed. Check your account and game server.");
                    }
                    catch(SocketTimeoutException e){throw new Failure(504,"Game sign-in timed out. Try again.");}
                    catch(IOException e){throw new Failure(503,"Game server connection failed. Try again.");}
                    finally{Arrays.fill(password,'\0');request.remove("password");}
                    if((profile.mixed() || SessionProfile.mixed(client.serverProtocol)) && profile.version!=client.serverProtocol){
                        client.close();throw new Failure(503,"Game profile mismatch");
                    }
                    var session=new Session(client,target);byte[] token=new byte[32];random.nextBytes(token);String key=Base64.getUrlEncoder().withoutPadding().encodeToString(token);
                    synchronized(sessions){if(sessions.size()>=profile.capacity){session.close();throw new Failure(503,"Server full");}sessions.put(key,session);}
                    login=key;
                    synchronized(session){result=Map.of("token",key,"state",session.state(request,false));}
                }finally{connecting.decrementAndGet();}
            }else{
                String auth=exchange.getRequestHeaders().getFirst("Authorization");
                String key=auth!=null && auth.startsWith("Bearer ")?auth.substring(7):"";
                var session=sessions.get(key);
                if(session==null)throw new Failure(401,"Session expired. Sign in again.");
                if(path.equals("/mobile/v1/state")){
                    if(!acquireState())throw new Failure(503,"Snapshot busy");
                    permit=snapshots;
                }else if(path.equals("/mobile/v1/action")){
                    if(!actions.tryAcquire())throw new Failure(503,"Snapshot busy");
                    permit=actions;
                }
                synchronized(session){
                    if(sessions.get(key)!=session || System.nanoTime()-session.lastUsed>idleNanos || !session.client.connected()){
                        String reason=session.client.connected()?"Session idle limit reached":transportReason(session.client.status());
                        var fixtureCode=fixtureFailure.apply(session.target);
                        if(reason.equals("Game server transport closed") && fixtureCode!=null)reason="Synthetic server "+fixtureCode.name();
                        sessions.remove(key,session);session.close();throw new Failure(401,reason+". Sign in again.");
                    }
                    session.lastUsed=System.nanoTime();
                    result=switch(path){
                        case "/mobile/v1/state" -> session.state(request,true);
                        case "/mobile/v1/move" -> {session.poll();if(!session.respawned)session.move(request);yield Map.of("status","moved");}
                        case "/mobile/v1/action" -> {
                            try { yield session.action(request); }
                            catch(Failure e) {
                                var stage=fixtureCityStage.apply(session.target);
                                if(e.status==504 && "city".equals(request.get("kind")) && stage!=null)
                                    throw new Failure(504,"City receipt pending: "+stage.name());
                                throw e;
                            }
                        }
                        case "/mobile/v1/logout" -> {sessions.remove(key,session);session.close();yield Map.of("status","signed_out");}
                        default -> throw new Failure(404,"Unknown route");
                    };
                }
            }
        }catch(Failure e){code=e.status;result=Map.of("error",e.getMessage());}
        catch(IllegalArgumentException e){code=400;result=Map.of("error","Invalid request");}
        catch(Exception e){code=503;result=Map.of("error","Game service unavailable");}
        byte[] data;
        try {data=MobileResponse.encode(result,MobileResponse.MAX);}
        catch(MobileResponse.Oversize tooLarge){
            code=503;data=MobileResponse.encode(Map.of("error","Snapshot too large"),MobileResponse.MAX);
        }
        bytes.add(data.length);
        if(code!=200)failures.increment();
        exchange.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control","no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options","nosniff");
        exchange.sendResponseHeaders(code,data.length);
        try(var out=exchange.getResponseBody()){out.write(data);}
        if(code==200)login=null;
        } finally {
            if(login!=null){var abandoned=sessions.remove(login);if(abandoned!=null)abandoned.close();}
            if(permit!=null)permit.release();
            exchange.close();
        }
    }
    private static final class Failure extends RuntimeException{final int status;Failure(int status,String message){super(message);this.status=status;}}
    private static String transportReason(String status){
        // Never return raw socket/exception text or account information to the phone.
        if(status!=null){
            String value=status.toLowerCase(Locale.ROOT);
            if(value.contains("incoming queue full"))return "Incoming game queue full";
            if(value.contains("outgoing queue full"))return "Outgoing game queue full";
            if(value.contains("unknown server message"))return "Unknown game protocol message";
            if(value.contains("read timed out"))return "Game socket read timed out";
        }
        return "Game server transport closed";
    }
    private final class Session implements AutoCloseable{
        final Target target;final MultiplayerClient client;final Terrain terrain;final WorldVoxels world;volatile Protocol.Pose pose;final Object poseLock=new Object();
        volatile long lastUsed=System.nanoTime();boolean respawned;long lastSequence=-1,lastAction=-1,lastCityReceipt;
        final AtomicBoolean scheduled=new AtomicBoolean();
        MobileSnapshot.Bounds cached;
        byte[] cells;
        String revision;
        long lastScan;
        int burst;
        Protocol.Pose lastSentPose;long lastPoseSend;
        Session(MultiplayerClient client,Target target){this.target=target;this.client=client;terrain=new Terrain(client.seed,client.generatorVersion);world=new WorldVoxels(terrain);client.initialEdits.forEach(world::apply);pose=client.spawn;}
        // Short transport lock never waits for world snapshots and does not extend HTTP idle expiry.
        void heartbeat(){synchronized(poseLock){
            long now=System.nanoTime();
            // Coalesce phone updates instead of filling the TCP stream while city work blocks its reader.
            // Unchanged sessions retain a1Hz keepalive; changed poses send at most4Hz.
            if(client.connected() && (!pose.equals(lastSentPose) || now-lastPoseSend>=1_000_000_000L)){
                if(client.offerMove(pose)){
                    if(lastPoseSend!=0)gap.accumulateAndGet(now-lastPoseSend,Math::max);
                    moves.increment();lastSentPose=pose;lastPoseSend=now;
                }
            }
        }}
        void poll(){client.poll(p->{
                if(cached!=null && cached.intersects(p))cached=null;
                world.clearChunk(p);
            },e->{
                if(cached!=null && cached.contains(e.x(),e.y(),e.z()))cached=null;
                world.apply(e);
            });
            synchronized(poseLock){
                var correction=client.takeCorrection();
                if(correction!=null || client.respawn!=null){
                    pose=correction!=null ? correction.pose() : client.respawn;
                    if(client.respawn!=null)lastAction=Math.max(lastSequence,lastAction);
                    client.respawn=null;
                    respawned=true;
                }
            }
        }
        void move(Map<String,Object> request){
            if(!request.containsKey("x"))return;
            if(request.containsKey("sequence")){
                double sequence=Json.number(request,"sequence");
                if(sequence<0 || sequence>1_000_000_000_000L || sequence!=Math.rint(sequence))throw new IllegalArgumentException("Invalid pose sequence");
                if(sequence<=lastSequence)return;lastSequence=(long)sequence;
            }
            synchronized(poseLock){
                pose=readPose(request);
                if(client.strictMovement && Boolean.TRUE.equals(request.get("capture")))heartbeat();
            }
        }
        Protocol.Pose readPose(Map<String,Object> request){
            float x=(float)Json.number(request,"x"),y=(float)Json.number(request,"y"),z=(float)Json.number(request,"z");
            float yaw=(float)Json.number(request,"yaw"),pitch=(float)Json.number(request,"pitch");
            if(Math.abs(x)>Terrain.LIMIT || Math.abs(z)>Terrain.LIMIT || y<Terrain.MIN_Y || y>terrain.maxY()+32 || Math.abs(pitch)>Math.toRadians(89) || !Float.isFinite(yaw) || !Float.isFinite(pitch))throw new IllegalArgumentException("Invalid pose");
            return new Protocol.Pose(client.id,x,y,z,(float)Math.toDegrees(yaw),(float)Math.toDegrees(pitch),0,0,false,0,0,false);
        }
        Map<String,Object> state(Map<String,Object> request,boolean update) throws InterruptedException {
            poll();if(update && !respawned)move(request);var view=pose;
            if(update && request.containsKey("focusX")){
                double x=Json.number(request,"focusX"),z=Json.number(request,"focusZ");
                if(Math.abs(x)>Terrain.LIMIT-24 || Math.abs(z)>Terrain.LIMIT-24)throw new IllegalArgumentException("Invalid focus");
                view=new Protocol.Pose(client.id,(float)x,terrain.surfaceHeight((int)x,(int)z)+1,(float)z,0,0,0,0,false,0,0,false);
            }
            if(view.y()>Terrain.LEGACY_MAX_Y+8)throw new Failure(409,"Outside supported mobile height");
            var bounds=MobileSnapshot.bounds(terrain,view,16);
            if(profile.mixed()){
                long until=System.nanoTime()+2_000_000_000L;
                while(!client.covers(bounds.x0(),bounds.z0()) || !client.covers(bounds.x1(),bounds.z1())){
                    if(!client.connected() || System.nanoTime()>until)throw new Failure(409,"Terrain unavailable here. Return to your player.");
                    Thread.sleep(5);poll();
                    if(respawned && pose!=view)return state(Map.of(),false);
                }
            }
            if(respawned || !bounds.equals(cached)){
                long now=System.nanoTime();
                if(now-lastScan>=1_000_000_000L || lastScan==0){lastScan=now;burst=0;}
                if(++burst>6)throw new Failure(429,"Terrain busy");
                cells=MobileResponse.encode(MobileSnapshot.cells(world,bounds),2_000_000);
                misses.increment();visits.add(bounds.visits());
                cached=bounds;revision=UUID.randomUUID().toString();
            }else hits.increment();
            var result=MobileSnapshot.live(terrain,view,client.inventory,client.health,client.city,client.notice(),bounds);
            if(Boolean.TRUE.equals(request.get("terrainCache"))){
                result.put("terrainRevision",revision);
                if(revision.equals(request.get("terrainRevision"))){omitted.increment();result.put("terrainOmitted",true);}
                else result.put("cells",cells);
            }else result.put("cells",cells);
            result.put("serverProtocol",client.serverProtocol);
            result.put("sessionLimit",client.sessionLimit);
            result.put("gatewayLimit",profile.capacity);
            if(profile.mixed())result.put("planningRadius",48);
            result.put("pose",List.of(pose.x(),pose.y(),pose.z(),(float)Math.toRadians(pose.yaw()),(float)Math.toRadians(pose.pitch())));
            result.put("resetPose",respawned);respawned=false;
            result.put("drops",MobileSnapshot.rows(List.copyOf(client.drops.values()),d->Map.of("id",d.id(),"type",d.type(),"x",d.x(),"y",d.y(),"z",d.z())));
            var crowd=CrowdView.select(view,client.players.values(),profile.mixed());
            var players=new ArrayList<Map<String,Object>>();
            for(var p:crowd.full())players.add(actor(p,false));
            for(var p:crowd.simple())players.add(actor(p,true));
            result.put("players",players);
            if(profile.mixed())result.put("hiddenNear",crowd.hiddenNear());
            return result;
        }
        Map<String,Object> actor(Protocol.Pose p,boolean simple){
            var row=new LinkedHashMap<String,Object>();
            row.put("id",p.id());row.put("name",client.names.getOrDefault(p.id(),"Player"));
            row.put("x",p.x());row.put("y",p.y());row.put("z",p.z());
            if(simple)row.put("simple",true);
            return row;
        }
        Map<String,Object> action(Map<String,Object> request)throws InterruptedException{
            poll();String kind=Json.text(request,"kind");
            if(client.strictMovement){
                if(respawned)throw new Failure(409,"Refresh position before acting");
                double sequence=Json.number(request,"sequence");
                if(sequence<0 || sequence>1_000_000_000_000L || sequence!=Math.rint(sequence))
                    throw new IllegalArgumentException("Invalid action sequence");
                // Independent of state/move. An input queued before a snapshot can arrive after it.
                if(sequence<=lastAction)throw new Failure(409,"Action already submitted");
                lastAction=(long)sequence;
            }
            var input=client.strictMovement && request.containsKey("x") ? readPose(request) : pose;
            var click=client.capture(input);
            if(client.strictMovement && request.containsKey("sequence")
                    && Json.number(request,"sequence")<lastSequence && !input.equals(pose) && click.sample()==0)
                throw new Failure(409,"Click expired; refresh position");
            boolean sent;
            switch(kind){
                case "edit" -> {
                    int x=Json.integer(request,"blockX"),y=Json.integer(request,"blockY"),z=Json.integer(request,"blockZ"),type=Json.integer(request,"type"),slot=Json.integer(request,"slot");
                    if(slot<0 || slot>=9 || type!=0 && type!=client.inventory.type(slot))throw new IllegalArgumentException("Invalid hotbar selection");
                    var edit=new Protocol.Edit(x,y,z,type);if(!edit.validFor(terrain.version))throw new IllegalArgumentException("Invalid edit");
                    if(client.editPending())throw new Failure(409,"Edit pending; refresh before trying again");
                    sent=client.editCaptured(edit,click,slot);
                    long end=System.nanoTime()+Duration.ofSeconds(2).toNanos();
                    while(client.pending(edit) && client.connected() && System.nanoTime()<end){Thread.sleep(10);poll();}
                    if(client.pending(edit))throw new Failure(504,"Edit not confirmed; refresh before trying again");
                }
                case "city" -> {
                    int command=Json.integer(request,"command"),value=Json.integer(request,"value");
                    if(!Set.of(CityCommand.ROAD,CityCommand.ZONE,CityCommand.DEMOLISH,CityCommand.SPECIAL).contains(command))throw new IllegalArgumentException("Unsupported mobile command");
                    if(!(request.get("points") instanceof List<?> list) || list.size()>32)throw new IllegalArgumentException("Invalid points");
                    var points=new ArrayList<Polygon.Point>();for(Object item:list){
                        if(!(item instanceof List<?> pair) || pair.size()!=2 || !(pair.get(0) instanceof Number a) || !(pair.get(1) instanceof Number b))throw new IllegalArgumentException("Invalid point");
                        points.add(new Polygon.Point(a.floatValue(),b.floatValue()));
                    }
                    long wait=550_000_000L-(System.nanoTime()-lastCityReceipt);
                    if(wait>0)Thread.sleep((wait+999_999)/1_000_000);
                    var completed=new java.util.concurrent.atomic.AtomicBoolean();
                    sent=client.cityCommand(new CityCommand(command,value,points),message->completed.set(true),input);
                    // Receipt may wait behind the server's serialized city simulation/terrain work.
                    // Stay below the phone's90second action HTTP deadline; never retry an uncertain command.
                    long end=System.nanoTime()+Duration.ofSeconds(60).toNanos();
                    while(sent && !completed.get() && client.connected() && System.nanoTime()<end){Thread.sleep(10);poll();}
                    if(sent && !completed.get())throw new Failure(504,"City command still pending. Refresh to check its result before sending another.");
                    if(sent)lastCityReceipt=System.nanoTime();
                    // A command receipt precedes its next periodic city frame. Wait for that frame.
                    long received=client.cityReceived;end=System.nanoTime()+Duration.ofSeconds(2).toNanos();
                    while(sent && client.cityReceived<=received && client.connected() && System.nanoTime()<end){Thread.sleep(10);poll();}
                }
                case "swap" -> {int a=Json.integer(request,"a"),b=Json.integer(request,"b");if(a<0 || b<0 || a>=36 || b>=36)throw new IllegalArgumentException();client.swap(a,b);sent=true;Thread.sleep(100);}
                case "craft" -> {int recipe=Json.integer(request,"recipe");sent=client.craft(recipe,input);Thread.sleep(100);}
                default -> throw new IllegalArgumentException("Unsupported action");
            }
            if(!sent)throw new Failure(409,"Action unavailable; refresh the game");
            var snapshot=state(request,false);
            if(kind.equals("edit"))snapshot.put("editAccepted",client.lastEditAccepted());
            return snapshot;
        }
        public void close(){client.close();}
    }
    @Override public void close(){server.stop(0);cleanup.shutdownNow();executor.shutdownNow();maintenance.shutdownNow();sessions.values().forEach(Session::close);sessions.clear();}
    public static void main(String[] args)throws Exception{
        var opts=new HashMap<String,String>();for(int i=0;i<args.length;i+=2){if(i+1>=args.length)throw new IllegalArgumentException("Each option needs a value");opts.put(args[i],args[i+1]);}
        String host=opts.getOrDefault("--server","127.0.0.1");
        var gateway=new MobileGateway(Integer.parseInt(opts.getOrDefault("--listen-port","25567")),
                new Target(host,Integer.parseInt(opts.getOrDefault("--sandbox-port","25565")),opts.get("--sandbox-pin")),
                new Target(host,Integer.parseInt(opts.getOrDefault("--city-port","25566")),opts.get("--city-pin")),
                SessionProfile.parse(opts.getOrDefault("--session-limit","32")));
        Runtime.getRuntime().addShutdownHook(new Thread(gateway::close));gateway.start();
        System.out.println("Mobile gateway listening on loopback port "+gateway.port()+"; an HTTPS reverse proxy is required for phone access.");
    }
}
