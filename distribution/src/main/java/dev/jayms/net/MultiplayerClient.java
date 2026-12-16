package dev.jayms.net;

import dev.jayms.net.city.*;
import dev.jayms.net.model.*;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Socket threads queue events; the game thread alone owns players and block prediction. */
public final class MultiplayerClient implements AutoCloseable, HistoryConnection {
    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    public final int id;
    public final int serverProtocol, sessionLimit;
    private final boolean roadRepair, bridgeCapable;
    public final boolean strictMovement;
    private long generation, nextCommand, acknowledged, correctedThrough;
    private int mount;
    private MovementWire.Reply correction, authoritative;
    public record Capture(Protocol.Pose pose, long sample, long generation, int mount, long at, long expected) {}
    private final Deque<Capture> captures = new ArrayDeque<>();

    public MovementWire.Reply authoritative() { return authoritative; }

    public MovementWire.Reply takeCorrection() {
        var result = correction;
        correction = null;
        return result;
    }

    private synchronized void reconcile(MovementWire.Reply reply) {
        if (reply.command() <= acknowledged || reply.command() > nextCommand) return;
        acknowledged = reply.command();
        authoritative = reply;
        boolean changed = mount != reply.mount() || generation != reply.generation();
        generation = reply.generation();
        mount = reply.mount();
        if (changed || !reply.accepted() && acknowledged > correctedThrough) {
            correction = reply;
            correctedThrough = nextCommand;
            if (reply.reason() == MovementWire.Reason.RESPAWN) respawn = reply.pose();
        }
    }

    // Assign command IDs and capture the current life before handing off to the socket writer.
    private synchronized boolean mutation(Protocol.Pose pose, boolean move, boolean extra, Write payload) {
        if (!strictMovement) return send(payload);
        return enqueueMutation(capture(pose,move),extra,payload);
    }

    /** Keep this token with a delayed click, even when its history slot has since expired. */
    public synchronized Capture capture(Protocol.Pose pose) {
        return capture(pose,false);
    }

    /** The local prediction may pass through the same point twice, e.g. after a fall. */
    public synchronized Capture captureNow(Protocol.Pose pose) {
        return capture(pose,true);
    }

    private Capture capture(Protocol.Pose pose, boolean move) {
        long now = System.nanoTime();
        if (!move && pose != null) for (var old : captures) {
            if (old.pose.equals(pose)) return old;
        }
        return new Capture(pose,0,generation,mount,now,nextCommand+1);
    }

    private synchronized boolean enqueueMutation(Capture input, boolean extra, Write payload) {
        if (!strictMovement) return send(payload);
        long command = ++nextCommand;
        var pose = input.pose;
        Capture capture = input;
        if (pose != null && capture.sample == 0) {
            // A delayed, unsent input must never become a new movement sample.
            long sample = command == input.expected && System.nanoTime()-input.at <= 2_000_000_000L
                    ? command : -1;
            capture = new Capture(pose,sample,input.generation,input.mount,input.at,command);
            if (sample > 0) captures.addFirst(capture);
            if (captures.size() > 128) captures.removeLast();
        }
        var header = new MovementWire.Header(capture.generation,command,capture.sample,
                capture.mount,extra ? pose : null);
        return send(() -> {
            header.write(out);
            payload.run();
        });
    }
    private volatile boolean subscribed;
    private boolean bridgeReady;
    private long sequence;
    private final BridgePresentation presentation = new BridgePresentation();
    private BridgeWire.Result bridgeResult;
    private BrickEdits.Cursor bricks;
    private ChunkStream.Receiver chunks;
    private CityStream.Receiver cityStream;
    // A decoded overview can be much larger than the patch. Limit outstanding
    // game-thread installs independently of the queue for small events.
    private final Semaphore cityInstalls = new Semaphore(8);
    private UUID cityIdentity;
    long cityRevision;
    private java.util.function.Consumer<dev.jayms.ChunkPos> reset;
    private java.util.function.Consumer<Protocol.Edit> apply;
    public final String username;
    public final Protocol.Pose spawn;
    public final long seed;
    public final int generatorVersion;
    public final ModelLibrary models;
    public String modelMessage = "";
    public int modelResults;
    public Inventory inventory;
    public int health = 20;
    public CityFrame city;
    public long cityReceived;
    public final Map<Integer, RemotePlayer> citizens = new HashMap<>();
    public final Map<Integer, RemotePlayer> horses = new HashMap<>();
    public final Map<Integer, RemotePlayer> cows = new HashMap<>();
    public final Map<Integer, ItemDrop> drops = new LinkedHashMap<>();
    public Protocol.Pose respawn;
    public final List<Protocol.Edit> initialEdits = new ArrayList<>();
    public final Map<Integer, Protocol.Pose> players = new HashMap<>();
    public final Map<Integer, String> names = new HashMap<>();
    public final Map<Integer, RemotePlayer> remotePlayers = new HashMap<>();
    private final BlockingQueue<Runnable> events = new ArrayBlockingQueue<>(4096);
    private final BlockingQueue<Runnable> outgoing = new ArrayBlockingQueue<>(128);
    private final Map<Integer, Protocol.Edit> pending = new HashMap<>();
    private int nextRequest;
    private int pendingCraft;
    public boolean craftPending() { return pendingCraft != 0; }
    public int craftResults;
    private volatile boolean connected = true;
    private volatile String error;
    private String notice = "";
    private final List<Protocol.Edit> pendingEdits = new ArrayList<>();

    public MultiplayerClient(
            String host,
            int port,
            String username,
            char[] password,
            boolean register,
            String fingerprint)
            throws IOException {
        this(host, port, username, password, register, fingerprint, 15000);
    }

    /** Bounded initial login/snapshot reads; steady-state transport retains its existing policy. */
    public MultiplayerClient(String host, int port, String username, char[] password,
            boolean register, String fingerprint, int loginReadTimeoutMillis) throws IOException {
        this(host,port,username,password,register,fingerprint,loginReadTimeoutMillis,null);
    }

    public MultiplayerClient(String host, int port, String username, char[] password, boolean register,
            String fingerprint, int loginReadTimeoutMillis, SessionProfile gatewayProfile) throws IOException {
        this(host,port,username,password,register,fingerprint,loginReadTimeoutMillis,gatewayProfile,null,null);
    }

    public MultiplayerClient(String host, int port, String username, char[] password, boolean register,
            String fingerprint, int loginReadTimeoutMillis, SessionProfile gatewayProfile,
            WorldDirectory directory, dev.jayms.GameIdentity game) throws IOException {
        if(loginReadTimeoutMillis<1 || loginReadTimeoutMillis>45000)
            throw new IllegalArgumentException("Invalid login read deadline");
        var entry = directory == null ? null : directory.endpoint(game,host,port);
        if (entry != null && (register || !entry.pin().equals(fingerprint)))
            throw new AuthenticationException("Directory requires a matching pin and existing account");
        Connection connection;
        try {
            connection = authenticate(host,port,username,password,register,fingerprint,
                    loginReadTimeoutMillis,gatewayProfile,entry);
        } catch (AuthenticationException refusal) {
            if (entry == null || !refusal.getMessage().startsWith(WorldDirectory.HOME)) throw refusal;
            var home = directory.lookup(game, refusal.getMessage().substring(WorldDirectory.HOME.length()));
            connection = authenticate(home.host(),home.port(),username,password,false,home.pin(),
                    loginReadTimeoutMillis,gatewayProfile,home);
        }
        socket = connection.socket();
        in = connection.in();
        out = connection.out();
        serverProtocol = connection.version();
        roadRepair = connection.roadRepair();
        bridgeCapable = connection.bridgeCapable();
        strictMovement = connection.strict();
        try {
            if (strictMovement) generation = in.readLong();
            sessionLimit = SessionProfile.readCapacity(in, serverProtocol);
            id = in.readInt();
            spawn = Protocol.Pose.read(in);
            this.username = Protocol.readText(in, 16);
            seed = in.readLong();
            generatorVersion = serverProtocol >= 17 ? in.readInt() : Terrain.LEGACY_VERSION;
            try {
                new Terrain(seed, generatorVersion);
            } catch (IllegalArgumentException e) {
                throw new IOException("Unsupported terrain generator", e);
            }
            models = ModelLibrary.read(in);
            inventory = Inventory.read(in,serverProtocol>=29);
            health = in.readUnsignedByte();
            if (serverProtocol == SessionProfile.CHUNKS.version || serverProtocol == SessionProfile.CITY.version || SessionProfile.mixed(serverProtocol)) {
                chunks = new ChunkStream.Receiver(generatorVersion);
                chunks.spawn(in,models,initialEdits);
            } else if (serverProtocol == SessionProfile.BRICKS.version) {
                var baseline = BrickEdits.read(in, generatorVersion, models, true);
                bricks = new BrickEdits.Cursor(baseline);
                initialEdits.addAll(baseline.edits());
            } else {
                int count = in.readInt();
                if (count < 0 || count > 2000000) throw new IOException("Invalid world snapshot");
                for (int i = 0; i < count; i++) {
                    var e = Protocol.Edit.read(in);
                    if (!e.validFor(generatorVersion) || !models.has(e.type()))
                        throw new IOException("Invalid snapshot block");
                    initialEdits.add(e);
                }
            }
            int count = in.readInt();
            if (count < 0 || count >= sessionLimit) throw new IOException("Invalid player snapshot");
            for (int i = 0; i < count; i++) {
                var p = Protocol.Pose.read(in);
                String name = Protocol.readText(in, 16);
                if (p.id() == id || players.containsKey(p.id()))
                    throw new IOException("Invalid player identity");
                join(p, name);
            }
            count = in.readInt();
            if (count < 0 || count > 100000) throw new IOException("Invalid item snapshot");
            for (int i = 0; i < count; i++) {
                ItemDrop drop = ItemDrop.read(in,serverProtocol>=29);
                if (drop.count() > 0) drops.put(drop.id(), drop);
            }
            if (serverProtocol == SessionProfile.CITY.version || SessionProfile.mixed(serverProtocol)) {
                cityIdentity = new UUID(in.readLong(),in.readLong());
                cityStream = new CityStream.Receiver(SessionProfile.mixed(serverProtocol));
                if (in.readUnsignedByte() != Protocol.CITY_BASELINE) throw new IOException("Missing city baseline");
                cityStream.read(Protocol.CITY_BASELINE,in);
                if (in.readUnsignedByte() != Protocol.CITY_LOCAL) throw new IOException("Missing city scene");
                var frame = cityStream.read(Protocol.CITY_LOCAL,in);
                if (frame == null) throw new IOException("Incomplete city baseline");
                cityRevision = cityStream.revision();
                acceptCity(frame,System.nanoTime());
            } else acceptCity(CityFrame.read(in, serverProtocol < 16 ? 6 : serverProtocol < 19 ? 8 : serverProtocol < 20 ? 9 : serverProtocol < 21 ? 10 : serverProtocol < 22 ? 11 : serverProtocol < 24 ? 12 : serverProtocol < 25 ? 13 : serverProtocol < 26 ? 14 : serverProtocol < 27 ? 15 : serverProtocol < 28 ? 16 : 17), System.nanoTime());
            out.writeByte(Protocol.READY);
            out.flush();
            socket.setSoTimeout(0);
        } catch (IOException e) {
            socket.close();
            throw e;
        }
        Thread reader = new Thread(this::read, "voxel-network-reader");
        reader.setDaemon(true);
        reader.start();
        Thread writer =
                new Thread(
                        () -> {
                            try {
                                while (connected) {
                                    Runnable task = outgoing.poll(1, TimeUnit.SECONDS);
                                    if (task != null) task.run();
                                }
                            } catch (InterruptedException ignored) {
                                Thread.currentThread().interrupt();
                            }
                        },
                        "voxel-network-writer");
        writer.setDaemon(true);
        writer.start();
    }

    public static final class AuthenticationException extends IOException {
        AuthenticationException(String message) { super(message); }
    }

    private record Connection(
            Socket socket, DataInputStream in, DataOutputStream out, int version, boolean roadRepair, boolean bridgeCapable, boolean strict) {}

    private static Connection authenticate(
            String host, int port, String username, char[] password, boolean register,
            String fingerprint, int loginReadTimeoutMillis, SessionProfile gatewayProfile,
            WorldDirectory.Entry entry) throws IOException {
        boolean negotiated = false;
        int requested = gatewayProfile!=null && gatewayProfile.mixed() ? gatewayProfile.version : Protocol.VERSION;
        for (;;) {
            Socket socket = SecureTransport.connect(host, port, fingerprint);
            socket.setSoTimeout(loginReadTimeoutMillis);
            try {
                var in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                var out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
                int header = entry == null ? Protocol.MAGIC : WorldDirectory.MAGIC;
                out.writeInt(header);
                out.writeInt(requested);
                if (entry != null) {
                    out.writeUTF(entry.game().key);
                    out.writeUTF(entry.id());
                }
                out.writeByte((register ? Protocol.REGISTER : Protocol.LOGIN) | (negotiated ? MovementWire.LOGIN_FLAG : 0));
                out.writeUTF(username);
                out.writeUTF(new String(password));
                out.flush();
                int magic = in.readInt();
                int version = in.readInt();
                if (magic != header) throw new IOException("Invalid server protocol header");
                // Protocols 14/15 use frame format 6; reviewed aviation protocol 22 uses format 12.
                // Reconnect because old servers close on mismatch.
                if (requested == Protocol.VERSION && !SessionProfile.trial(version) && version >= Protocol.CITY_BASE_VERSION
                        && (version <= Protocol.SPECIAL_BUILDINGS_VERSION || version == 22 || version == 29
                                || version == SessionProfile.DETAIL.version || version == SessionProfile.STAGING.version || version == SessionProfile.BRICKS.version
                                || version == SessionProfile.CHUNKS.version || version == SessionProfile.CITY.version || SessionProfile.mixed(version))) {
                    if (in.readBoolean()) throw new IOException("Unexpected protocol acceptance");
                    Protocol.readText(in, 256);
                    socket.close();
                    if (gatewayProfile!=null && (SessionProfile.mixed(version) ||
                            version==SessionProfile.CHUNKS.version || version==SessionProfile.CITY.version))
                        throw new IOException("Gateway requires a matching mixed profile for chunk streams");
                    requested = version;
                    continue;
                }
                if (version != requested)
                    throw new IOException("Server protocol mismatch (client " + requested
                            + ", server " + version + "). "
                            + (version > Protocol.VERSION
                                    ? "Restart the launcher to update the client."
                                    : "The server needs an update."));
                boolean success = in.readBoolean();
                String message = Protocol.readText(in, 256);
                if (!success && !negotiated && MovementWire.REQUIRED.equals(message)) {
                    socket.close();
                    negotiated = true;
                    continue;
                }
                if (!success) throw new AuthenticationException(message);
                boolean strict = message.equals(SessionProfile.roadRepairWelcome(username)+MovementWire.SUFFIX)
                        || message.equals(SessionProfile.bridgeWelcome(username)+MovementWire.SUFFIX);
                if (strict != negotiated) throw new IOException("Movement negotiation mismatch");
                if (strict) message = message.substring(0,message.length()-MovementWire.SUFFIX.length());
                return new Connection(socket, in, out, version,
                        version >= 30 && message.equals(SessionProfile.roadRepairWelcome(username)),
                        version >= 30 && message.equals(SessionProfile.bridgeWelcome(username)),strict);
            } catch (IOException e) {
                socket.close();
                throw e;
            }
        }
    }

    private void acceptCity(CityFrame frame, long time) {
        city = frame;
        cityReceived = time;
        if (frame.scene() != null) {
            citizens.keySet().retainAll(frame.scene().ids());
            horses.keySet().retainAll(frame.scene().ids());
            cows.keySet().retainAll(frame.scene().ids());
        }
        for (var c : frame.visibleCitizens())
            citizens.computeIfAbsent(c.id(), id -> new RemotePlayer(c.name()))
                    .accept(
                            new Protocol.Pose(
                                    c.id(),
                                    c.x(),
                                    c.y(),
                                    c.z(),
                                    c.yaw(),
                                    0,
                                    c.phase(),
                                    c.activity().startsWith("Commuting")
                                                    || c.activity().startsWith("Going")
                                                    || c.activity().startsWith("Buying")
                                            ? 1
                                            : 0,
                                    false),
                            time);
        if (frame.scene() == null) cows.keySet()
                .removeIf(id -> frame.visibleCows().stream().noneMatch(c -> c.id() == id));
        for (var c : frame.visibleCows())
            cows.computeIfAbsent(c.id(), id -> new RemotePlayer("Cow"))
                    .accept(
                            new Protocol.Pose(
                                    c.id(), c.x(), c.y(), c.z(), c.yaw(), 0, c.phase(), 1, false),
                            time);
        for (var h : frame.visibleHorses())
            horses.computeIfAbsent(h.id(), id -> new RemotePlayer("Horse"))
                    .accept(
                            new Protocol.Pose(
                                    h.id(),
                                    h.x(),
                                    h.y(),
                                    h.z(),
                                    h.yaw(),
                                    0,
                                    h.phase(),
                                    h.rider() != 0 ? 1 : 0,
                                    false),
                            time);
    }

    private long newestHistoryRequest;
    public CityHistory.Reply historyReply;
    public long historyResponseRequest;
    public String historyError="";
    @Override public int protocolVersion() { return serverProtocol; }
    @Override public long historyResponseRequest() { return historyResponseRequest; }
    @Override public CityHistory.Reply historyReply() { return historyReply; }
    @Override public String historyError() { return historyError; }

    @Override
    public boolean historyQuery(HistoryWire.Request request) {
        if(serverProtocol<30){historyError="This server has no persistent history protocol (requires 30)";return false;}
        newestHistoryRequest=request.request();
        return send(()->{out.writeByte(Protocol.HISTORY_QUERY);request.write(out);out.flush();});
    }

    private final java.util.Queue<java.util.function.Consumer<String>> cityResults = new java.util.concurrent.ConcurrentLinkedQueue<>();

    public boolean cityCommand(CityCommand command) { return cityCommand(command, null); }

    public synchronized boolean cityCommand(CityCommand command, java.util.function.Consumer<String> completion) {
        return cityCommand(command,completion,null);
    }

    public synchronized boolean cityCommand(CityCommand command, java.util.function.Consumer<String> completion,
            Protocol.Pose pose) {
        if (serverProtocol < 27 && (command.kind() == CityCommand.PARCEL
                || command.kind() == CityCommand.ZONE && command.value() >= 4)) {
            notice = "Parcel layouts require a server update.";
            return false;
        }
        if (serverProtocol < 25 && (command.kind() == CityCommand.RAIL || command.kind() == CityCommand.SPECIAL
                && (command.value() == SpecialBuildings.RAIL_STATION || command.value() == SpecialBuildings.RAIL_DEPOT))) {
            notice = "Railways require a server update.";
            return false;
        }
        if (serverProtocol < 23 && command.kind() == CityCommand.SPECIAL
                && command.value() == SpecialBuildings.PORT) {
            notice = "Coastal ports require a server update.";
            return false;
        }
        if (!roadRepair && command.kind() == CityCommand.REPAIR_ROAD) {
            notice = "Road repairs require a server update.";
            return false;
        }
        if (serverProtocol < 24 && (command.kind()==CityCommand.EDIT_ROAD || command.kind()==CityCommand.DELETE_ROAD)) {
            notice = "Road section actions require a server update.";
            return false;
        }
        if (serverProtocol < 21 && (command.kind() == CityCommand.SETTLE_DISTRICT
                || command.kind() == CityCommand.FOCUS_DISTRICT)) {
            notice = "District commands require a server update.";
            return false;
        }
        if (serverProtocol < 22 && ((command.kind() == CityCommand.RUNWAY || command.kind() == CityCommand.FLIGHT)
                || command.kind() == CityCommand.SPECIAL && command.value() == SpecialBuildings.AIRPORT)) {
            notice = "Airports require a server update.";
            return false;
        }
        if (serverProtocol < 18 && (command.kind() == CityCommand.CAPITAL
                || command.kind() == CityCommand.EXCHANGE
                || command.kind() == CityCommand.SPECIAL && command.value() == SpecialBuildings.EXCHANGE)) {
            notice = "Capital commands require a server update.";
            return false;
        }
        if (command.kind() == CityCommand.SPECIAL && serverProtocol < Protocol.SPECIAL_BUILDINGS_VERSION) {
            notice = "Special buildings require a server update.";
            return false;
        }
        java.util.function.Consumer<String> pending = result -> { if (completion != null) completion.accept(result); };
        cityResults.add(pending);
        boolean sent = mutation(pose,false,true,
                () -> {
                    out.writeByte(Protocol.CITY_COMMAND);
                    command.write(out);
                    out.flush();
                });
        if (!sent) cityResults.remove(pending);
        return sent;
    }

    private void join(Protocol.Pose p, String name) {
        if (p.id() == id) return;
        players.put(p.id(), p);
        names.put(p.id(), name);
        remotePlayers
                .computeIfAbsent(p.id(), ignored -> new RemotePlayer(name, serverProtocol == SessionProfile.DETAIL.version || SessionProfile.mixed(serverProtocol)))
                .accept(p, System.nanoTime());
    }

    interface Probe { void received(int type, Protocol.Pose pose); }
    volatile Probe probe;

    private void read() {
        // Track wire order independently of game-thread polling and its queued READY reset.
        var roster = new HashSet<>(players.keySet());
        // Model definitions may be queued for the game thread when a dependent delta arrives.
        var wireModels = models.copy();
        long body = 0, bodyTick = -1;
        int fall = 0;
        boolean ready = false;
        float lastOffset = 0;
        try {
            while (connected) {
                int type = in.readUnsignedByte();
                Runnable event;
                if (strictMovement && type == MovementWire.RESPONSE) {
                    var reply = MovementWire.Reply.read(in,id,generatorVersion);
                    event = () -> reconcile(reply);
                } else if (bridgeCapable && type >= Protocol.BRIDGE_RESULT && type <= Protocol.BRIDGE_REMOVE) {
                    var message = BridgeWire.read(type,in,generatorVersion);
                    if (!subscribed || (message instanceof BridgeWire.Ready) == ready)
                        throw new IOException("Invalid bridge subscription order");
                    ready = true;
                    if (!(message instanceof BridgeWire.Result)) {
                        if (message.tick() < bodyTick || message instanceof BridgeWire.Delta
                                && message.tick()==bodyTick) continue;
                        bodyTick = message.tick();
                    }
                    if (message instanceof BridgeWire.Snapshot state) {
                        if (body != 0) throw new IOException("Unexpected bridge baseline");
                        lastOffset = state.displacement();
                        body = state.deck().lastId();
                        fall = state.deck().fall();
                    } else if (message instanceof BridgeWire.Delta delta) {
                        if (body != delta.body() || delta.displacement() < -fall || delta.displacement() > lastOffset)
                            throw new IOException("Invalid bridge update");
                        lastOffset = delta.displacement();
                    } else if (message instanceof BridgeWire.Remove removal) {
                        if (body != removal.body()) throw new IOException("Invalid bridge removal");
                        body = 0;
                    }
                    long received = System.nanoTime();
                    event = () -> acceptBridge(message,received);
                } else if(type==Protocol.HISTORY_REPLY) {
                    long request=in.readLong();boolean accepted=in.readBoolean();
                    var reply=accepted?HistoryWire.read(in):null;
                    String failure=accepted?"":Protocol.readText(in,512);
                    event = () -> {
                        if (request != newestHistoryRequest) return;
                        if (cityIdentity != null && reply != null &&
                                (reply.request() != request || !cityIdentity.equals(reply.city()))) return;
                        historyResponseRequest = request;
                        historyReply = reply;
                        historyError = failure;
                    };
                } else if (cityStream != null && (type == Protocol.CITY_BASELINE
                        || type == Protocol.CITY_OVERVIEW || type == Protocol.CITY_LOCAL)) {
                    boolean waiting = cityStream.waiting();
                    var state = cityStream.read(type,in);
                    if (!waiting && cityStream.waiting() && !send(() -> {
                        out.writeByte(Protocol.CITY_REQUEST);
                        out.flush();
                    })) throw new IOException("City repair queue full");
                    if (state == null) continue;
                    long time = System.nanoTime(), revision = cityStream.revision();
                    try {
                        while (!cityInstalls.tryAcquire(500,TimeUnit.MILLISECONDS))
                            if (!connected) return;
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("City reader interrupted", interrupted);
                    }
                    event = () -> {
                        try {
                            acceptCity(state,time);
                            cityRevision = revision;
                        } finally {
                            cityInstalls.release();
                        }
                    };
                } else if (type == Protocol.CITY_STATE && cityStream == null) {
                    var state = CityFrame.read(in, serverProtocol < 16 ? 6 : serverProtocol < 19 ? 8 : serverProtocol < 20 ? 9 : serverProtocol < 21 ? 10 : serverProtocol < 22 ? 11 : serverProtocol < 24 ? 12 : serverProtocol < 25 ? 13 : serverProtocol < 26 ? 14 : serverProtocol < 27 ? 15 : serverProtocol < 28 ? 16 : 17);
                    long time = System.nanoTime();
                    event = () -> acceptCity(state, time);
                } else if (type == Protocol.CHUNK_CENTER && SessionProfile.mixed(serverProtocol)) {
                    var next = new dev.jayms.ChunkPos(in.readInt(),0,in.readInt());
                    event = () -> center = next;
                } else if (type == Protocol.CHUNK_PAGE && chunks != null) {
                    var update = chunks.receive(in,wireModels);
                    boolean waiting = chunks.catchingUp();
                    event = () -> {
                        catchingUp = waiting;
                        if (update.reset() != null) reset.accept(update.reset());
                        update.edits().forEach(apply);
                        acknowledgeChunk(update);
                    };
                } else if (type == Protocol.CITY_WORLD && chunks != null) {
                    throw new IOException("Unversioned chunk change");
                } else if (type == Protocol.CITY_WORLD && bricks != null) {
                    var delta = BrickEdits.read(in, generatorVersion, wireModels, false);
                    if (!bricks.advance(delta)) continue;
                    event = () -> pendingEdits.addAll(delta.edits());
                } else if (type == Protocol.CITY_WORLD) {
                    int n = in.readInt();
                    if (n < 0 || n > 8192) throw new IOException("Invalid city edit batch");
                    var batch = new ArrayList<Protocol.Edit>();
                    for (int i = 0; i < n; i++) {
                        var edit = Protocol.Edit.read(in);
                        if (!edit.validFor(generatorVersion) || !wireModels.has(edit.type()))
                            throw new IOException("Invalid city edit");
                        batch.add(edit);
                    }
                    event = () -> pendingEdits.addAll(batch);
                } else if (type == Protocol.CITY_RESULT) {
                    String message = Protocol.readText(in, 512);
                    event = () -> {
                        notice = message;
                        var completion = cityResults.poll();
                        if (completion != null) completion.accept(message);
                    };
                } else if (type == Protocol.MOVE) {
                    var p = Protocol.Pose.read(in);
                    var observer = probe;
                    if (observer != null) observer.received(type, p);
                    if (!roster.contains(p.id())) continue;
                    long received = System.nanoTime();
                    event =
                            () -> {
                                if (p.id() != id) {
                                    players.put(p.id(), p);
                                    var remote = remotePlayers.get(p.id());
                                    if (remote != null) remote.accept(p, received);
                                }
                            };
                } else if (type == Protocol.JOIN) {
                    var p = Protocol.Pose.read(in);
                    String name = Protocol.readText(in, 16);
                    if (p.id() == id) continue; // Server broadcasts JOIN to the joining peer too.
                    if (!roster.add(p.id()) || roster.size() >= sessionLimit)
                        throw new IOException("Invalid live player roster");
                    event = () -> join(p, name);
                } else if (type == Protocol.BLOCK) {
                    if (bricks != null || chunks != null) throw new IOException("Unversioned brick change");
                    var e = Protocol.Edit.read(in);
                    event = () -> pendingEdits.add(e);
                } else if (type == Protocol.EDIT_RESULT) {
                    int request = in.readInt();
                    boolean accepted = in.readBoolean();
                    Protocol.Edit.read(in); // Consume the echoed edit before the authoritative cell state.
                    var state = Protocol.CellState.read(in);
                    event =
                            () -> {
                                lastAccepted = accepted;
                                pending.remove(request);
                                if (chunks == null) pendingEdits.addAll(state.edits());
                                if (!accepted)
                                    notice =
                                            "Placement rejected: occupied block, player overlap, or"
                                                    + " out of reach.";
                            };
                } else if (type == Protocol.INVENTORY) {
                    Inventory state = Inventory.read(in,serverProtocol>=29);
                    int hp = in.readUnsignedByte();
                    if (hp > 20) throw new IOException("Invalid health");
                    event =
                            () -> {
                                inventory = state;
                                health = hp;
                            };
                } else if (type == Protocol.DROP) {
                    ItemDrop d = ItemDrop.read(in,serverProtocol>=29);
                    event =
                            () -> {
                                if (d.count() == 0) drops.remove(d.id());
                                else drops.put(d.id(), d);
                            };
                } else if (type == Protocol.RESPAWN) {
                    var p = Protocol.Pose.read(in);
                    var observer = probe;
                    if (observer != null) observer.received(type, p);
                    event = () -> { if (!strictMovement) respawn = p; };
                } else if (type == Protocol.MODEL_DEFINE) {
                    var model = ModelLibrary.Entry.read(in);
                    wireModels.accept(model);
                    event =
                            () -> {
                                try {
                                    models.accept(model);
                                } catch (IOException e) {
                                    error = e.getMessage();
                                    close();
                                }
                            };
                } else if (type == Protocol.CRAFT_RESULT) {
                    int requestId = serverProtocol >= 29 ? in.readInt() : 0;
                    in.readBoolean();
                    String message = Protocol.readText(in, 512);
                    event = () -> { if(requestId==pendingCraft) pendingCraft=0; notice=message; craftResults++; };
                } else if (type == Protocol.MODEL_RESULT) {
                    in.readInt();
                    in.readBoolean();
                    String message = Protocol.readText(in, 256);
                    event =
                            () -> {
                                modelMessage = message;
                                modelResults++;
                            };
                } else if (type == Protocol.READY) {
                    roster.clear();
                    event =
                            () -> {
                                players.clear();
                                names.clear();
                                remotePlayers.clear();
                            };
                } else if (type == Protocol.LEAVE) {
                    int leaving = in.readInt();
                    roster.remove(leaving);
                    event =
                            () -> {
                                players.remove(leaving);
                                names.remove(leaving);
                                remotePlayers.remove(leaving);
                            };
                } else throw new IOException("Unknown server message");
                // A dense STAGING transition can span several game frames.
                // Pause this reader instead of growing the queue or reordering events.
                if (!events.offer(event)) {
                    try {
                        if ((serverProtocol != SessionProfile.STAGING.version && serverProtocol != SessionProfile.DETAIL.version && !SessionProfile.mixed(serverProtocol))
                                || !events.offer(event, 500, TimeUnit.MILLISECONDS))
                            throw new IOException("Incoming queue full");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Reader interrupted", e);
                    }
                }
            }
        } catch (IOException e) {
            if (connected)
                error =
                        "Disconnected: "
                                + (e.getMessage() == null ? "server closed" : e.getMessage());
            close();
        }
    }

    private void acknowledgeChunk(ChunkStream.Update update) {
        if (update.request()) {
            if (!send(() -> {
                out.writeByte(Protocol.CHUNK_REQUEST);
                out.writeLong(update.id());
                out.flush();
            })) close();
        } else if (!enqueue(new ChunkAck(update.id()))) close();
    }

    // The writer is the only consumer. Group only receipts that are already
    // adjacent in its FIFO. Never delay a flush waiting for more input or
    // cross a repair request, model definition or game command.
    private final class ChunkAck implements Runnable {
        final long id;
        ChunkAck(long id) { this.id = id; }

        public void run() {
            try {
                ChunkAck ack = this;
                for (int count = 1; ; count++) {
                    out.writeByte(Protocol.CHUNK_ACK);
                    out.writeLong(ack.id);
                    if (count == ChunkStream.WINDOW || !(outgoing.peek() instanceof ChunkAck next)) break;
                    outgoing.remove();
                    ack = next;
                }
                out.flush();
            } catch (IOException failure) {
                error = "Disconnected: " + failure.getMessage();
                close();
            }
        }
    }

    public boolean chunkStream() { return chunks != null; }

    /** World consumers must handle replacement boundaries in wire order. */
    public void poll(java.util.function.Consumer<dev.jayms.ChunkPos> clear,
            java.util.function.Consumer<Protocol.Edit> edit) {
        reset = clear;
        apply = edit;
        try {
            drain();
            pendingEdits.forEach(edit);
            pendingEdits.clear();
        } finally {
            reset = null;
            apply = null;
        }
    }

    /** Flat event observer for clients without a persistent world. */
    public List<Protocol.Edit> poll() {
        var result = new ArrayList<Protocol.Edit>();
        poll(ignored -> {}, result::add);
        return result;
    }

    private void drain() {
        Runnable event;
        while ((event = events.poll()) != null) event.run();
        if (!connected) {
            presentation.clear();
            java.util.function.Consumer<String> completion;
            while ((completion = cityResults.poll()) != null) completion.accept("Disconnected: road placement not confirmed");
        }
    }

    public boolean connected() {
        return connected;
    }

    public boolean pending(Protocol.Edit edit) {
        return pending.values().stream().anyMatch(p -> p.key().equals(edit.key()));
    }

    public String notice() {
        return notice;
    }

    public String status() {
        return connected
                ? username + " | " + (players.size() + 1) + " players"
                : error == null ? "Disconnected" : error;
    }

    public boolean subscribeBridges() {
        if (!bridgeCapable || city.config().city()) return false;
        if (!subscribed) {
            subscribed = true;
            if (!send(() -> { out.writeByte(Protocol.BRIDGE_SUBSCRIBE); out.flush(); })) subscribed = false;
        }
        return subscribed;
    }

    public BridgeWire.Snapshot bridge() { return connected ? presentation.authoritative() : null; }
    public BridgeWire.Snapshot displayedBridge(long now) { return connected ? presentation.display(now) : null; }
    public BridgeWire.Result bridgeResult() { return bridgeResult; }
    public boolean bridgeReady() { return connected && bridgeReady; }

    public boolean loadBridge(Protocol.Pose pose, int x, int y, int z) {
        if (!bridgeReady() || sequence == Long.MAX_VALUE) {
            notice = bridgeCapable ? "Bridge service unavailable" : "Bridge loads require a server update";
            return false;
        }
        if (!presentation.requested(sequence+1)) {
            notice = "Wait for pending bridge requests";
            return false;
        }
        if (!strictMovement) move(pose);
        return requestBridge(new BridgeWire.Load(++sequence,x,y,z), pose);
    }

    boolean requestBridge(BridgeWire.Load load) {
        return requestBridge(load,null);
    }

    private boolean requestBridge(BridgeWire.Load load, Protocol.Pose pose) {
        return bridgeReady() && mutation(pose,false,true,() -> { load.write(out); out.flush(); });
    }

    private void acceptBridge(BridgeWire.Message message, long received) {
        presentation.accept(message,received);
        if (message instanceof BridgeWire.Ready ready) {
            bridgeReady = true;
            sequence = ready.lastSequence();
        } else if (message instanceof BridgeWire.Result result) {
            bridgeResult = result;
            notice = result.message();
        }
    }

    private boolean lastAccepted;
    // For the gateway's single outstanding edit.
    public boolean editPending() { return !pending.isEmpty(); }
    public boolean lastEditAccepted() { return lastAccepted; }

    private dev.jayms.ChunkPos center;
    private boolean catchingUp;
    public boolean covers(int x,int z) {
        return chunks == null || !catchingUp && center != null
                && Math.abs(center.chunkX() - (x >> 4)) <= ChunkStream.RADIUS
                && Math.abs(center.chunkZ() - (z >> 4)) <= ChunkStream.RADIUS;
    }

    public void move(Protocol.Pose p) { offerMove(p); }

    public boolean offerMove(Protocol.Pose p) {
        return mutation(p,true,false,
                () -> {
                    out.writeByte(Protocol.MOVE);
                    p.write(out);
                    out.flush();
                });
    }

    public boolean createModel(ModelDefinition model) {
        int request = ++nextRequest;
        return mutation(null,false,false,
                () -> {
                    out.writeByte(Protocol.MODEL_CREATE);
                    out.writeInt(request);
                    model.write(out);
                    out.flush();
                });
    }

    public void swap(int a, int b) {
        mutation(null,false,false,
                () -> {
                    out.writeByte(Protocol.SWAP);
                    out.writeByte(a);
                    out.writeByte(b);
                    out.flush();
                });
    }

    public boolean craft(int recipe, Protocol.Pose pose) { return craft(recipe,1,pose); }

    public boolean craft(int recipe,int quantity,Protocol.Pose pose) {
        if(serverProtocol<29) { notice="Update the server to use the recipe book."; return false; }
        if(craftPending()||!connected) return false;
        int request=++nextRequest; pendingCraft=request;
        boolean queued=mutation(pose,false,false,() -> {
            out.writeByte(Protocol.CRAFT); out.writeInt(request); out.writeInt(recipe);
            out.writeInt(quantity); pose.write(out); out.flush();
        });
        if(!queued) pendingCraft=0;
        return queued;
    }

    public boolean drop(int slot,Protocol.Pose pose) {
        if(serverProtocol<29||craftPending()||!connected) return false;
        int request=++nextRequest; pendingCraft=request;
        boolean queued=mutation(pose,false,false,() -> {
            out.writeByte(Protocol.DROP_ITEM); out.writeInt(request); out.writeByte(slot);
            pose.write(out); out.flush();
        });
        if(!queued) pendingCraft=0;
        return queued;
    }

    public boolean edit(Protocol.Edit e, Protocol.Pose pose) {
        return edit(e, pose, 0);
    }

    public boolean edit(Protocol.Edit e, Protocol.Pose currentPose, int slot) {
        return editCaptured(e,capture(currentPose),slot);
    }

    public boolean editCaptured(Protocol.Edit e, Capture input, int slot) {
        if (!connected || pending(e)) return false;
        int request = ++nextRequest;
        pending.put(request, e);
        boolean queued =
                enqueueMutation(input,false,
                        () -> {
                            out.writeByte(Protocol.BLOCK);
                            new Protocol.BlockRequest(request, input.pose, e, slot).write(out);
                            out.flush();
                        });
        if (!queued) pending.remove(request);
        return queued;
    }

    private interface Write {
        void run() throws IOException;
    }

    private boolean send(Write write) {
        return enqueue(() -> {
            try {
                write.run();
            } catch (IOException e) {
                error = "Disconnected: " + e.getMessage();
                close();
            }
        });
    }

    private boolean enqueue(Runnable task) {
        if (!connected) return false;
        if (!outgoing.offer(task)) {
            error = "Disconnected: outgoing queue full";
            close();
            return false;
        }
        return true;
    }

    @Override
    public void close() {
        connected = false;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
