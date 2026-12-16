package dev.jayms.net;

import dev.jayms.GameIdentity;
import dev.jayms.net.ServerMetrics.*;
import dev.jayms.net.Outbox.Frame;

import dev.jayms.net.city.*;
import dev.jayms.net.model.*;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/** Authenticated headless server; world mutations and queued broadcasts have one total order. */
public final class MultiplayerServer implements AutoCloseable {
    private final ServerMetrics metrics = new ServerMetrics();
    int writerCount() { return writers.size(); }
    public ServerMetrics.Snapshot metricsSnapshot() { return metrics.snapshot(); }

    // Package-private stream boundary for deterministic backpressure and filesystem tests.
    interface Streams {
        default void phase(DurableStore.Phase phase) throws IOException {}
        default boolean deliverCityDelta(int id, long revision, CityFrame reference) { return true; }
        default boolean deliverChunkDelta(BrickEdits.Frame delta) { return true; }
        default void flushed(int id, Frame frame) {}
        default void visibility(int near, int far) {}
        default long bridgeNanos() { return System.nanoTime(); }
        default void delivered(int id, long queued, long started, long flushed, boolean last) {}
        default long admissionTimeoutMillis() { return 120_000; }
        default OutputStream socket(Socket socket) throws IOException { return socket.getOutputStream(); }
        default OutputStream checkpoint(Path path) throws IOException { return Files.newOutputStream(path); }
    }
    private final Streams streams;
    private final ServerSocket listener;
    private final SSLContext tls;
    private final Set<Socket> admissions = ConcurrentHashMap.newKeySet();
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1);
    private final ScheduledExecutorService flushTimers = Executors.newSingleThreadScheduledExecutor();
    private final AccountStore accounts;
    private final Set<Peer> writers = ConcurrentHashMap.newKeySet();
    private final Map<Integer, Peer> peers = new HashMap<>();
    private final Set<String> sessions = new HashSet<>();
    // City paving emits many edits. Index by cell so replacement never scans the whole world.
    private final ChunkStream chunks;
    private WorldVoxels.History edits = new WorldVoxels.History();
    private boolean brickSave;
    private final Set<Peer> joining = new HashSet<>();
    private final Map<String, Inventory> inventories = new HashMap<>();
    private final Map<String, Integer> health = new HashMap<>();
    private final Map<Integer, ItemDrop> drops = new LinkedHashMap<>();
    private final SpatialIndex spatial = new SpatialIndex(id -> peers.get(id).pose);
    private final Subscriptions subscriptions;
    private final boolean filtering;
    private record Participant(Protocol.Pose pose, String name) {}
    private Terrain terrain;
    private WorldVoxels voxels;
    private ModelLibrary models = new ModelLibrary();
    private int nextDrop;
    private CitySimulation city;
    private long lastTick = System.nanoTime();
    private int cityTicks;
    private long cityRevision = 1;
    private final BridgeAuthority bridges;
    private long bridgeTime;
    private final Map<String, AttemptWindow> attempts = new HashMap<>();
    private final AtomicInteger ids = new AtomicInteger();
    private final SessionProfile profile;
    private final Semaphore pendingLogins = new Semaphore(32), hashing = new Semaphore(4),
            snapshots = new Semaphore(4);
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final ScheduledExecutorService saves = Executors.newSingleThreadScheduledExecutor();
    private final DurableStore store;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    // One ordinary capture plus a reserved slot for the one possible pending bridge.
    private int inFlight;
    private final Object closeLock = new Object();
    private IOException shutdownFailure;
    private final Path save;
    private volatile boolean running = true;
    /** Fixed transport codes for isolated integration diagnostics; never includes account data. */
    public enum TransportFailure { READ_TIMEOUT, INVALID_MOVEMENT, MESSAGE_RATE, UNKNOWN_MESSAGE, OUTPUT_QUEUE, WRITE_IO, READ_IO }
    public enum CityCommandStage { NONE, WAITING, RUNNING, REPLY_QUEUED }
    private volatile CityCommandStage cityCommandStage = CityCommandStage.NONE;
    public CityCommandStage cityCommandStage() { return cityCommandStage; }
    private final java.util.concurrent.atomic.AtomicReference<TransportFailure> transportFailure = new java.util.concurrent.atomic.AtomicReference<>();
    public TransportFailure transportFailure() { return transportFailure.get(); }
    private void recordTransportFailure(TransportFailure reason) { transportFailure.compareAndSet(null, reason); }

    private record AttemptWindow(long start, int count) {}

    public MultiplayerServer(
            String bind, int port, Path save, AccountStore accounts, SSLContext tls)
            throws IOException {
        this(bind, port, save, accounts, tls, Terrain.DEFAULT_SEED);
    }

    public MultiplayerServer(
            String bind, int port, Path save, AccountStore accounts, SSLContext tls, long seed)
            throws IOException {
        this(bind, port, save, accounts, tls, seed, GameConfig.sandbox());
    }

    public MultiplayerServer(
            String bind,
            int port,
            Path save,
            AccountStore accounts,
            SSLContext tls,
            long seed,
            GameConfig game)
            throws IOException {
        this(bind, port, save, accounts, tls, seed, game, ProductionCatalog.cityGame());
    }

    public MultiplayerServer(
            String bind,
            int port,
            Path save,
            AccountStore accounts,
            SSLContext tls,
            long seed,
            GameConfig game,
            ProductionCatalog production)
            throws IOException {
        this(bind, port, save, accounts, tls, seed, game, production, Terrain.CURRENT_VERSION);
    }

    public MultiplayerServer(String bind, int port, Path save, AccountStore accounts,
            SSLContext tls, long seed, GameConfig game, ProductionCatalog production,
            int requestedGenerator) throws IOException {
        this(bind, port, save, accounts, tls, seed, game, production, requestedGenerator, new Streams() {});
    }

    MultiplayerServer(String bind, int port, Path save, AccountStore accounts,
            SSLContext tls, long seed, GameConfig game, ProductionCatalog production,
            int requestedGenerator, Streams streams) throws IOException {
        this(bind, port, save, accounts, tls, seed, game, production, requestedGenerator, streams,
                SessionProfile.STANDARD);
    }

    public MultiplayerServer(String bind, int port, Path save, AccountStore accounts,
            SSLContext tls, long seed, GameConfig game, ProductionCatalog production,
            int requestedGenerator, SessionProfile profile) throws IOException {
        this(bind, port, save, accounts, tls, seed, game, production, requestedGenerator,
                new Streams() {}, profile);
    }

    MultiplayerServer(String bind, int port, Path save, AccountStore accounts,
            SSLContext tls, long seed, GameConfig game, ProductionCatalog production,
            int requestedGenerator, Streams streams, SessionProfile profile) throws IOException {
        this(bind,port,save,accounts,tls,seed,game,production,requestedGenerator,streams,profile,
                Subscriptions.Mode.OFF);
    }

    MultiplayerServer(String bind, int port, Path save, AccountStore accounts,
            SSLContext tls, long seed, GameConfig game, ProductionCatalog production,
            int requestedGenerator, Streams streams, SessionProfile profile, Subscriptions.Mode mode)
            throws IOException {
        this.profile = Objects.requireNonNull(profile);
        brickSave = profile == SessionProfile.BRICKS;
        this.streams = streams;
        terrain = new Terrain(seed, requestedGenerator);
        this.save = save;
        store = save == null ? null : new DurableStore(save, streams);
        this.accounts = accounts;
        BridgeJournal journal=null;
        if (save != null && Files.exists(save)) {
            try (var in = new DataInputStream(Files.newInputStream(save))) {
                if (in.readInt() != Protocol.MAGIC) throw new IOException("Invalid world save");
                int count = in.readInt();
                terrain = new Terrain(seed, Terrain.LEGACY_VERSION);
                boolean journaled = count == -10;
                boolean packed = count == -9 || journaled;
                brickSave |= packed;
                boolean itemFormat = count == -8 || packed;
                boolean versioned = count == -7 || itemFormat;
                boolean colored = count == -6 || versioned;
                boolean fractional = count == -5 || colored;
                boolean withModels = count == -4 || fractional;
                boolean modern = count == -3 || withModels;
                if (modern) {
                    long storedSeed = in.readLong();
                    int generator = versioned ? in.readInt() : Terrain.LEGACY_VERSION;
                    try {
                        terrain = new Terrain(storedSeed, generator);
                    } catch (IllegalArgumentException e) {
                        throw new IOException("Unsupported terrain generator", e);
                    }
                    if (withModels) models = ModelLibrary.read(in);
                    if (packed) {
                        var baseline = BrickEdits.read(in, generator, models, true);
                        edits = WorldVoxels.History.restore(baseline, generator, models);
                        count = 0;
                    } else count = in.readInt();
                }
                if (count < 0 || count > 2000000) throw new IOException("Invalid edit count");
                for (int i = 0; i < count; i++) {
                    var e =
                            colored
                                    ? Protocol.Edit.read(in)
                                    : fractional
                                            ? Protocol.Edit.readV7(in)
                                            : Protocol.Edit.readLegacy(in);
                    if (!e.validFor(terrain.version) || !models.has(e.type()))
                        throw new IOException("Invalid saved block");
                    WorldVoxels.remember(edits, e);
                }
                if (modern) {
                    int players = in.readInt();
                    if (players < 0 || players > 10000)
                        throw new IOException("Invalid player save");
                    for (int i = 0; i < players; i++) {
                        String name = Protocol.readText(in, 16);
                        Inventory inventory = Inventory.read(in,itemFormat);
                        for (int slot = 0; slot < Inventory.SIZE; slot++)
                            if (!models.has(inventory.type(slot)))
                                throw new IOException("Missing inventory model");
                        inventories.put(name, inventory);
                        int hp = in.readUnsignedByte();
                        if (hp > 20) throw new IOException("Invalid health");
                        health.put(name, hp);
                    }
                    int items = in.readInt();
                    if (items < 0 || items > 100000) throw new IOException("Invalid drops");
                    for (int i = 0; i < items; i++) {
                        ItemDrop d = ItemDrop.read(in,itemFormat);
                        if (!models.has(d.type())) throw new IOException("Missing dropped model");
                        addDrop(d);
                        nextDrop = Math.max(nextDrop, d.id());
                    }
                }
                if (journaled) journal=BridgeJournal.read(in,terrain.version,edits.revision());
                if (packed && in.read() != -1) throw new IOException("Trailing server save data");
            }
        }
        chunks = profile == SessionProfile.CHUNKS || profile.cityStream()
                ? new ChunkStream(terrain.version,models,edits.values()) : null;
        voxels = new WorldVoxels(terrain);
        edits.values().forEach(voxels::apply);
        Path citySave = save == null ? null : save.resolveSibling(save.getFileName() + ".city");
        CityFrame savedCity = CitySimulation.load(citySave);
        city =
                new CitySimulation(
                        savedCity == null ? game : savedCity.config(),
                        new CitySimulation.Ground() {
                            public int type(int x, int y, int z) {
                                return block(x, y, z);
                            }

                            public boolean playerOccupied(
                                    int x, int y, int z, int width, int depth) {
                                return spatial.occupied(x, y, z, width, depth);
                            }

                            public boolean occupied(int x, int y, int z, int width, int depth) {
                                return playerOccupied(x, y, z, width, depth)
                                        || city != null
                                                && CityOccupancy.overlaps(
                                                        city.frame(), x, y, z, width, 7, depth);
                            }

                            public void apply(List<Protocol.Edit> batch) {
                                applyCityEdits(batch);
                            }
                        },
                        terrain,
                        savedCity,
                        production);
        filtering = mode == Subscriptions.Mode.FILTER;
        if (!profile.mixed() && mode != Subscriptions.Mode.OFF && (city.config().city() || profile != SessionProfile.STAGING && !profile.detail()))
            throw new IllegalArgumentException("Subscriptions require staging or detail Sandbox");
        if (profile.detail() && !filtering)
            throw new IllegalArgumentException("Detail and mixed sessions require --subscriptions filter");
        subscriptions = mode == Subscriptions.Mode.OFF ? null : new Subscriptions(spatial,
                id -> peers.containsKey(id) ? peers.get(id).pose : null, drops::get, 32, 40);
        city.loadHistory(citySave);
        bridges = new BridgeAuthority(new dev.jayms.BlockRaycaster.View() {
            public Terrain terrain() { return terrain; }
            public ModelLibrary models() { return models; }
            public boolean isLoaded(int x,int y,int z) {
                return new Protocol.Edit(x,y,z,Blocks.AIR).validFor(terrain.version);
            }
            public int getBlock(int x,int y,int z) { return block(x,y,z); }
            public SparseVoxelOctree cell(int x,int y,int z) { return voxels.cell(x,y,z); }
        }, edits, this::playerOccupied, this::commitBridge);
        if (journal!=null) {
            if (city.config().city()) throw new IOException("Bridge checkpoint requires Sandbox");
            bridges.restore(journal);
        }
        bridgeTime = streams.bridgeNanos();
        city.collectHistory();
        this.tls = Objects.requireNonNull(tls);
        deadlines.setRemoveOnCancelPolicy(true);
        listener = new ServerSocket();
        listener.bind(new InetSocketAddress(bind, port));
        deadlines.scheduleWithFixedDelay(() -> {
            long now = System.nanoTime();
            for (var peer : writers) peer.checkAge(now);
        }, 100, 100, TimeUnit.MILLISECONDS);
        // Leave a command-processing window after slow city ticks. Fixed-rate catch-up can
        // monopolize this server monitor; simulation time already uses actual elapsed time.
        if (profile.mixed())
            // Spread 20 Hz detail and 5 Hz City updates over consecutive writer groups.
            saves.scheduleAtFixedRate(this::sendDetail, 12500, 12500, TimeUnit.MICROSECONDS);
        else if (profile.detail())
            saves.scheduleAtFixedRate(this::sendDetail, 50, 50, TimeUnit.MILLISECONDS);
        saves.scheduleWithFixedDelay(this::tickItems, 100, 100, TimeUnit.MILLISECONDS);
        saves.scheduleAtFixedRate(this::autosave, 60, 60, TimeUnit.SECONDS);
    }

    public int port() {
        return listener.getLocalPort();
    }

    public void run() throws IOException {
        while (running) {
            try {
                Socket socket = listener.accept();
                if (!pendingLogins.tryAcquire()) {
                    metrics.reject(Rejection.CONNECTION_LIMIT);
                    socket.close();
                    continue;
                }
                admissions.add(socket);
                ScheduledFuture<?> timeout = null;
                try {
                    if (!running) throw new SocketException("Server stopped");
                    socket.setTcpNoDelay(true);
                    socket.setSoTimeout(15000);
                    var deadline = deadlines.schedule(() -> abortAdmission(socket),
                            streams.admissionTimeoutMillis(), TimeUnit.MILLISECONDS);
                    timeout = deadline;
                    workers.submit(() -> handle(socket, deadline));
                } catch (IOException | RuntimeException e) {
                    if (timeout != null) timeout.cancel(false);
                    pendingLogins.release();
                    abortAdmission(socket);
                    throw e;
                }
            } catch (SocketException e) {
                if (running) throw e;
            } catch (RejectedExecutionException e) {
                if (running) throw e;
            }
        }
    }

    private synchronized boolean allowAttempt(String address) {
        long now = System.nanoTime();
        attempts.entrySet().removeIf(e -> now - e.getValue().start > 300_000_000_000L);
        if (attempts.size() >= 4096 && !attempts.containsKey(address)) return false;
        AttemptWindow window = attempts.getOrDefault(address, new AttemptWindow(now, 0));
        attempts.put(address, new AttemptWindow(window.start, window.count + 1));
        return window.count < 20;
    }

    private void authReply(DataOutputStream out, boolean success, String message)
            throws IOException {
        out.writeInt(Protocol.MAGIC);
        out.writeInt(profile.version);
        out.writeBoolean(success);
        out.writeUTF(message);
        out.flush();
    }

    // Close TCP directly. A graceful SSLSocket close may wait for the very
    // TLS write that the deadline must interrupt. No server or save lock here.
    private void abortAdmission(Socket transport) {
        if (admissions.remove(transport)) {
            try {
                transport.close();
            } catch (IOException ignored) {}
        }
    }

    private SSLSocket secure(Socket transport) throws IOException {
        var socket = (SSLSocket) tls.getSocketFactory().createSocket(transport,
                transport.getInetAddress().getHostAddress(), transport.getPort(), true);
        socket.setUseClientMode(false);
        socket.setEnabledProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
        return socket;
    }

    private void handle(Socket transport, ScheduledFuture<?> deadline) {
        Peer peer = null;
        String username = null;
        boolean reserved = false, snapshotHeld = false;
        ServerMetrics.Input input = null;
        ServerMetrics.Output output = null;
        boolean handedOff = false;
        try (transport; var socket = secure(transport)) {
            input = metrics.new Input(new BufferedInputStream(socket.getInputStream()));
            output = metrics.new Output(new BufferedOutputStream(streams.socket(socket)));
            var in = new DataInputStream(input);
            var out = new DataOutputStream(output);
            input.family = Family.AUTH;

            if (in.readInt() != Protocol.MAGIC || in.readInt() != profile.version) {
                input.fail();
                metrics.reject(Rejection.VERSION);
                output.family = Family.AUTH;
                authReply(out, false, "Client version mismatch; download the latest client.");
                return;
            }
            boolean allowed = allowAttempt(socket.getInetAddress().getHostAddress());
            if (!allowed || !hashing.tryAcquire()) {
                input.fail();
                metrics.reject(allowed ? Rejection.HASH_BUSY : Rejection.LOGIN_RATE);
                output.family = Family.AUTH;
                authReply(out, false, "Too many login attempts. Try again later.");
                return;
            }
            boolean authenticated;
            try {
                int action = in.readUnsignedByte();
                username = Protocol.readText(in, 16);
                char[] password = Protocol.readText(in, 128).toCharArray();
                input.complete(Family.AUTH);
                output.family = Family.AUTH;
                try {
                    authenticated =
                            action == Protocol.REGISTER
                                    ? accounts.register(username, password)
                                    : action == Protocol.LOGIN
                                            && accounts.authenticate(username, password);
                } catch (IOException e) {
                    metrics.reject(Rejection.AUTH);
                    authReply(out, false, e.getMessage());
                    return;
                } finally {
                    Arrays.fill(password, '\0');
                }
            } finally {
                hashing.release();
            }
            if (!authenticated) {
                metrics.reject(Rejection.AUTH);
                authReply(out, false, "Login failed or username unavailable.");
                return;
            }
            username = AccountStore.normalize(username);
            Map<String, Protocol.Edit> snapshot;
            BrickEdits.Frame baseline = null;
            List<ChunkStream.Spawn> spawn = null;
            List<Participant> initialPlayers;
            Subscriptions.View initialView;
            Map<Integer, ItemDrop> initialDrops;
            ModelLibrary initialModels;
            Inventory initialInventory;
            int initialHealth;
            CityFrame initialCity;
            synchronized (this) {
                if (!running || sessions.size() >= profile.capacity) {
                    metrics.reject(Rejection.FULL_OR_STOPPING);
                    authReply(out, false, SessionProfile.FULL);
                    return;
                }
                if (sessions.contains(username)) {
                    metrics.reject(Rejection.DUPLICATE);
                    authReply(out, false, "This account is already playing.");
                    return;
                }
                if (!snapshots.tryAcquire()) {
                    metrics.reject(Rejection.SNAPSHOT_BUSY);
                    authReply(out, false, SessionProfile.SNAPSHOT_BUSY);
                    return;
                }
                snapshotHeld = true;
                sessions.add(username);
                reserved = true;
                metrics.reserved.incrementAndGet();
                pendingLogins.release();
                peer = new Peer(transport, output, username, safeSpawn(ids.incrementAndGet()));
                metrics.outboxes.add(peer.box);
                inventories.computeIfAbsent(username, k -> new Inventory());
                health.putIfAbsent(username, 20);
                if (chunks != null) {
                    spawn = peer.view.spawn(peer.pose);
                    snapshot = Map.of();
                } else if (profile == SessionProfile.BRICKS) {
                    baseline = BrickEdits.Frame.snapshot(terrain.version, edits);
                    joining.add(peer);
                    snapshot = Map.of();
                } else snapshot = new LinkedHashMap<>(edits);
                // Freeze the poses and their model library at the same lock cut.
                initialView = plan(peer, EMPTY);
                initialPlayers = new ArrayList<>();
                var snapshotIds = selected(peer, initialView);
                for (var player : peers.values())
                    if (!filtering || snapshotIds.contains(player.pose.id()))
                        initialPlayers.add(new Participant(player.pose, player.name));
                initialDrops = visibleDrops(initialView);
                initialModels = models.copy();
                initialInventory = inventories.get(username).copy();
                initialHealth = health.get(username);
                initialCity = city.frame();
            }
            long started = System.nanoTime();
            peer.box.writing = new Write(started, started);
            authReply(out, true, initialCity.config().city() ? SessionProfile.roadRepairWelcome(username)
                    : SessionProfile.bridgeWelcome(username));
            output.family = Family.SNAPSHOT;
            profile.writeCapabilities(out);
            out.writeInt(peer.pose.id());
            peer.pose.write(out);
            out.writeUTF(username);
            out.writeLong(terrain.seed);
            out.writeInt(terrain.version);
            initialModels.write(out);
            initialInventory.write(out);
            out.writeByte(initialHealth);
            if (spawn != null) ChunkStream.Spawn.write(out,spawn,initialModels);
            else if (baseline != null) BrickEdits.write(out, baseline, initialModels);
            else {
                out.writeInt(snapshot.size());
                for (var e : snapshot.values()) e.write(out);
            }
            out.writeInt(initialPlayers.size());
            for (var p : initialPlayers) {
                p.pose.write(out);
                out.writeUTF(p.name);
            }
            out.writeInt(initialDrops.size());
            for (ItemDrop drop : initialDrops.values()) drop.write(out);
            if (profile.cityStream())
                CityStream.writeLogin(out,city.history.identity(),initialCity,peer.pose);
            else initialCity.write(out, 17);
            out.flush();
            peer.box.writing = null;
            input.family = Family.READY;
            if (in.readUnsignedByte() != Protocol.READY) {
                input.fail();
                metrics.reject(Rejection.INVALID_READY);
                throw new IOException("Expected ready");
            }
            input.complete(Family.READY);
            snapshots.release();
            snapshotHeld = false;
            synchronized (this) {
                if (!running || peer.catchupOverflow) return; // No partial admission or READY acknowledgement.
                peer.enqueue(new Event(Protocol.READY, null, null, null, 0, false));
                for (var model : models.entries())
                    if (initialModels.get(model.id()) == null) peer.enqueue(modelEvent(model));
                if (chunks != null) peer.view.ready(peer.pose);
                else if (joining.remove(peer)) {
                    // The current map alone cannot capture a removed child of an unchanged parent.
                    for (Frame frame : peer.catchup) peer.enqueue(frame);
                    peer.catchup.clear();
                } else {
                    for (var e : edits.values())
                        if (!e.equals(snapshot.get(e.key())))
                            peer.enqueue(new Event(Protocol.BLOCK, null, e, null, 0, true));
                }
                // READY clears the client roster but retains snapshot drops.
                var ready = plan(peer, initialView);
                var readyIds = selected(peer, ready);
                for (var p : peers.values())
                    if (!filtering || readyIds.contains(p.pose.id())) {
                        peer.enqueue(joinFrame(p));
                        if (profile.detail()) peer.sent.put(p.pose.id(), p.latest);
                    }
                var readyDrops = filtering ? visibleDrops(ready) : drops;
                sendInventory(peer);
                for (ItemDrop drop : readyDrops.values())
                    if (!drop.equals(initialDrops.get(drop.id()))) peer.enqueue(dropFrame(drop));
                for (ItemDrop drop : initialDrops.values())
                    if (!readyDrops.containsKey(drop.id())) peer.enqueue(removeFrame(drop));
                var join = joinFrame(peer);
                peer.enqueue(join);
                if (profile.cityStream())
                    peer.publishCity(new CityStream.Publication(++cityRevision,city.frame()),null);
                else peer.enqueue(cityState());
                // Only the deadline or the handoff can claim this transport.
                if (!running || peer.box.stopped() || !admissions.remove(transport))
                    throw new SocketException("Admission expired");
                deadline.cancel(false);
                if (subscriptions != null) subscriptions.install(peer.pose.id(), ready);
                if (filtering && !profile.detail()) for (int id : ready.players()) peers.get(id).enqueue(join);
                else if (!filtering) broadcast(join);
                peers.put(peer.pose.id(), peer);
                spatial.track(peer.pose);
                if (profile.detail())
                    for (int id : ready.players()) refresh(peers.get(id), false);
                peer.box.ready = true;
                handedOff = true;
                writers.add(peer);
                peer.startWriter();
            }
            long second = System.nanoTime();
            int messages = 0, repairs = 0;
            while (running) {
                int type = in.readUnsignedByte();
                input.family = Family.of(type);
                if (System.nanoTime() - second > 1000000000L) {
                    second = System.nanoTime();
                    messages = repairs = 0;
                }
                // ACK throughput follows server-issued credits. A full move can retire and
                // install 2,916 chunks in a second. View.ack rejects unsolicited or reused IDs.
                boolean ack = chunks != null && type == Protocol.CHUNK_ACK;
                boolean repair = chunks != null && type == Protocol.CHUNK_REQUEST;
                if (repair ? ++repairs > 2048 : !ack && ++messages > 120) {
                    input.fail();
                    metrics.reject(Rejection.MESSAGE_RATE);
                    recordTransportFailure(TransportFailure.MESSAGE_RATE);
                    throw new IOException("Message rate exceeded");
                }
                if (profile.cityStream() && type == Protocol.CITY_REQUEST) {
                    synchronized (this) {
                        // Collapse duplicate requests. Service on a publication tick only.
                        peer.cityRepair = true;
                    }
                    input.complete(Family.CITY_REQUEST);
                    continue;
                }
                if (ack || repair) {
                    long id = in.readLong();
                    synchronized (this) {
                        peer.view.ack(id, repair);
                    }
                    input.complete(input.family);
                    continue;
                }
                Protocol.Pose pose = type == Protocol.MOVE ? Protocol.Pose.read(in) : null;
                Protocol.BlockRequest request =
                        type == Protocol.BLOCK ? Protocol.BlockRequest.read(in) : null;
                int swapA = type == Protocol.SWAP ? in.readUnsignedByte() : -1;
                int swapB = type == Protocol.SWAP ? in.readUnsignedByte() : -1;
                if(type==Protocol.HISTORY_QUERY) {
                    var historyRequest=HistoryWire.Request.read(in);
                    input.complete(Family.HISTORY_QUERY);
                    long now=System.nanoTime();
                    if(now-peer.lastHistory<250_000_000L || !peer.historyPending.compareAndSet(false,true)) {
                        metrics.reject(Rejection.HISTORY_RATE);
                        throw new IOException("History query rate exceeded");
                    }
                    peer.lastHistory=now;
                    final Peer historyPeer=peer;
                    workers.submit(()->{
                        try {
                            var bytes=new ByteArrayOutputStream();var response=new DataOutputStream(bytes);
                            response.writeLong(historyRequest.request());
                            try {
                                var reply=city.history.query(historyRequest.city(),historyRequest.request(),historyRequest.ids(),historyRequest.start(),historyRequest.end(),historyRequest.resolution(),historyRequest.limit());
                                response.writeBoolean(true);HistoryWire.write(response,reply);
                            } catch (IllegalArgumentException invalid) {
                                metrics.reject(Rejection.HISTORY_DENIED);
                                response.writeBoolean(false);
                                response.writeUTF(invalid.getMessage());
                            }
                            historyPeer.enqueue(new Event(Protocol.HISTORY_REPLY,null,null,null,0,true,null,null,0,null,null,bytes.toByteArray()));
                        }catch(IOException ignored){historyPeer.disconnect();}

                    });
                    continue;
                }
                int modelRequest = type == Protocol.MODEL_CREATE ? in.readInt() : 0;
                ModelDefinition model =
                        type == Protocol.MODEL_CREATE ? ModelDefinition.read(in) : null;
                int craftRequest = type == Protocol.CRAFT || type == Protocol.DROP_ITEM ? in.readInt() : 0;
                int recipe = type == Protocol.CRAFT ? in.readInt() : -1;
                int batches = type == Protocol.CRAFT ? in.readInt() : 0;
                int dropSlot = type == Protocol.DROP_ITEM ? in.readUnsignedByte() : -1;
                Protocol.Pose craftPose = type == Protocol.CRAFT || type == Protocol.DROP_ITEM ? Protocol.Pose.read(in) : null;
                BridgeWire.Load load = type == Protocol.BRIDGE_LOAD ? BridgeWire.Load.read(in) : null;
                CityCommand cityCommand =
                        type == Protocol.CITY_COMMAND ? CityCommand.read(in) : null;
                switch (type) {
                    case Protocol.BRIDGE_SUBSCRIBE, Protocol.BRIDGE_LOAD,
                            Protocol.CITY_COMMAND, Protocol.MOVE, Protocol.BLOCK, Protocol.SWAP,
                            Protocol.CRAFT, Protocol.DROP_ITEM, Protocol.MODEL_CREATE -> input.complete(input.family);
                    default -> {
                        input.family = Family.UNKNOWN;
                        input.fail();
                        metrics.reject(Rejection.UNKNOWN_MESSAGE);
                        recordTransportFailure(TransportFailure.UNKNOWN_MESSAGE);
                        throw new IOException("Unknown message");
                    }
                }
                if (type == Protocol.CITY_COMMAND) cityCommandStage = CityCommandStage.WAITING;
                var sample = metrics.new Sample(Operation.COMMAND);
                synchronized (this) {
                    try (sample) {
                        sample.acquired();
                        if (type == Protocol.BRIDGE_SUBSCRIBE) awaitBridge();
                        if (!running) return;
                        if (type == Protocol.BRIDGE_SUBSCRIBE) {
                            if (city.config().city() || peer.bridge != null)
                                throw new IOException("Invalid bridge subscription");
                            peer.bridge = bridges.new Subscription();
                            peer.enqueue(bridges.ready(peer.name).frame());
                            sendBridge(peer);
                        } else if (type == Protocol.BRIDGE_LOAD) {
                            if (peer.bridge == null) throw new IOException("Missing bridge subscription");
                            advanceBridges();
                            awaitBridge();
                            var requester = peer;
                            bridges.request(peer.name,peer.pose,canLoadBridge(peer),load).thenAccept(result -> {
                                requester.enqueue(result.frame());
                                for (var recipient : peers.values()) sendBridge(recipient);
                            });
                        } else if (type == Protocol.CITY_COMMAND) {
                            cityCommandStage = CityCommandStage.RUNNING;
                            String result;
                            long now = System.nanoTime();
                            if (now - peer.lastCity < 500_000_000L) {
                                metrics.reject(Rejection.CITY_RATE);
                                result = "Wait briefly before another city command";
                            } else {
                                peer.lastCity = now;
                                result = city.command(cityCommand, peer.pose.id(), peer.pose);
                            }
                            peer.enqueue(new Event(Protocol.CITY_RESULT, null, null, result, 0, true));
                            cityCommandStage = CityCommandStage.REPLY_QUEUED;
                            if (!profile.cityStream()) broadcast(cityState());
                        } else if (type == Protocol.MOVE) {
                            checkPose(peer, pose);
                            updateHealth(peer, pose);
                            sendBridge(peer);
                            city.riderMoved(peer.pose.id(), peer.pose);
                            publishPose(peer, !profile.detail() || peer.pose == pose, true);
                        } else if (type == Protocol.BLOCK) {
                            // The edit carries the exact pose when clicked, ordered ahead of this
                            // mutation.
                            checkPose(peer, request.pose());
                            move(peer, request.pose());
                            var e = request.edit();
                            var p = peer.pose;
                            int current = e.validFor(terrain.version) ? voxels.region(e) : 0;
                            double distance =
                                    Math.pow(e.minX() + e.size() / 2 - p.x(), 2)
                                            + Math.pow(e.minY() + e.size() / 2 - p.y() - 1.6, 2)
                                            + Math.pow(e.minZ() + e.size() / 2 - p.z(), 2);
                            boolean accepted =
                                    e.validFor(terrain.version)
                                            && models.has(e.type())
                                            && bridges.permits(e)
                                            && distance <= 49
                                            && (e.type() != 0 || drops.size() < 100000)
                                            && (e.type() == 0
                                                    ? current != 0 && current != Blocks.PARTIAL
                                                    : current == 0)
                                            && (e.type() == 0
                                                    || request.slot() >= 0
                                                            && request.slot() < Inventory.HOTBAR
                                                            && inventories
                                                                            .get(peer.name)
                                                                            .type(request.slot())
                                                                    == e.type()
                                                            && inventories
                                                                            .get(peer.name)
                                                                            .count(request.slot())
                                                                    > 0)
                                            && (e.type() == 0
                                                    || !playerOccupied(e))
                                            && (e.type() == 0
                                                    || !CityOccupancy.overlaps(city.frame(), e));
                            if (accepted) {
                                if (e.type() != 0)
                                    inventories.get(peer.name).take(request.slot(), e.type());
                                else {
                                    ItemDrop drop =
                                            new ItemDrop(
                                                    ++nextDrop,
                                                    current,
                                                    1,
                                                    e.minX() + e.size() / 2,
                                                    e.minY() + .35f,
                                                    e.minZ() + e.size() / 2);
                                    addDrop(drop);
                                    publishDrop(drop);
                                }
                                sendInventory(peer);
                                bridges.edited(e);
                                voxels.apply(e);
                                WorldVoxels.remember(edits, e);
                                if (chunks != null) publishChunks(List.of(e));
                                else if (profile == SessionProfile.BRICKS)
                                    brickDelta(edits.revision() - 1, List.of(e));
                                else broadcast(new Event(Protocol.BLOCK, null, e, null, 0, true));
                                publishPose(peer, false, true);
                            } else publishPose(peer, false, false);
                            if (!accepted) metrics.reject(Rejection.EDIT_DENIED);
                            peer.enqueue(
                                    new Event(
                                            Protocol.EDIT_RESULT,
                                            null,
                                            e.withType(accepted ? e.type() : current),
                                            null,
                                            request.requestId(),
                                            accepted,
                                            null,
                                            null,
                                            0,
                                            null,
                                            new Protocol.CellState(
                                                    e.x(),
                                                    e.y(),
                                                    e.z(),
                                                    voxels.cell(e.x(), e.y(), e.z()).copy().freeze())));
                        } else if (type == Protocol.SWAP) {
                            if (swapA >= Inventory.SIZE || swapB >= Inventory.SIZE) {
                                metrics.reject(Rejection.INVALID_SLOT);
                                throw new IOException("Invalid inventory slot");
                            }
                            inventories.get(peer.name).swap(swapA, swapB);
                            sendInventory(peer);
                        } else if (type == Protocol.CRAFT || type == Protocol.DROP_ITEM) {
                            checkPose(peer, craftPose);
                            move(peer, craftPose);
                            publishPose(peer, false, false);
                            boolean accepted=false;
                            String message;
                            if(craftRequest<=peer.lastCraftRequest) message="Repeated inventory request.";
                            else {
                                peer.lastCraftRequest=craftRequest;
                                Inventory current=inventories.get(peer.name);
                                if(type==Protocol.DROP_ITEM) {
                                    if(dropSlot>=Inventory.HOTBAR||current.count(dropSlot)==0) message="Nothing to drop.";
                                    else if(drops.size()>=Crafting.MAX_DROPS||nextDrop==Integer.MAX_VALUE) message="Too many ground items.";
                                    else {
                                        int item=current.type(dropSlot);
                                        var drop=new ItemDrop(++nextDrop,item,1,Items.dropX(peer.pose.x()),peer.pose.y()+.35f,peer.pose.z());
                                        current.take(dropSlot,item); addDrop(drop);
                                        publishDrop(drop);
                                        accepted=true; message="Dropped "+Items.name(item)+".";
                                    }
                                } else {
                                    var result=Crafting.prepare(current,recipe,batches,Crafting.MAX_DROPS-drops.size());
                                    message=result.message();
                                    int needed=Crafting.dropSlots(result.output(),result.excess());
                                    if(result.accepted() && nextDrop>Integer.MAX_VALUE-needed) message="Ground item IDs exhausted.";
                                    else if(result.accepted()) {
                                        List<ItemDrop> prepared=new ArrayList<>();
                                        int excess=result.excess();
                                        for(int i=1;excess>0;i++) {
                                            int n=Math.min(excess,Items.stackLimit(result.output()));
                                            prepared.add(new ItemDrop(nextDrop+i,result.output(),n,peer.pose.x()+.4f,peer.pose.y()+.35f,peer.pose.z()));
                                            excess-=n;
                                        }
                                        inventories.put(peer.name,result.inventory());
                                        for(var drop:prepared) {
                                            addDrop(drop);
                                            publishDrop(drop);
                                        }
                                        nextDrop+=needed; accepted=true;
                                    }
                                }
                            }
                            if(accepted) sendInventory(peer);
                            else metrics.reject(type == Protocol.CRAFT ? Rejection.CRAFT_DENIED : Rejection.DROP_DENIED);
                            peer.enqueue(new Event(Protocol.CRAFT_RESULT,null,null,message,craftRequest,accepted));
                        } else if (type == Protocol.MODEL_CREATE) {
                            String message;
                            boolean accepted = false;
                            boolean limited = System.nanoTime() - peer.lastModel < 2_000_000_000L;
                            try {
                                if (limited)
                                    throw new IOException(
                                            "Wait two seconds before creating another model item");
                                peer.lastModel = System.nanoTime();
                                int existing = models.find(model);
                                int id = existing < 0 ? models.nextId() : existing;
                                if (!inventories.get(peer.name).hasSpace(id))
                                    throw new IOException("Inventory full: make an empty slot first");
                                var entry = models.register(model, peer.name);
                                if (existing < 0) broadcast(modelEvent(entry));
                                inventories.get(peer.name).add(entry.id(), 1);
                                sendInventory(peer);
                                accepted = true;
                                message =
                                        "Created "
                                                + entry.definition().name()
                                                + ". Close the editor and select its hotbar slot to"
                                                + " place it.";
                            } catch (IOException e) {
                                metrics.reject(limited ? Rejection.MODEL_RATE : Rejection.MODEL_DENIED);
                                message = e.getMessage();
                            }
                            peer.enqueue(
                                    new Event(
                                            Protocol.MODEL_RESULT,
                                            null,
                                            null,
                                            message,
                                            modelRequest,
                                            accepted));
                        }
                        sample.success();
                    }
                }
            }
        } catch (IOException e) {
            if (input != null && input.family != null && !(e instanceof EOFException)
                    && !(e instanceof SocketException) && !(e instanceof SocketTimeoutException))
                metrics.reject(Rejection.MALFORMED);
            if (running && peer != null && !(e instanceof EOFException)) {
                TransportFailure reason = e instanceof SocketTimeoutException ? TransportFailure.READ_TIMEOUT
                        : "Invalid movement".equals(e.getMessage()) ? TransportFailure.INVALID_MOVEMENT
                        : "Message rate exceeded".equals(e.getMessage()) ? TransportFailure.MESSAGE_RATE
                        : "Unknown message".equals(e.getMessage()) ? TransportFailure.UNKNOWN_MESSAGE
                        : TransportFailure.READ_IO;
                recordTransportFailure(reason);
            }
            if (running && !(e instanceof EOFException))
                System.out.println("Connection closed: " + e.getMessage());
        } finally {
            admissions.remove(transport);
            deadline.cancel(false);
            if (!reserved) pendingLogins.release();
            if (snapshotHeld) snapshots.release();
            if (input != null) input.fail();
            if (!handedOff && output != null) output.fail();
            if (peer != null) peer.box.stop();
            synchronized (this) {
                if (reserved) {
                    sessions.remove(username);
                    metrics.reserved.decrementAndGet();
                }
                joining.remove(peer);
                if (peer != null) metrics.outboxes.remove(peer.box);
                if (peer != null && peers.remove(peer.pose.id()) != null) {
                    spatial.leave(peer.pose.id());
                    city.release(peer.pose.id());
                    var leave = leaveFrame(peer);
                    if (filtering)
                        for (int id : subscriptions.current(peer.pose.id()).players()) forget(peers.get(id), leave);
                    else broadcast(leave);
                    if (subscriptions != null) subscriptions.install(peer.pose.id(), EMPTY);
                }
            }
        }
    }

    private static final Subscriptions.View EMPTY = new Subscriptions.View(Set.of(),Set.of());

    private Subscriptions.View plan(Peer peer, Subscriptions.View prior) {
        return subscriptions == null ? EMPTY : subscriptions.plan(peer.pose, prior);
    }

    private Map<Integer,ItemDrop> visibleDrops(Subscriptions.View view) {
        if (!filtering) return new LinkedHashMap<>(drops);
        var result = new LinkedHashMap<Integer,ItemDrop>();
        for (int id : view.drops()) result.put(id,drops.get(id));
        return result;
    }

    private static Frame joinFrame(Peer peer) {
        return encode(new Event(Protocol.JOIN, peer.pose, null, peer.name, 0, true), false);
    }

    private static Frame leaveFrame(Peer peer) {
        return encode(new Event(Protocol.LEAVE, peer.pose, null, null, 0, true), false);
    }

    private static Frame dropFrame(ItemDrop drop) {
        return encode(new Event(Protocol.DROP,null,null,null,0,true,null,drop,0), false);
    }

    private static Frame removeFrame(ItemDrop d) {
        return dropFrame(new ItemDrop(d.id(),d.type(),0,d.x(),d.y(),d.z()));
    }

    // Live, non-self deliveries only. Count both directions of membership changes.
    record Traffic(long global, long proposed, long churn) {}
    private long global, proposed, churn;
    synchronized Traffic traffic() { return new Traffic(global, proposed, churn); }

    private long detailTick;

    private Set<Integer> selected(Peer peer, Subscriptions.View view) {
        return profile.detail()
                ? DetailBudget.rank(peer.pose, view.players(), id -> peers.get(id).pose).keySet()
                : view.players();
    }

    private void forget(Peer receiver, Frame leave) {
        if (!profile.detail() || receiver.sent.keySet().remove(leave.entity()))
            receiver.enqueue(leave);
    }

    private int stripe;
    private CityStream.Publication publication;
    private CityFrame publishedFrame;

    private synchronized void sendDetail() {
        if ((stripe & 3) == 0) detailTick++;
        for (var receiver : peers.values()) {
            int id = receiver.pose.id();
            if (!profile.mixed() || (id & 3) == (stripe & 3)) refresh(receiver, true);
            // A City burst can otherwise wake all 256 TLS readers at once. A later
            // login already has a newer cut and must never apply the older frame.
            if (publication != null && (id & 7) == stripe
                    && receiver.cityCursor.revision() < publication.revision()) {
                try {
                    receiver.publishCity(publication,publishedFrame);
                } catch (IOException invalid) {
                    deadlines.execute(receiver::disconnect);
                }
            }
        }
        if (profile.mixed()) stripe = (stripe+1) & 7;
    }

    // A shared immutable frame doubles as a generation token. Keep the last one
    // per directed edge so even a sender that stops between far slots converges.
    private void refresh(Peer receiver, boolean tick) {
        var eligible = subscriptions.current(receiver.pose.id()).players();
        var view = DetailBudget.rank(receiver.pose, eligible, id -> peers.get(id).pose);
        var sent = receiver.sent;
        var it = sent.keySet().iterator();
        while (it.hasNext()) {
            int id = it.next();
            if (!view.containsKey(id)) {
                it.remove();
                receiver.enqueue(leaveFrame(peers.get(id)));
            }
        }
        int near = 0;
        for (var entry : view.entrySet()) {
            int id = entry.getKey();
            var actor = peers.get(id);
            boolean far = entry.getValue();
            if (!far) near++;
            if (!sent.containsKey(id)) {
                receiver.enqueue(joinFrame(actor));
                sent.put(id, actor.latest);
            } else if (tick && actor.latest != sent.get(id) && DetailBudget.due(far, id, detailTick)) {
                receiver.enqueue(far ? actor.distant : actor.latest);
                sent.put(id, actor.latest);
            }
        }
        if (tick) streams.visibility(near, view.size()-near);
    }

    private void publishPose(Peer peer, boolean replaceable, boolean legacyMove) {
        if (!legacyMove && subscriptions == null) return;
        var move = encode(new Event(Protocol.MOVE, peer.pose, null, null, 0, true), replaceable);
        if (!filtering && legacyMove) broadcast(move);
        if (subscriptions == null) return;
        int id = peer.pose.id();
        var old = subscriptions.current(id);
        var next = plan(peer, old);
        subscriptions.install(id, next);
        if (legacyMove) global += peers.size()-1;
        // Mixed readers discard replaceable self poses. Preserve corrections and all legacy echoes.
        if (filtering && legacyMove && (!profile.mixed() || !replaceable)) peer.enqueue(move);
        if (profile.detail()) {
            peer.latest = move;
            peer.distant = new Frame(move.family(), id, replaceable, move.bytes(), 1, true);
        }
        for (int other : old.players()) if (!next.players().contains(other)) {
            proposed += 2;
            churn += 2;
            if (filtering) {
                forget(peers.get(other), leaveFrame(peer));
                forget(peer, leaveFrame(peers.get(other)));
            }
        }
        for (int other : next.players()) {
            if (profile.detail()) {
                if (!replaceable) {
                    var receiver = peers.get(other);
                    if (!receiver.sent.containsKey(id)) refresh(receiver, false);
                    if (receiver.sent.containsKey(id)) {
                        receiver.enqueue(move);
                        receiver.sent.put(id, move);
                    }
                }
            } else if (old.players().contains(other)) {
                proposed++;
                if (filtering) peers.get(other).enqueue(move);
            } else {
                proposed += 2;
                churn += 2;
                if (filtering) {
                    peers.get(other).enqueue(joinFrame(peer));
                    peer.enqueue(joinFrame(peers.get(other)));
                }
            }
        }
        for (int item : old.drops()) if (!next.drops().contains(item)) {
            proposed++;
            churn++;
            if (filtering) peer.enqueue(removeFrame(drops.get(item)));
        }
        for (int item : next.drops()) if (!old.drops().contains(item)) {
            proposed++;
            churn++;
            if (filtering) peer.enqueue(dropFrame(drops.get(item)));
        }
    }

    private void publishDrop(ItemDrop d) {
        var frame = dropFrame(d);
        if (!filtering) broadcast(frame);
        if (subscriptions == null) return;
        global += peers.size();
        var old = subscriptions.watching(d.id());
        var next = subscriptions.update(d);
        for (int id : old) if (!next.contains(id)) {
            proposed++;
            churn++;
            if (filtering) peers.get(id).enqueue(removeFrame(d));
        }
        for (int id : next) {
            proposed++;
            if (!old.contains(id)) churn++;
            if (filtering) peers.get(id).enqueue(frame);
        }
    }

    private void sendInventory(Peer peer) {
        peer.enqueue(
                new Event(
                        Protocol.INVENTORY,
                        null,
                        null,
                        null,
                        0,
                        true,
                        inventories.get(peer.name).copy(),
                        null,
                        health.get(peer.name)));
    }

    synchronized boolean playerOccupied(Protocol.Edit edit) {
        return spatial.occupied(edit, models);
    }

    private void addDrop(ItemDrop drop) {
        drops.put(drop.id(), drop);
        spatial.track(drop);
    }

    private void move(Peer peer, Protocol.Pose pose) {
        peer.pose = pose;
        if (chunks != null) peer.view.move(pose);
        spatial.track(pose);
    }

    private void updateHealth(Peer peer, Protocol.Pose pose) throws IOException {
        move(peer, pose);
        if (pose.flying()) {
            peer.fallTop = pose.y();
            return;
        }
        peer.fallTop = Math.max(peer.fallTop, pose.y());
        boolean grounded =
                solid(
                        pose.x() - .3f,
                        pose.y() - .05f,
                        pose.z() - .3f,
                        pose.x() + .3f,
                        pose.y(),
                        pose.z() + .3f);
        if (grounded) {
            int damage = Math.max(0, (int) Math.floor(peer.fallTop - pose.y() - 3));
            peer.fallTop = pose.y();
            if (damage > 0) {
                int hp = Math.max(0, health.get(peer.name) - damage);
                health.put(peer.name, hp);
                if (hp == 0) {
                    move(peer, safeSpawn(pose.id()));
                    peer.fallTop = peer.pose.y();
                    health.put(peer.name, 20);
                    peer.enqueue(new Event(Protocol.RESPAWN, peer.pose, null, null, 0, true));
                }
                sendInventory(peer);
            }
        }
    }

    private void tickItems() {
        var sample = metrics.new Sample(Operation.TICK);
        synchronized (this) {
            try (sample) {
                sample.acquired();
                tickLocked();
                sample.success();
            }
        }
    }

    private boolean canLoadBridge(Peer peer) {
        var p = peer.pose;
        return running && peers.get(p.id()) == peer && !city.config().city()
                && health.getOrDefault(peer.name,0) > 0 && city.riddenBy(p.id()) == 0
                && !p.flying() && solid(p.x()-.3f,p.y()-.06f,p.z()-.3f,p.x()+.3f,p.y(),p.z()+.3f)
                && !solid(p.x()-.3f,p.y(),p.z()-.3f,p.x()+.3f,p.y()+1.8f,p.z()+.3f);
    }

    private void sendBridge(Peer peer) {
        if (peer.bridge == null) return;
        var message = peer.bridge.next(peer.pose);
        if (message != null) peer.enqueue(message.frame());
    }

    synchronized BridgeJournal bridgeJournal() { return bridges.journal(List.of(),false); }

    synchronized Set<Long> bridgeBodies(dev.jayms.ChunkPos chunk) { return bridges.bodiesIn(chunk); }

    // Only the peer handling a conflicting request waits. No command mutation has begun.
    private void awaitBridge() throws IOException {
        while (running && bridges.committing()) awaitChange();
        if (!running) throw new IOException("Server stopped");
    }

    private void advanceBridges() {
        long now=streams.bridgeNanos();
        bridges.advance(now - bridgeTime);
        bridgeTime = now;
        for (var peer : peers.values()) sendBridge(peer);
    }

    private void tickLocked() {
        if (!running) return;
        long now = System.nanoTime();
        if (!city.config().city()) advanceBridges();
        city.advance((now - lastTick) / 1e9);
        lastTick = now;
        if (++cityTicks % 2 == 0) {
            if (!profile.cityStream()) broadcast(cityState());
            else if (!peers.isEmpty()) {
                var reference = city.frame();
                try {
                    var cut = new CityStream.Publication(++cityRevision,reference);
                    if (profile.mixed()) {
                        publication = cut;
                        publishedFrame = reference;
                    } else for (var peer : peers.values()) peer.publishCity(cut,reference);
                } catch (IOException invalid) {
                    // A frame outside the transport budget must not stop scheduled simulation.
                    for (var peer : peers.values()) deadlines.execute(peer::disconnect);
                }
            }
        }
        if (drops.isEmpty()) return;
        var pickups = spatial.new Pickups();
        var iterator = drops.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            ItemDrop d = entry.getValue();
            float originalY = d.y();
            float y = originalY;
            if (y > Terrain.MIN_Y + .3
                    && !solid(
                            d.x() - .05f,
                            y - .31f,
                            d.z() - .05f,
                            d.x() + .05f,
                            y - .3f,
                            d.z() + .05f)) {
                y = Math.max(Terrain.MIN_Y + .3f, y - .3f);
                d = new ItemDrop(d.id(), d.type(), d.count(), d.x(), y, d.z());
                entry.setValue(d);
                publishDrop(d);
            }
            var pickup = pickups.transfer(d, id -> inventories.get(peers.get(id).name));
            if (pickup != null) {
                sendInventory(peers.get(pickup.player()));
                d = new ItemDrop(d.id(), d.type(), pickup.remaining(), d.x(), d.y(), d.z());
                publishDrop(d);
                if (d.count() == 0) {
                    iterator.remove();
                    spatial.collected(d.id());
                    continue;
                }
                entry.setValue(d);
            }
            if (d.y() != originalY) spatial.track(d);
        }
    }

    private void checkPose(Peer peer, Protocol.Pose pose) throws IOException {
        while (running && bridges.enteringLanding(pose)) awaitChange();
        if (!running) throw new IOException("Server stopped");
        if (!pose.validFor(terrain.version) || pose.id() != peer.pose.id() || !models.has(pose.heldItem())) {
            metrics.reject(Rejection.INVALID_MOVEMENT);
            recordTransportFailure(TransportFailure.INVALID_MOVEMENT);
            throw new IOException("Invalid movement");
        }
    }

    private int block(int x, int y, int z) {
        return voxels.type(x, y, z);
    }

    private Protocol.Pose safeSpawn(int id) throws IOException {
        for (int x = 8; x < 16; x++)
            for (int z = 24; z < 32; z++) {
                int surface = -32;
                for (int y = terrain.maxY(); y >= Terrain.MIN_Y; y--)
                    if (block(x, y, z) != 0) {
                        surface = y;
                        break;
                    }
                var spawn = new Protocol.Pose(id, x + .5f, surface + 1.01f, z + .5f, -90, 0);
                if (surface <= terrain.maxY() - 2 && !bridges.enteringLanding(spawn)) return spawn;
            }
        throw new IOException("Spawn area is blocked; clear space before joining.");
    }

    private boolean solid(float x0, float y0, float z0, float x1, float y1, float z1) {
        for (int x = (int) Math.floor(x0); x < Math.ceil(x1); x++)
            for (int y = (int) Math.floor(y0); y < Math.ceil(y1); y++)
                for (int z = (int) Math.floor(z0); z < Math.ceil(z1); z++) {
                    int type = block(x, y, z);
                    if (type == 0 || type == Blocks.WATER) continue;
                    var model = models.get(type);
                    if (type == Blocks.PARTIAL) {
                        if (voxels.cell(x, y, z)
                                .intersects(x0 - x, y0 - y, z0 - z, x1 - x, y1 - y, z1 - z))
                            return true;
                        continue;
                    }
                    if (model == null
                            || model.definition()
                                    .voxels()
                                    .intersects(x0 - x, y0 - y, z0 - z, x1 - x, y1 - y, z1 - z))
                        return true;
                }
        return false;
    }

    private Event modelEvent(ModelLibrary.Entry model) {
        return new Event(Protocol.MODEL_DEFINE, null, null, null, 0, true, null, null, 0, model);
    }

    private void broadcast(Event event) {
        broadcast(encode(event, false));
    }

    private void broadcast(Frame frame) {
        for (var p : peers.values()) p.enqueue(frame);
    }

    private static Frame encode(Event e, boolean replaceable) {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        try {
            out.writeByte(e.type);
            switch (e.type) {
                case Protocol.MOVE -> e.pose.write(out);
                case Protocol.BLOCK -> e.edit.write(out);
                case Protocol.JOIN -> {
                    e.pose.write(out);
                    out.writeUTF(e.name);
                }
                case Protocol.LEAVE -> out.writeInt(e.pose.id());
                case Protocol.EDIT_RESULT -> {
                    out.writeInt(e.request);
                    out.writeBoolean(e.accepted);
                    e.edit.write(out);
                    e.state.write(out);
                }
                case Protocol.INVENTORY -> {
                    e.inventory.write(out);
                    out.writeByte(e.health);
                }
                case Protocol.DROP -> e.drop.write(out);
                case Protocol.RESPAWN -> e.pose.write(out);
                case Protocol.MODEL_DEFINE -> e.model.write(out);
                case Protocol.MODEL_RESULT -> {
                    out.writeInt(e.request);
                    out.writeBoolean(e.accepted);
                    out.writeUTF(e.name);
                }
                case Protocol.CRAFT_RESULT -> {
                    out.writeInt(e.request);
                    out.writeBoolean(e.accepted);
                    out.writeUTF(e.name);
                }
                case Protocol.CITY_STATE, Protocol.CITY_WORLD, Protocol.HISTORY_REPLY ->
                        out.write(e.payload);
                case Protocol.CITY_RESULT -> out.writeUTF(e.name);
                case Protocol.READY -> {}
                default -> throw new IOException("Unknown queued event");
            }
            return new Frame(Family.of(e.type), e.pose == null ? 0 : e.pose.id(), replaceable, bytes.toByteArray());
        } catch (IOException e1) {
            throw new UncheckedIOException(e1);
        }
    }

    private record Event(
            int type,
            Protocol.Pose pose,
            Protocol.Edit edit,
            String name,
            int request,
            boolean accepted,
            Inventory inventory,
            ItemDrop drop,
            int health,
            ModelLibrary.Entry model,
            Protocol.CellState state,
            byte[] payload) {
        Event(
                int type,
                Protocol.Pose pose,
                Protocol.Edit edit,
                String name,
                int request,
                boolean accepted,
                Inventory inventory,
                ItemDrop drop,
                int health,
                ModelLibrary.Entry model,
                Protocol.CellState state) {
            this(
                    type, pose, edit, name, request, accepted, inventory, drop, health, model,
                    state, null);
        }

        Event(
                int type,
                Protocol.Pose pose,
                Protocol.Edit edit,
                String name,
                int request,
                boolean accepted,
                Inventory inventory,
                ItemDrop drop,
                int health,
                ModelLibrary.Entry model) {
            this(type, pose, edit, name, request, accepted, inventory, drop, health, model, null);
        }

        Event(
                int type,
                Protocol.Pose pose,
                Protocol.Edit edit,
                String name,
                int request,
                boolean accepted,
                Inventory inventory,
                ItemDrop drop,
                int health) {
            this(type, pose, edit, name, request, accepted, inventory, drop, health, null);
        }

        Event(
                int type,
                Protocol.Pose pose,
                Protocol.Edit edit,
                String name,
                int request,
                boolean accepted) {
            this(type, pose, edit, name, request, accepted, null, null, 0, null);
        }
    }

    private final class Peer {
        final ChunkStream.View view = chunks == null ? null : chunks.new View(this::enqueue,streams::deliverChunkDelta,profile.mixed());
        final Socket transport;
        final String name;
        volatile Protocol.Pose pose;
        Frame latest, distant;
        final Map<Integer,Frame> sent = new HashMap<>();
        float fallTop;
        CityStream.Cursor cityCursor;
        boolean cityRepair;
        long lastRepair;

        void publishCity(CityStream.Publication publication, CityFrame reference) throws IOException {
            if (box.stopped()) return;
            long now = System.nanoTime();
            boolean repair = cityRepair && (lastRepair == 0 || now-lastRepair >= 1_000_000_000L);
            var update = publication.update(repair ? null : cityCursor, pose);
            if (cityCursor == null || repair || streams.deliverCityDelta(pose.id(),update.next().revision(),reference)) {
                enqueue(update.overview());
                enqueue(update.local());
            }
            if (!box.stopped()) cityCursor = update.next();
            if (repair) {
                cityRepair = false;
                lastRepair = now;
            }
        }

        long lastModel, lastCity, lastHistory;
        BridgeAuthority.Subscription bridge;
        final java.util.concurrent.atomic.AtomicBoolean historyPending=new java.util.concurrent.atomic.AtomicBoolean();
        int lastCraftRequest;
        // Before READY, retain the same immutable ordered frames sent to live peers.
        final List<Frame> catchup = new ArrayList<>();
        int catchupBytes;
        boolean catchupOverflow;
        final Outbox box = new Outbox(metrics, flushTimers, filtering);
        final ServerMetrics.Output output;

        Peer(Socket transport, ServerMetrics.Output output, String name, Protocol.Pose pose) {
            this.output = output;
            this.transport = transport;
            this.name = name;
            this.pose = pose;
            fallTop = pose.y();
        }

        void enqueue(Event e) {
            if (!box.stopped()) enqueue(encode(e, false));
        }

        void enqueue(Frame frame) {
            if (!box.offer(frame, System.nanoTime())) {
                rejectOutput();
                // Broadcast callers usually hold the world lock.
                try {
                    deadlines.execute(this::disconnect);
                } catch (RejectedExecutionException ignored) {
                    // Shutdown closes both admissions and active transports.
                }
            }
        }

        void rejectOutput() {
            metrics.reject(Rejection.OUTPUT_QUEUE);
            recordTransportFailure(TransportFailure.OUTPUT_QUEUE);
        }

        void checkAge(long now) {
            synchronized (box) {
                if (box.stopped() || !box.expired(now)) return;
                box.stop();
            }
            rejectOutput();
            disconnect();
        }

        void startWriter() {
            workers.submit(() -> {
                try {
                    while (true) {
                        var batch = box.take();
                        if (batch.isEmpty()) break;
                        long started = box.writing.started();
                        output.batch(batch);
                        long flushed = System.nanoTime();
                        box.complete();
                        for (var pending : batch) {
                            if (pending.frame().family() == Family.HISTORY_REPLY) historyPending.set(false);
                            streams.flushed(pose.id(), pending.frame());
                            streams.delivered(pose.id(), pending.queuedAt(), started, flushed,
                                    pending == batch.get(batch.size() - 1));
                        }
                    }
                } catch (IOException e) {
                    if (running && !transport.isClosed()) recordTransportFailure(TransportFailure.WRITE_IO);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    disconnect();
                    box.complete();
                    writers.remove(this);
                }
            });
        }

        void disconnect() {
            box.stop();
            try {
                // Closing the TLS wrapper can wait behind the stalled write.
                transport.close();
            } catch (IOException ignored) {
            }
        }
    }

    private Event cityState() {
        try {
            var bytes = new ByteArrayOutputStream();
            city.frame().write(new DataOutputStream(bytes), 17);
            return new Event(
                    Protocol.CITY_STATE,
                    null,
                    null,
                    null,
                    0,
                    true,
                    null,
                    null,
                    0,
                    null,
                    null,
                    bytes.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // All revision cuts and publication happen under the world owner lock.
    private void brickDelta(long base, List<Protocol.Edit> changes) throws IOException {
        var bytes = new ByteArrayOutputStream();
        bytes.write(Protocol.CITY_WORLD);
        BrickEdits.write(new DataOutputStream(bytes),
                BrickEdits.Frame.delta(terrain.version, base, changes), models);
        var frame = new Frame(Family.CITY_WORLD, 0, false, bytes.toByteArray());
        for (var peer : joining) {
            if (peer.catchupOverflow) continue;
            peer.catchupBytes += frame.bytes().length;
            if (peer.catchup.size() >= 256 || peer.catchupBytes > Outbox.MAX_BYTES) {
                peer.catchupOverflow = true;
                peer.catchup.clear();
                peer.rejectOutput();
            } else peer.catchup.add(frame);
        }
        broadcast(frame);
    }

    /** Trusted simulation batches only. Player requests must go through the normal gameplay checks. */
    synchronized void applyCityEdits(List<Protocol.Edit> batch) {
        // City construction can invoke this callback during server initialization.
        if (bridges != null && !bridges.permits(batch)) throw new IllegalStateException("Bridge reservation");
        publishEdits(batch);
    }

    private void publishChunks(List<Protocol.Edit> batch) {
        chunks.publish(batch, peers.values().stream().map(peer -> peer.view).toList());
    }

    private void publishEdits(List<Protocol.Edit> batch) {
        if (profile == SessionProfile.BRICKS || chunks != null) {
            try {
                for (var e : batch) BrickEdits.validate(e, terrain.version, models);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        if (!edits.canRememberAll(batch)) throw new IllegalStateException("World edit limit exceeded");
        long base = edits.revision();
        for (var edit : batch) {
            if (bridges != null) bridges.edited(edit);
            voxels.apply(edit);
            WorldVoxels.remember(edits, edit);
        }
        if (!running) return; // finish a committed batch during shutdown without broadcasting
        if (chunks != null) {
            publishChunks(batch);
            return;
        }
        for (int start = 0; start < batch.size(); start += 8192) {
            try {
                var bytes = new ByteArrayOutputStream();
                var out = new DataOutputStream(bytes);
                int end = Math.min(start + 8192, batch.size());
                if (profile == SessionProfile.BRICKS) {
                    brickDelta(base + start, batch.subList(start, end));
                    continue;
                }
                out.writeInt(end - start);
                for (int i = start; i < end; i++) batch.get(i).write(out);
                broadcast(
                        new Event(
                                Protocol.CITY_WORLD,
                                null,
                                null,
                                null,
                                0,
                                true,
                                null,
                                null,
                                0,
                                null,
                                null,
                                bytes.toByteArray()));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private void awaitChange() throws IOException {
        try { wait(); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }

    void persist() throws IOException {
        if (save == null) return;
        CompletableFuture<Boolean> barrier;
        synchronized (this) {
            while (running && inFlight != 0) awaitChange();
            if (!running) throw new IOException("Server stopped");
            barrier = submit(List.of(), false);
        }
        awaitSave(barrier);
    }

    private static void awaitSave(CompletableFuture<Boolean> barrier) throws IOException {
        try { barrier.join(); }
        catch (CompletionException failure) { throw new IOException("Checkpoint failed", failure.getCause()); }
    }

    synchronized void autosave() {
        if (running && save != null && inFlight == 0)
            submit(List.of(), false).exceptionally(error -> {
                System.err.println("World save failed: " + error.getMessage());
                return false;
            });
    }

    private CompletableFuture<Boolean> commitBridge(List<Protocol.Edit> batch, boolean settling) {
        if (save != null) return submit(batch, settling).exceptionally(error -> {
            if (error instanceof DurableStore.Uncertain) throw new CompletionException(error);
            return false;
        });
        publishEdits(batch);
        return CompletableFuture.completedFuture(true);
    }

    // Completion and all dependent bridge actions run under this monitor. No disk access here.
    private CompletableFuture<Boolean> submit(List<Protocol.Edit> staged, boolean settling) {
        var done = new CompletableFuture<Boolean>();
        Image image;
        try (var capture = metrics.new Sample(Operation.CAPTURE)) {
            capture.acquired();
            var players = new HashMap<String,Inventory>();
            inventories.forEach((name, inventory) -> players.put(name, inventory.copy()));
            image = new Image(terrain.seed, brickSave, models.copy(), checkpointEdits(staged),
                    players, Map.copyOf(health), List.copyOf(drops.values()),
                    bridges.hasJournal() ? bridges.journal(staged, settling) : null, city.capture());
            capture.success();
        } catch (RuntimeException failure) {
            done.completeExceptionally(failure);
            return done;
        }
        var sample = metrics.new Sample(Operation.CHECKPOINT);
        inFlight++;
        writer.execute(() -> {
            Throwable error = null;
            try (sample) {
                sample.acquired();
                store.commit(UUID.randomUUID(), image.city.hasHistory(), (world, city) -> {
                    image.write(streams.checkpoint(world));
                    image.city.save(city);
                });
                sample.success();
            } catch (IOException | RuntimeException failure) {
                error = failure;
            }
            synchronized (this) {
                inFlight--;
                if (error == null && !staged.isEmpty()) {
                    try { publishEdits(staged); }
                    catch (RuntimeException failure) {
                        // The journal already owns this transition. Restart before any more captures.
                        error = new DurableStore.Uncertain(failure);
                    }
                }
                if (error instanceof DurableStore.Uncertain uncertain) {
                    shutdownFailure = uncertain;
                    // Never send a definitive rejection for an operation that could replay.
                    System.err.println(error.getMessage());
                    if (running) stopLocked();
                    writer.shutdown();
                }
                notifyAll();
                if (error == null) {
                    done.complete(true);
                    if (running && settling) for (var recipient : peers.values()) sendBridge(recipient);
                } else done.completeExceptionally(error);
            }
        });
        return done;
    }

    // Full-cell writes replace all prior subdivisions in the same order as History.remember.
    private BrickEdits.Frame checkpointEdits(List<Protocol.Edit> staged) {
        if (staged.isEmpty()) return BrickEdits.Frame.snapshot(terrain.version,edits);
        var replaced = new HashSet<String>();
        for (var e : staged) replaced.add(e.cellKey());
        var saved = new ArrayList<Protocol.Edit>();
        for (var e : edits.values()) if (!replaced.contains(e.cellKey())) saved.add(e);
        saved.addAll(staged);
        return new BrickEdits.Frame(terrain.version,-1,edits.revision()+staged.size(),saved);
    }

    private record Image(long seed, boolean packed, ModelLibrary models, BrickEdits.Frame frame,
                         Map<String,Inventory> inventories, Map<String,Integer> health, List<ItemDrop> drops,
                         BridgeJournal journal, CitySimulation.Checkpoint city) {
        void write(OutputStream stream) throws IOException {
            try (var out = new DataOutputStream(new BufferedOutputStream(stream))) {
                if (inventories.size() > 10000 || drops.size() > 100000)
                    throw new IOException("Server save capacity exceeded");
                out.writeInt(Protocol.MAGIC);
                out.writeInt(journal != null ? -10 : packed ? -9 : -8);
                out.writeLong(seed);
                out.writeInt(frame.generator());
                models.write(out);
                if (journal != null || packed) BrickEdits.write(out, frame, models);
                else {
                    out.writeInt(frame.edits().size());
                    for (var edit : frame.edits()) edit.write(out);
                }
                out.writeInt(inventories.size());
                for (var e : inventories.entrySet()) {
                    out.writeUTF(e.getKey());
                    e.getValue().write(out);
                    out.writeByte(health.getOrDefault(e.getKey(), 20));
                }
                out.writeInt(drops.size());
                for (var drop : drops) drop.write(out);
                if (journal != null) journal.write(out);
            }
        }
    }

    String subscriptionSummary() {
        if (profile == SessionProfile.STAGING) return "Sandbox subscriptions " + traffic();
        // DETAIL schedules directed deliveries outside the staging proposal counters.
        // Snapshot before disconnecting writers, so in-flight frames may still be absent.
        var sent = metricsSnapshot().sent();
        var summary = new StringBuilder(profile.mixed() ? profile.name()+" flushed snapshot" : "Sandbox DETAIL flushed snapshot (MOVE includes self and ordered poses)");
        for (var family : List.of(Family.MOVE, Family.JOIN, Family.LEAVE, Family.EDIT_RESULT, Family.RESPAWN)) {
            var count = sent.get(family);
            summary.append(" ").append(family).append(" messages=").append(count.messages())
                    .append(" bytes=").append(count.bytes());
        }
        return summary.toString();
    }

    private void stopLocked() {
        running = false;
        notifyAll();
        if (subscriptions != null) System.out.println(subscriptionSummary());
        try { listener.close(); } catch (IOException e) { System.err.println(e.getMessage()); }
        admissions.forEach(this::abortAdmission);
        deadlines.shutdownNow();
        flushTimers.shutdownNow();
        for (var p : peers.values()) p.disconnect();
        workers.shutdownNow();
        saves.shutdownNow();
    }

    @Override
    public void close() throws IOException {
        synchronized (closeLock) {
            // Returning transfers ownership of the save path. Even an interrupted caller
            // must drain every admitted write and wait for the final capture to finish.
            boolean interrupted = Thread.interrupted();
            try {
                CompletableFuture<Boolean> last;
                synchronized (this) {
                    if (running) stopLocked();
                    while (inFlight != 0) {
                        try { wait(); }
                        catch (InterruptedException e) { interrupted = true; }
                    }
                    if (shutdownFailure != null) throw new IOException("Save shutdown failed", shutdownFailure);
                    if (writer.isShutdown() || save == null) return;
                    last = submit(List.of(), false);
                }
                awaitSave(last);
            } catch (IOException failure) {
                if (shutdownFailure == null) shutdownFailure = failure;
                throw failure;
            } finally {
                writer.shutdown();
                while (!writer.isTerminated()) {
                    try { writer.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS); }
                    catch (InterruptedException e) { interrupted = true; }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--practice-server")) {
            dev.jayms.combat.practice.PracticeServer.main(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        SessionProfile profile = SessionProfile.STANDARD;
        var mode = Subscriptions.Mode.OFF;
        String bind = "0.0.0.0", create = null;
        Integer explicitPort = null;
        var terrainOptions = new TerrainOptions();
        long seed = Terrain.DEFAULT_SEED;
        boolean cityGame = false, cycle = true, bricks = false, streamChunks = false, streamCity = false;
        double daySeconds = 1200, startHour = 8;
        String atmospherePreset="earth";double atmosphereHaze=1,atmosphereThickness=1;
        Path save = Path.of("world.dat"),
                accountFile = Path.of("accounts.db"),
                tlsDirectory = Path.of("tls");
        Path productionFile = null;
        for (int i = 0; i < args.length; i++)
            switch (args[i]) {
                case "--pedestrian-spacing", "--mounted-spacing" ->
                    RoadSpacing.configure(args[i], args[++i]);
                case "--production-config" -> productionFile = Path.of(args[++i]);
                case "--game" -> {
                    String value = args[++i];
                    if (!value.equals("city") && !value.equals("sandbox"))
                        throw new IllegalArgumentException("Game must be city or sandbox");
                    cityGame = value.equals("city");
                }
                case "--day-seconds" -> daySeconds = Double.parseDouble(args[++i]);
                case "--start-hour" -> startHour = Double.parseDouble(args[++i]);
                case "--fixed-time" -> cycle = false;
                case "--atmosphere" -> atmospherePreset=args[++i];
                case "--atmosphere-haze" -> atmosphereHaze=Double.parseDouble(args[++i]);
                case "--atmosphere-thickness" -> atmosphereThickness=Double.parseDouble(args[++i]);
                case "--city-stream" -> streamCity = true;
                case "--chunk-stream" -> streamChunks = true;
                case "--brick-edits" -> bricks = true;
                case "--subscriptions" ->
                    mode = Subscriptions.Mode.valueOf(args[++i].toUpperCase(Locale.ROOT));
                case "--session-limit" -> {
                    var limit = args[++i];
                    profile = limit.equals("128") ? SessionProfile.DETAIL : SessionProfile.parse(limit);
                }
                case "--bind" -> bind = args[++i];
                case "--terrain-version", "--alpine-year", "--alpine-season" -> terrainOptions.read(args, i++);
                case "--seed" -> seed = Long.parseLong(args[++i]);
                case "--port" -> explicitPort = Integer.parseInt(args[++i]);
                case "--world" -> save = Path.of(args[++i]);
                case "--accounts" -> accountFile = Path.of(args[++i]);
                case "--tls-dir" -> tlsDirectory = Path.of(args[++i]);
                case "--create-account" -> create = args[++i];
                default ->
                        throw new IllegalArgumentException(
                                "Usage: --session-limit 32|64|128|mixed128|mixed256 [--subscriptions off|shadow|filter] [--brick-edits|--chunk-stream|--city-stream] --bind ADDRESS --port PORT --world FILE --accounts FILE"
                                        + " --tls-dir DIRECTORY --seed NUMBER --terrain-version 1|2|3|4|5|6 --alpine-year 0..16 --alpine-season winter|spring|summer|autumn --create-account NAME"
                                        + " --production-config FILE --pedestrian-spacing BLOCKS --mounted-spacing BLOCKS");
            }
        if (streamCity) {
            if (bricks || streamChunks || profile != SessionProfile.STANDARD || mode != Subscriptions.Mode.OFF)
                throw new IllegalArgumentException("--city-stream requires 32 sessions and exclusive stream mode");
            profile = SessionProfile.CITY;
        }
        if (streamChunks) {
            if (bricks || profile != SessionProfile.STANDARD || mode != Subscriptions.Mode.OFF)
                throw new IllegalArgumentException("--chunk-stream requires 32 sessions, subscriptions off and no --brick-edits");
            profile = SessionProfile.CHUNKS;
        }
        if (bricks) {
            if (profile != SessionProfile.STANDARD)
                throw new IllegalArgumentException("--brick-edits supports 32 sessions");
            profile = SessionProfile.BRICKS;
        }
        int generator = terrainOptions.generator(seed);
        int port = GameIdentity.of(cityGame).launchPort(explicitPort);
        var atmosphere=dev.jayms.net.atmosphere.AtmosphereConfig.preset(atmospherePreset).withHaze(atmosphereHaze).withThickness(atmosphereThickness);
        AccountStore accounts = new AccountStore(accountFile);
        if (create != null) {
            byte[] bytes = new byte[15];
            new SecureRandom().nextBytes(bytes);
            char[] password =
                    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).toCharArray();
            try {
                if (!accounts.register(create, password))
                    throw new IOException("Account already exists");
                System.out.println("Account: " + create + "\nPassword: " + new String(password));
            } finally {
                Arrays.fill(password, '\0');
            }
            return;
        }
        var identity = SecureTransport.server(tlsDirectory);
        try (var server =
                new MultiplayerServer(
                        bind,
                        port,
                        save,
                        accounts,
                        identity.context(),
                        seed,
                        new GameConfig(cityGame, cityGame && cycle, daySeconds, startHour,atmosphere),
                        productionFile == null
                                ? ProductionCatalog.cityGame()
                                : ProductionCatalog.load(productionFile), generator, new Streams() {}, profile, mode)) {
            Runtime.getRuntime()
                    .addShutdownHook(
                            new Thread(
                                    () -> {
                                        try {
                                            server.close();
                                        } catch (IOException e) {
                                            e.printStackTrace();
                                        }
                                    }));
            System.out.println("Voxel One TLS server listening on " + bind + ":" + server.port());
            System.out.println("Certificate SHA-256: " + identity.fingerprint());
            server.run();
        }
    }
}
