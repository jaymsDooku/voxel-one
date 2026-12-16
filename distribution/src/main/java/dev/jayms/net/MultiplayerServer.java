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
        default boolean regionTrial() { return false; }
        default void phase(DurableStore.Phase phase) throws IOException {}
        default boolean deliverCityDelta(int id, long revision, CityFrame reference) { return true; }
        default boolean deliverChunkDelta(BrickEdits.Frame delta) { return true; }
        default void flushed(int id, Frame frame) {}
        default void visibility(int near, int far) {}
        default long worldNanos() { return System.nanoTime(); }
        default void crowd(WorldOwner.Window window, CrowdWork.Sample sample) {}
        default void window(WorldOwner.Window sample) {}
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
    private final SpatialIndex spatial;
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
    private final WorldOwner owner;
    private final WorldEncoder encoder;
    private final DurableStore store;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    // One ordinary capture plus a reserved slot for the one possible pending bridge.
    private int inFlight;
    private CompletableFuture<Void> drained = CompletableFuture.completedFuture(null);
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
        this(bind,port,save,accounts,tls,seed,game,production,requestedGenerator,streams,profile,mode,false);
    }

    private final boolean strict;
    private static final java.util.concurrent.atomic.AtomicLong GENERATIONS =
            new java.util.concurrent.atomic.AtomicLong(new SecureRandom().nextLong());

    MultiplayerServer(String bind, int port, Path save, AccountStore accounts,
            SSLContext tls, long seed, GameConfig game, ProductionCatalog production,
            int requestedGenerator, Streams streams, SessionProfile profile, Subscriptions.Mode mode, boolean strict)
            throws IOException {
        this(bind,port,save,accounts,tls,seed,game,production,requestedGenerator,streams,profile,mode,strict,null);
    }

    private final WorldWorker worker;
    private final FileClaim saveClaim;

    static MultiplayerServer launch(WorldWorker worker, String bind, SecureTransport.ServerIdentity identity,
            long seed, GameConfig game, ProductionCatalog production, int generator,
            SessionProfile profile, Subscriptions.Mode mode, boolean strict) throws IOException {
        var entry = worker.entry();
        if (entry.game() != GameIdentity.of(game.city()) || !entry.pin().equals(identity.fingerprint()))
            throw new IOException("Directory identity mismatch");
        worker.validate(profile);
        var server = new MultiplayerServer(bind,entry.port(),worker.save(),new AccountStore(worker.accounts()),
                identity.context(),seed,game,production,generator,new Streams() {},profile,mode,strict,worker);
        if (worker.provision()) try {
            server.persist();
        } catch (Throwable failure) {
            try { server.close(); } catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
        return server;
    }

    private static void validateSubscriptions(SessionProfile profile, Subscriptions.Mode mode, boolean city) {
        Objects.requireNonNull(mode);
        if (!profile.mixed() && mode != Subscriptions.Mode.OFF
                && (city || profile != SessionProfile.STAGING && !profile.detail()))
            throw new IllegalArgumentException("Subscriptions require staging or detail Sandbox");
        if (profile.detail() && mode != Subscriptions.Mode.FILTER)
            throw new IllegalArgumentException("Detail and mixed sessions require --subscriptions filter");
    }

    private MultiplayerServer(String bind, int port, Path save, AccountStore accounts,
            SSLContext tls, long seed, GameConfig game, ProductionCatalog production,
            int requestedGenerator, Streams streams, SessionProfile profile, Subscriptions.Mode mode,
            boolean strict, WorldWorker worker) throws IOException {
        this.worker = worker;
        this.strict = strict;
        this.profile = Objects.requireNonNull(profile);
        boolean regions = streams.regionTrial();
        if (profile.trial() && !regions || regions && (!"127.0.0.1".equals(bind)
                || mode != Subscriptions.Mode.FILTER || game.city() || !profile.mixed()))
            throw new IllegalArgumentException("Region trials require explicit loopback Sandbox filtering");
        spatial = new SpatialIndex(id -> peers.get(id).pose, regions);
        brickSave = profile == SessionProfile.BRICKS;
        this.streams = streams;
        terrain = new Terrain(seed, requestedGenerator);
        this.save = save;
        this.tls = Objects.requireNonNull(tls);
        if (worker != null) validateSubscriptions(profile,mode,game.city());
        listener = new ServerSocket();
        FileClaim acquired = null;
        try {
            // Hold the actual listening socket before permanently reserving a new ID.
            // No connections are accepted until launch has committed the first checkpoint.
            if (worker != null) {
                listener.bind(new InetSocketAddress(bind,port));
                worker.prepare();
            }
            acquired = save == null ? null : new FileClaim(save);
            saveClaim = acquired;
            store = save == null ? null : new DurableStore(save, streams);
            if (worker != null) worker.verify();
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
            if (worker != null && !worker.provision()
                    && (savedCity == null || savedCity.config().city() != game.city()))
                throw new IOException("Saved game identity mismatch");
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
            if (worker == null) validateSubscriptions(profile,mode,city.config().city());
            subscriptions = mode == Subscriptions.Mode.OFF ? null : new Subscriptions(spatial,
                    id -> {
                        Peer actor = peers.get(id);
                        return actor == null ? null : actor.pose;
                    }, drops::get, 32, 40);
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
            deadlines.setRemoveOnCancelPolicy(true);
            if (worker == null) listener.bind(new InetSocketAddress(bind, port));
            encoder = new WorldEncoder();
            deadlines.scheduleWithFixedDelay(() -> {
                long now = System.nanoTime();
                encoder.checkAge(now);
                for (var peer : writers) peer.checkAge(now);
            }, 100, 100, TimeUnit.MILLISECONDS);
            lastTick = streams.worldNanos();
            owner = new WorldOwner(profile.capacity + 32, profile.mixed(), streams::worldNanos,
                    window -> {
                        streams.window(window);
                        if (profile.mixed()) streams.crowd(window, spatial.work.take());
                    }, profile.detail() ? guarded(this::sendDetail) : () -> {},
                    guarded(this::tickItems), guarded(this::autosave));
        } catch (Throwable failure) {
            try { listener.close(); } catch (IOException close) { failure.addSuppressed(close); }
            if (acquired != null) try { acquired.close(); }
            catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    // A failed simulation may have partially mutated the world. Stop ingress,
    // keep the owner alive to settle storage receipts and avoid a final capture.
    private Runnable guarded(Runnable action) {
        return () -> {
            if (!running) return;
            try { action.run(); }
            catch (RuntimeException failure) {
                shutdownFailure = new IOException("Simulation failed", failure);
                stopWorld();
            }
        };
    }

    <T> T inspect(WorldOwner.Call<T> query) {
        try { return owner.call(query); }
        catch (IOException error) { throw new UncheckedIOException(error); }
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

    private boolean allowAttempt(String address) {
        synchronized (attempts) {
            long now = System.nanoTime();
            attempts.entrySet().removeIf(e -> now - e.getValue().start > 300_000_000_000L);
            if (attempts.size() >= 4096 && !attempts.containsKey(address)) return false;
            AttemptWindow window = attempts.getOrDefault(address, new AttemptWindow(now, 0));
            attempts.put(address, new AttemptWindow(window.start, window.count + 1));
            return window.count < 20;
        }
    }

    private void authReply(DataOutputStream out, boolean success, String message)
            throws IOException {
        out.writeInt(worker == null ? Protocol.MAGIC : WorldDirectory.MAGIC);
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
        class Login {
            Peer peer;
            boolean reserved, held;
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

            void releaseSnapshot() {
                snapshot = null;
                baseline = null;
                spawn = null;
                initialPlayers = null;
                initialView = null;
                initialDrops = null;
                initialModels = null;
                initialInventory = null;
                initialCity = null;
            }

            String reserve(String username, ServerMetrics.Output output) throws IOException {
                if (!running || sessions.size() >= (worker == null ? profile.capacity : worker.entry().limit())) {
                    metrics.reject(Rejection.FULL_OR_STOPPING);
                    return SessionProfile.FULL;
                }
                if (sessions.contains(username)) {
                    metrics.reject(Rejection.DUPLICATE);
                    return "This account is already playing.";
                }
                if (!snapshots.tryAcquire()) {
                    metrics.reject(Rejection.SNAPSHOT_BUSY);
                    return SessionProfile.SNAPSHOT_BUSY;
                }
                held = true;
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
                // Freeze the poses and their model library at the same owner turn.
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
                return null;
            }
        }
        var login = new Login();
        String username = null;
        ServerMetrics.Input input = null;
        ServerMetrics.Output output = null;
        boolean handedOff = false;
        FileClaim session = null;
        try (transport; var socket = secure(transport)) {
            var buffered = new ChunkStream.Input(socket.getInputStream());
            input = metrics.new Input(buffered);
            output = metrics.new Output(new BufferedOutputStream(streams.socket(socket)));
            var in = new DataInputStream(input);
            var out = new DataOutputStream(output);
            input.family = Family.AUTH;

            if (in.readInt() != (worker == null ? Protocol.MAGIC : WorldDirectory.MAGIC) || in.readInt() != profile.version) {
                input.fail();
                metrics.reject(Rejection.VERSION);
                output.family = Family.AUTH;
                authReply(out, false, "Client version mismatch; download the latest client.");
                return;
            }
            if (worker != null && (!Protocol.readText(in, 16).equals(worker.entry().game().key)
                    || !Protocol.readText(in, 32).equals(worker.entry().id()))) {
                authReply(out,false,"Wrong world endpoint");
                return;
            }
            int intent = strict ? in.readUnsignedByte() : 0;
            if (strict && (intent & MovementWire.LOGIN_FLAG) == 0) {
                // Refuse before touching the account or consuming a password-hash slot.
                Protocol.readText(in,16);
                Protocol.readText(in,128);
                input.complete(Family.AUTH);
                output.family = Family.AUTH;
                authReply(out,false,MovementWire.REQUIRED);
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
                int action = strict ? intent & ~MovementWire.LOGIN_FLAG : in.readUnsignedByte();
                username = Protocol.readText(in, 16);
                char[] password = Protocol.readText(in, 128).toCharArray();
                input.complete(Family.AUTH);
                output.family = Family.AUTH;
                try {
                    authenticated =
                            action == Protocol.REGISTER
                                    ? worker == null && accounts.register(username, password)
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
            boolean assign = false;
            if (worker != null) {
                try {
                    session = new FileClaim(worker.home(username));
                } catch (IOException busy) {
                    metrics.reject(Rejection.DUPLICATE);
                    authReply(out,false,"Account busy or unavailable");
                    return;
                }
                String home;
                try { home = worker.readHome(username); }
                catch (IOException failure) {
                    authReply(out,false,"Home unavailable");
                    return;
                }
                assign = home == null;
                if (!assign && !home.equals(worker.entry().id())) {
                    session.close();
                    authReply(out,false,WorldDirectory.HOME + home);
                    return;
                }
            }
            var name = username;
            var sink = output;
            String rejection = owner.call(() -> login.reserve(name, sink));
            if (rejection != null) {
                authReply(out, false, rejection);
                return;
            }
            if (assign) worker.assign(username);
            Peer peer = login.peer;
            long started = System.nanoTime();
            peer.box.writing = new Write(started, started);
            authReply(out, true, (login.initialCity.config().city() ? SessionProfile.roadRepairWelcome(username)
                    : SessionProfile.bridgeWelcome(username)) + (strict ? MovementWire.SUFFIX : ""));
            if (strict) out.writeLong(peer.authority.generation);
            output.family = Family.SNAPSHOT;
            profile.writeCapabilities(out);
            out.writeInt(peer.pose.id());
            peer.pose.write(out);
            out.writeUTF(username);
            out.writeLong(terrain.seed);
            out.writeInt(terrain.version);
            login.initialModels.write(out);
            login.initialInventory.write(out);
            out.writeByte(login.initialHealth);
            if (login.spawn != null) ChunkStream.Spawn.write(out,login.spawn,login.initialModels);
            else if (login.baseline != null) BrickEdits.write(out, login.baseline, login.initialModels);
            else {
                out.writeInt(login.snapshot.size());
                for (var e : login.snapshot.values()) e.write(out);
            }
            out.writeInt(login.initialPlayers.size());
            for (var p : login.initialPlayers) {
                p.pose.write(out);
                out.writeUTF(p.name);
            }
            out.writeInt(login.initialDrops.size());
            for (ItemDrop drop : login.initialDrops.values()) drop.write(out);
            if (profile.cityStream())
                CityStream.writeLogin(out,city.history.identity(),login.initialCity,peer.pose);
            else login.initialCity.write(out, 17);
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
            login.held = false;
            handedOff = owner.call(() -> {
                if (!running || peer.catchupOverflow) return false; // No partial admission or READY acknowledgement.
                peer.enqueue(new Event(Protocol.READY, null, null, null, 0, false));
                for (var model : models.entries())
                    if (login.initialModels.get(model.id()) == null) peer.enqueue(modelEvent(model));
                if (chunks != null) peer.view.ready(peer.pose);
                else if (joining.remove(peer)) {
                    // The current map alone cannot capture a removed child of an unchanged parent.
                    for (Packet frame : peer.catchup) peer.enqueue(frame);
                    peer.catchup.clear();
                } else {
                    for (var e : edits.values())
                        if (!e.equals(login.snapshot.get(e.key())))
                            peer.enqueue(new Event(Protocol.BLOCK, null, e, null, 0, true));
                }
                // READY clears the client roster but retains snapshot drops.
                var ready = plan(peer, login.initialView);
                var readyIds = selected(peer, ready);
                for (var p : peers.values())
                    if (!filtering || readyIds.contains(p.pose.id())) {
                        peer.enqueue(joinFrame(p));
                        if (profile.detail()) peer.sent.put(p.pose.id(), p.latest);
                    }
                var readyDrops = filtering ? visibleDrops(ready) : drops;
                sendInventory(peer);
                for (ItemDrop drop : readyDrops.values())
                    if (!drop.equals(login.initialDrops.get(drop.id()))) peer.enqueue(dropFrame(drop));
                for (ItemDrop drop : login.initialDrops.values())
                    if (!readyDrops.containsKey(drop.id())) peer.enqueue(removeFrame(drop));
                var join = joinFrame(peer);
                peer.enqueue(join);
                if (profile.cityStream())
                    peer.publishCity(new CityCut(++cityRevision,city.frame()),null);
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
                // Keep READY behind the entire admission cut. In particular, an
                // oversized reliable catch-up must fail before any bytes are sent.
                peer.schedule(256, peer::startWriter);
                return true;
            });
            if (!handedOff) return;
            login.releaseSnapshot();
            long second = System.nanoTime();
            int messages = 0, repairs = 0;
            while (running) {
                int tag = in.readUnsignedByte();
                var header = strict && tag == MovementWire.COMMAND ? MovementWire.Header.read(in) : null;
                int type = header == null ? tag : in.readUnsignedByte();
                if (strict && ((header != null) != MovementWire.mutation(type)
                        || header != null && header.extra() != null
                            && type != Protocol.CITY_COMMAND && type != Protocol.BRIDGE_LOAD))
                    throw new IOException("Expected sequenced mutation");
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
                    command(peer, () -> {
                        // Collapse duplicate requests. Service on a publication tick only.
                        peer.cityRepair = true;
                    });
                    input.complete(Family.CITY_REQUEST);
                    continue;
                }
                if (ack || repair) {
                    long id = in.readLong();
                    int count = repair ? 1 : buffered.receipts(in, id);
                    command(peer, () -> {
                        if (repair) peer.view.ack(id, true);
                        else peer.view.acknowledge(id, count);
                    });
                    input.complete(input.family, count);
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
                try (var sample = metrics.new Sample(Operation.COMMAND)) {
                    command(peer, () -> {
                        if (type == Protocol.BRIDGE_SUBSCRIBE || type == Protocol.BRIDGE_LOAD) {
                            if (type == Protocol.BRIDGE_LOAD) advanceBridges();
                            if (bridges.committing()) throw new WorldOwner.Deferred();
                        }
                        var target = request != null ? request.pose() : craftPose != null ? craftPose
                                : pose != null ? pose : header == null ? null : header.extra();
                        if (target != null && bridges.enteringLanding(target)) throw new WorldOwner.Deferred();
                        sample.acquired();
                        if (header != null) {
                            var reason = validate(peer,header,target,type == Protocol.MOVE);
                            if (reason != MovementWire.Reason.ACCEPT) {
                                metrics.reject(Rejection.INVALID_MOVEMENT);
                                reply(peer,header,reason);
                                rejectMutation(peer,request,craftRequest,modelRequest,cityCommand,load);
                                return;
                            }
                        }
                        var origin = strict && target != null ? target : peer.pose;
                        if (type == Protocol.BRIDGE_SUBSCRIBE) {
                            if (city.config().city() || peer.bridge != null)
                                throw new IOException("Invalid bridge subscription");
                            peer.bridge = bridges.new Subscription();
                            peer.enqueue(bridges.ready(peer.name));
                            sendBridge(peer);
                        } else if (type == Protocol.BRIDGE_LOAD) {
                            if (peer.bridge == null) throw new IOException("Missing bridge subscription");
                            var requester = peer;
                            bridges.request(peer.name,origin,canLoadBridge(peer,origin),load).thenAccept(result -> {
                                requester.enqueue(result);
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
                                result = runCityCommand(peer,cityCommand,origin);
                            }
                            peer.enqueue(new Event(Protocol.CITY_RESULT, null, null, result, 0, true));
                            cityCommandStage = CityCommandStage.REPLY_QUEUED;
                            if (!profile.cityStream()) broadcast(cityState());
                        } else if (type == Protocol.MOVE && !strict) {
                            checkPose(peer, pose);
                            updateHealth(peer, pose);
                            sendBridge(peer);
                            city.riderMoved(peer.pose.id(), peer.pose);
                            publishPose(peer, !profile.detail() || peer.pose == pose, true);
                        } else if (type == Protocol.BLOCK) {
                            // The edit carries the exact pose when clicked, ordered ahead of this
                            // mutation.
                            if (!strict) {
                                checkPose(peer, request.pose());
                                move(peer, request.pose());
                            }
                            var e = request.edit();
                            var p = strict ? origin : peer.pose;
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
                                if (!strict) publishPose(peer, false, true);
                            } else if (!strict) publishPose(peer, false, false);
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
                            if (!strict) {
                                checkPose(peer, craftPose);
                                move(peer, craftPose);
                                publishPose(peer, false, false);
                            }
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
                                        var drop=new ItemDrop(++nextDrop,item,1,Items.dropX(craftPose.x()),craftPose.y()+.35f,craftPose.z());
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
                                            prepared.add(new ItemDrop(nextDrop+i,result.output(),n,craftPose.x()+.4f,craftPose.y()+.35f,craftPose.z()));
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
                        if (header != null) reply(peer,header,MovementWire.Reason.ACCEPT);
                        sample.success();
                    });
                }
            }
        } catch (IOException e) {
            Peer peer = login.peer;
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
            Peer peer = login.peer;
            if (!login.reserved) pendingLogins.release();
            if (login.held) snapshots.release();
            if (input != null) input.fail();
            if (!handedOff && output != null) output.fail();
            if (peer != null) peer.box.stop();
            String account = username;
            try (var claim = session) {
                if (login.reserved) owner.control(() -> {
                    sessions.remove(account);
                    metrics.reserved.decrementAndGet();
                    joining.remove(peer);
                    if (peer != null) metrics.outboxes.remove(peer.box);
                    if (peer != null && peers.remove(peer.pose.id(), peer)) {
                        spatial.leave(peer.pose.id());
                        city.release(peer.pose.id());
                        var leave = leaveFrame(peer);
                        if (filtering)
                            for (int id : subscriptions.current(peer.pose.id()).players()) forget(peers.get(id), leave);
                        else broadcast(leave);
                        if (subscriptions != null) subscriptions.install(peer.pose.id(), EMPTY);
                    }
                    return null;
                });
            } catch (IOException stopped) {
                if (running) throw new UncheckedIOException(stopped);
            }
        }
    }

    interface Mutation { void run() throws IOException; }

    private void command(Peer peer, Mutation action) throws IOException {
        owner.call(() -> {
            if (!running || peer.box.stopped() || peers.get(peer.pose.id()) != peer)
                throw new SocketException("Inactive session");
            action.run();
            return null;
        });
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

    private static Packet joinFrame(Peer peer) {
        return packet(new Event(Protocol.JOIN, peer.pose, null, peer.name, 0, true), false);
    }

    private static Packet leaveFrame(Peer peer) {
        return packet(new Event(Protocol.LEAVE, peer.pose, null, null, 0, true), false);
    }

    private static Packet dropFrame(ItemDrop drop) {
        return packet(new Event(Protocol.DROP,null,null,null,0,true,null,drop,0), false);
    }

    private static Packet removeFrame(ItemDrop d) {
        return dropFrame(new ItemDrop(d.id(),d.type(),0,d.x(),d.y(),d.z()));
    }

    // Live, non-self deliveries only. Count both directions of membership changes.
    record Traffic(long global, long proposed, long churn) {}
    private long global, proposed, churn;
    Traffic traffic() { return inspect(() -> new Traffic(global, proposed, churn)); }

    private long detailTick;

    private Set<Integer> selected(Peer peer, Subscriptions.View view) {
        return profile.detail()
                ? DetailBudget.rank(peer.pose, view.players(), id -> peers.get(id).pose).keySet()
                : view.players();
    }

    private void forget(Peer receiver, Packet leave) {
        if (!profile.detail() || receiver.sent.keySet().remove(leave.entity))
            receiver.enqueue(leave);
    }

    private int stripe;
    private static final class CityCut {
        final long revision;
        final CityFrame frame;
        private CityStream.Publication cached;
        final WorldEncoder.Shared shared = new WorldEncoder.Shared(4L * CityStream.MAX);

        CityCut(long revision, CityFrame frame) {
            this.revision = revision;
            this.frame = frame;
        }

        CityStream.Publication publication() throws IOException {
            if (cached == null) cached = new CityStream.Publication(revision,frame);
            return cached;
        }
    }

    private CityCut publication;
    private CityFrame publishedFrame;

    private void sendDetail() {
        if (!running) return;
        if ((stripe & 3) == 0) detailTick++;
        for (var receiver : peers.values()) {
            int id = receiver.pose.id();
            if (!profile.mixed() || (id & 3) == (stripe & 3)) refresh(receiver, true);
            // A City burst can otherwise wake all 256 TLS readers at once. A later
            // login already has a newer cut and must never apply the older frame.
            if (publication != null && (id & 7) == stripe
                    && receiver.cityPlanned < publication.revision)
                receiver.publishCity(publication,publishedFrame);
        }
        if (profile.mixed()) stripe = (stripe+1) & 7;
    }

    // A shared immutable frame doubles as a generation token. Keep the last one
    // per directed edge so even a sender that stops between far slots converges.
    private void refresh(Peer receiver, boolean tick) {
        long start = System.nanoTime();
        var eligible = subscriptions.current(receiver.pose.id()).players();
        var view = receiver.ranking;
        view.update(receiver.pose, eligible, id -> peers.get(id).pose);
        spatial.work.ranked += eligible.size();
        spatial.work.rankNanos += System.nanoTime() - start;
        var send = new ArrayList<Packet>(view.size());
        var sent = receiver.sent;
        var it = sent.keySet().iterator();
        while (it.hasNext()) {
            Integer id = it.next();
            if (!view.contains(id)) {
                it.remove();
                send.add(leaveFrame(peers.get(id)));
            }
        }
        for (int i = 0; i < view.size(); i++) {
            Integer id = view.id(i);
            var actor = peers.get(id);
            boolean far = i >= view.near();
            if (!sent.containsKey(id)) {
                send.add(joinFrame(actor));
                sent.put(id, actor.latest);
            } else if (tick && actor.latest != sent.get(id) && DetailBudget.due(far, id, detailTick)) {
                send.add(far ? actor.distant : actor.latest);
                sent.put(id, actor.latest);
            }
        }
        receiver.enqueueDetail(send);
        spatial.work.refreshNanos += System.nanoTime() - start;
        if (tick) streams.visibility(view.near(), view.size()-view.near());
    }

    private void publishPose(Peer peer, boolean replaceable, boolean legacyMove) {
        if (!legacyMove && subscriptions == null) return;
        var move = packet(new Event(Protocol.MOVE, peer.pose, null, null, 0, true), replaceable);
        if (!filtering && legacyMove) broadcast(move);
        if (subscriptions == null) return;
        int id = peer.pose.id();
        long startPlan = System.nanoTime();
        var old = subscriptions.current(id);
        var next = plan(peer, old);
        subscriptions.install(id, next);
        spatial.work.planNanos += System.nanoTime()-startPlan;
        if (old.players() == next.players()) spatial.work.samePlayers++;
        if (legacyMove) global += peers.size()-1;
        // Mixed readers discard replaceable self poses. Preserve corrections and all legacy echoes.
        if (filtering && legacyMove && (!profile.mixed() || !replaceable)) peer.enqueue(move);
        if (profile.detail()) {
            peer.latest = move;
            peer.distant = new Packet(id, 512, () -> {
                var frame = move.frame();
                return new Frame(frame.family(), id, replaceable, frame.bytes(), 1, true);
            });
        }
        if (old.players() != next.players())
            for (int other : old.players()) if (!next.players().contains(other)) {
                proposed += 2;
                churn += 2;
                if (filtering) {
                    forget(peers.get(other), leaveFrame(peer));
                    forget(peer, leaveFrame(peers.get(other)));
                }
            }
        if (!profile.detail() || !replaceable) {
            for (int other : next.players()) {
                if (profile.detail()) {
                    var receiver = peers.get(other);
                    if (!receiver.sent.containsKey(id)) {
                        long start = System.nanoTime();
                        boolean include = DetailBudget.includes(receiver.pose, peer.pose,
                                subscriptions.current(other).players(), key -> peers.get(key).pose, spatial.work);
                        spatial.work.probeNanos += System.nanoTime()-start;
                        if (!include) continue;
                        refresh(receiver, false);
                    }
                    if (receiver.sent.containsKey(id)) {
                        receiver.enqueue(move);
                        receiver.sent.put(id, move);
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

    boolean playerOccupied(Protocol.Edit edit) {
        return inspect(() -> {
            long start = System.nanoTime();
            boolean occupied = spatial.occupied(edit, models);
            spatial.work.collisionNanos += System.nanoTime() - start;
            return occupied;
        });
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

    private MovementAuthority newAuthority() {
        return new MovementAuthority(GENERATIONS.incrementAndGet(), System.nanoTime(), this::solid);
    }

    private MovementWire.Reason validate(Peer peer, MovementWire.Header h, Protocol.Pose target,
            boolean movement) throws IOException {
        int mount = city.riddenBy(peer.pose.id());
        boolean valid = target == null || target.validFor(terrain.version)
                && target.id() == peer.pose.id() && models.has(target.heldItem());
        var reason = peer.authority.validate(h,peer.pose,target,movement,mount,System.nanoTime(),valid);
        if (reason != MovementWire.Reason.ACCEPT || target == null || h.sample() != h.command())
            return reason;
        updateHealth(peer,target);
        sendBridge(peer);
        city.riderMoved(peer.pose.id(),peer.pose);
        publishPose(peer,peer.pose == target,true);
        return peer.pose == target ? reason : MovementWire.Reason.RESPAWN;
    }

    private void reply(Peer peer, MovementWire.Header h, MovementWire.Reason reason) {
        var reply = new MovementWire.Reply(peer.authority.generation,h.command(),peer.pose,
                city.riddenBy(peer.pose.id()),reason);
        peer.schedule(256, () -> peer.deliver(reply.frame()));
    }

    private void rejectMutation(Peer peer, Protocol.BlockRequest block, int craft, int model,
            CityCommand command, BridgeWire.Load load) {
        String message = "Action cancelled after movement correction";
        if (block != null) {
            var e = block.edit();
            peer.enqueue(new Event(Protocol.EDIT_RESULT,null,e,null,block.requestId(),false,null,null,
                    0,null,new Protocol.CellState(e.x(),e.y(),e.z(),voxels.cell(e.x(),e.y(),e.z()).copy().freeze())));
        } else if (craft != 0) peer.enqueue(new Event(Protocol.CRAFT_RESULT,null,null,message,craft,false));
        else if (model != 0) peer.enqueue(new Event(Protocol.MODEL_RESULT,null,null,message,model,false));
        else if (command != null) {
            peer.enqueue(new Event(Protocol.CITY_RESULT,null,null,message,0,false));
            cityCommandStage = CityCommandStage.REPLY_QUEUED;
        } else if (load != null) peer.enqueue(new BridgeWire.Result(bridges.ready(peer.name).tick(),load.sequence(),0,message));
    }

    private String runCityCommand(Peer peer, CityCommand command, Protocol.Pose origin) {
        var p = peer.pose;
        if (!strict || command.kind() != CityCommand.RIDE) return city.command(command,p.id(),origin);
        int before = city.riddenBy(p.id());
        // CitySimulation checks the click pose. Entering a seat also moves the
        // current player, so check current reach before granting the horse.
        if (before == 0 && origin != p) {
            var horse = city.frame().horses().stream().filter(h -> h.id() == command.value())
                    .findFirst().orElse(null);
            if (horse == null || Math.pow(horse.x()-p.x(),2) + Math.pow(horse.y()-p.y(),2)
                    + Math.pow(horse.z()-p.z(),2) > 25)
                return "Move closer to the horse";
        }
        String result = city.command(command,p.id(),origin);
        return before == city.riddenBy(p.id()) ? result : changeSeat(peer,result);
    }

    private String changeSeat(Peer peer, String result) {
        var p = peer.pose;
        int mount = city.riddenBy(p.id());
        float x = p.x(), y = p.y()-.75f, z = p.z();
        if (mount != 0) {
            var horse = city.frame().horses().stream().filter(h -> h.id() == mount).findFirst().orElseThrow();
            x = horse.x();
            y = horse.y()+.75f;
            z = horse.z();
        }
        var seat = new Protocol.Pose(p.id(),x,y,z,p.yaw(),p.pitch());
        if (mount != 0 && (!peer.authority.clearSeat(seat) || !peer.authority.supported(seat,.75f))) {
            city.release(p.id());
            return "Horse seat blocked or unsupported";
        }
        peer.authority.changeSeat(mount != 0);
        move(peer,seat);
        peer.fallTop = mount == 0 ? peer.fallTop-.75f : y;
        publishPose(peer,false,true);
        return result;
    }

    private void updateHealth(Peer peer, Protocol.Pose pose) throws IOException {
        move(peer, pose);
        if (pose.flying()) {
            peer.fallTop = pose.y();
            return;
        }
        peer.fallTop = Math.max(peer.fallTop, pose.y());
        float feet = pose.y() - (strict && city.riddenBy(pose.id()) != 0 ? .75f : 0);
        boolean grounded =
                solid(
                        pose.x() - .3f,
                        feet - .05f,
                        pose.z() - .3f,
                        pose.x() + .3f,
                        feet,
                        pose.z() + .3f);
        if (grounded) {
            int damage = Math.max(0, (int) Math.floor(peer.fallTop - pose.y() - 3));
            peer.fallTop = pose.y();
            if (damage > 0) {
                int hp = Math.max(0, health.get(peer.name) - damage);
                health.put(peer.name, hp);
                if (hp == 0) {
                    if (strict) {
                        city.release(pose.id());
                        peer.authority = newAuthority();
                    }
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
        try (sample) {
            sample.acquired();
            tickWorld();
            sample.success();
        }
    }

    private boolean canLoadBridge(Peer peer, Protocol.Pose p) {
        return running && peers.get(p.id()) == peer && !city.config().city()
                && health.getOrDefault(peer.name,0) > 0 && city.riddenBy(p.id()) == 0
                && !p.flying() && solid(p.x()-.3f,p.y()-.06f,p.z()-.3f,p.x()+.3f,p.y(),p.z()+.3f)
                && !solid(p.x()-.3f,p.y(),p.z()-.3f,p.x()+.3f,p.y()+1.8f,p.z()+.3f);
    }

    private void sendBridge(Peer peer) {
        if (peer.bridge == null) return;
        var message = peer.bridge.next(peer.pose);
        if (message != null) peer.enqueue(message);
    }

    BridgeJournal bridgeJournal() { return inspect(() -> bridges.journal(List.of(),false)); }

    Set<Long> bridgeBodies(dev.jayms.ChunkPos chunk) { return inspect(() -> bridges.bodiesIn(chunk)); }

    private void advanceBridges() {
        long now=streams.bridgeNanos();
        bridges.advance(now - bridgeTime);
        bridgeTime = now;
        for (var peer : peers.values()) sendBridge(peer);
    }

    private void tickWorld() {
        if (!running) return;
        long now = streams.worldNanos();
        if (!city.config().city()) advanceBridges();
        city.advance((now - lastTick) / 1e9);
        lastTick = now;
        if (++cityTicks % 2 == 0) {
            if (!profile.cityStream()) broadcast(cityState());
            else if (!peers.isEmpty()) {
                var reference = city.frame();
                var cut = new CityCut(++cityRevision,reference);
                if (profile.mixed()) {
                    publication = cut;
                    publishedFrame = reference;
                } else for (var peer : peers.values()) peer.publishCity(cut,reference);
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
            long start = System.nanoTime();
            var pickup = pickups.transfer(d, id -> inventories.get(peers.get(id).name));
            spatial.work.pickupNanos += System.nanoTime() - start;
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
        broadcast(packet(event, false));
    }

    private void broadcast(Packet packet) {
        if (peers.isEmpty()) return;
        var audience = List.copyOf(peers.values());
        Runnable reject = () -> audience.forEach(Peer::overflow);
        if (!encoder.offer(packet.charge + 32L * audience.size(), () -> {
            Frame frame = packet.frame();
            for (Peer peer : audience) peer.deliver(frame);
        }, reject)) reject.run();
    }

    interface Format { Frame encode() throws IOException; }

    // The owner uses identity as a generation. Only the encoder touches the cache.
    private static final class Packet {
        final int entity;
        final long charge;
        private final Format format;
        private Frame cached;

        Packet(int entity, long charge, Format format) {
            this.entity = entity;
            this.charge = charge;
            this.format = format;
        }

        Frame frame() throws IOException {
            if (cached == null) cached = format.encode();
            return cached;
        }
    }

    private static Packet packet(Event event, boolean replaceable) {
        long charge = event.state != null || event.model != null ? 1 << 20 :
                event.inventory != null ? 2048 : 512;
        if (event.payload != null) charge += event.payload.length;
        return new Packet(event.pose == null ? 0 : event.pose.id(), charge, () -> encode(event, replaceable));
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
        final ChunkStream.View view = chunks == null ? null : chunks.new View(this::deliver,streams::deliverChunkDelta,profile.mixed(),
                (bytes, task) -> schedule(bytes, task::run));
        final Socket transport;
        final String name;
        MovementAuthority authority = strict ? newAuthority() : null;
        volatile Protocol.Pose pose;
        Packet latest, distant;
        final DetailBudget.Ranking ranking = profile.detail() ? new DetailBudget.Ranking() : null;
        final Map<Integer,Packet> sent = new HashMap<>();
        float fallTop;
        CityStream.Cursor cityCursor;
        boolean cityRepair;
        long lastRepair;

        long cityPlanned;

        void publishCity(CityCut cut, CityFrame reference) {
            if (box.stopped()) return;
            long now = System.nanoTime();
            boolean repair = cityRepair && (lastRepair == 0 || now-lastRepair >= 1_000_000_000L);
            var location = pose;
            cityPlanned = cut.revision;
            schedule(1024, cut.shared, () -> {
                var update = cut.publication().update(repair ? null : cityCursor, location);
                if (cityCursor == null || repair || streams.deliverCityDelta(location.id(),update.next().revision(),reference)) {
                    deliver(update.overview());
                    deliver(update.local());
                }
                if (!box.stopped()) cityCursor = update.next();
            });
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
        final List<Packet> catchup = new ArrayList<>();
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

        void schedule(long charge, WorldEncoder.Encode task) {
            schedule(charge, null, task);
        }

        void schedule(long charge, WorldEncoder.Shared shared, WorldEncoder.Encode task) {
            if (!box.stopped() && !encoder.offer(charge, shared, () -> {
                if (!box.stopped()) task.run();
            }, this::overflow)) overflow();
        }

        void enqueue(BridgeWire.Message message) {
            schedule(65536, () -> deliver(message.frame()));
        }

        void enqueue(Event e) { enqueue(packet(e, false)); }

        // One FIFO job per receiver. Preserve leave/join/move order, all
        // retained byte charges and individual Outbox replacement fences.
        void enqueueDetail(List<Packet> packets) {
            if (packets.isEmpty()) return;
            var batch = List.copyOf(packets);
            long bytes = 0;
            for (var packet : batch) bytes += packet.charge;
            schedule(bytes, () -> {
                for (var packet : batch) {
                    if (box.stopped()) break;
                    deliver(packet.frame());
                }
            });
        }

        void enqueue(Packet packet) {
            schedule(packet.charge, () -> deliver(packet.frame()));
        }

        void deliver(Frame frame) {
            if (!box.stopped() && !box.offer(frame, System.nanoTime())) overflow();
        }

        void overflow() {
            if (!failed.compareAndSet(false, true)) return;
            box.stop();
            rejectOutput();
            try { deadlines.execute(this::disconnect); }
            catch (RejectedExecutionException ignored) { /* shutdown closes transports */ }
        }

        final java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();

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
            box.ready = true;
            writers.add(this);
            try {
                workers.submit(this::writeLoop);
            } catch (RejectedExecutionException stopped) {
                writers.remove(this);
                if (running) throw stopped;
            }
        }

        private void writeLoop() {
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

    private Packet cityState() {
        var frame = city.frame();
        return new Packet(0, 4L * CityStream.MAX, () -> {
            var bytes = new ByteArrayOutputStream();
            bytes.write(Protocol.CITY_STATE);
            frame.write(new DataOutputStream(bytes), 17);
            return new Frame(Family.CITY_STATE, 0, false, bytes.toByteArray());
        });
    }

    private ModelLibrary wireModels;

    private void brickDelta(long base, List<Protocol.Edit> changes) {
        if (peers.isEmpty() && joining.isEmpty()) return;
        if (wireModels == null || wireModels.revision() != models.revision()) wireModels = models.copy();
        var library = wireModels;
        var delta = BrickEdits.Frame.delta(terrain.version, base, changes);
        var frame = new Packet(0, 512 + 128L * changes.size(), () -> {
            var bytes = new ByteArrayOutputStream();
            bytes.write(Protocol.CITY_WORLD);
            BrickEdits.write(new DataOutputStream(bytes), delta, library);
            return new Frame(Family.CITY_WORLD, 0, false, bytes.toByteArray());
        });
        for (var peer : joining) {
            if (peer.catchupOverflow) continue;
            peer.catchupBytes += frame.charge;
            if (peer.catchup.size() >= 256 || peer.catchupBytes > Outbox.MAX_BYTES) {
                peer.catchupOverflow = true;
                peer.catchup.clear();
                peer.rejectOutput();
            } else peer.catchup.add(frame);
        }
        broadcast(frame);
    }

    /** Trusted simulation batches only. Player requests must go through the normal gameplay checks. */
    void applyCityEdits(List<Protocol.Edit> batch) {
        if (owner != null && !owner.current()) {
            var frozen = List.copyOf(batch);
            inspect(() -> {
                if (!running) throw new IOException("Server stopped");
                applyCityEdits(frozen);
                return null;
            });
            return;
        }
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
            int end = Math.min(start + 8192, batch.size());
            if (profile == SessionProfile.BRICKS) {
                brickDelta(base + start, batch.subList(start, end));
                continue;
            }
            var changes = List.copyOf(batch.subList(start, end));
            broadcast(new Packet(0, 512 + 128L * changes.size(), () -> {
                var bytes = new ByteArrayOutputStream();
                var out = new DataOutputStream(bytes);
                out.writeByte(Protocol.CITY_WORLD);
                out.writeInt(changes.size());
                for (var edit : changes) edit.write(out);
                return new Frame(Family.CITY_WORLD, 0, false, bytes.toByteArray());
            }));
        }
    }

    void persist() throws IOException {
        if (save == null) return;
        awaitSave(owner.call(() -> {
            if (!running) throw new IOException("Server stopped");
            if (inFlight != 0) throw new WorldOwner.Deferred();
            return submit(List.of(), false);
        }));
    }

    private static void awaitSave(CompletableFuture<Boolean> barrier) throws IOException {
        try { barrier.join(); }
        catch (CompletionException failure) { throw new IOException("Checkpoint failed", failure.getCause()); }
    }

    void autosave() {
        if (!owner.current()) {
            inspect(() -> { autosave(); return null; });
            return;
        }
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

    // Completion and all dependent bridge actions run on the owner. No disk access here.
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
        if (inFlight++ == 0) drained = new CompletableFuture<>();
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
            Throwable outcome = error;
            try {
                owner.control(() -> {
                    finish(staged, settling, done, outcome);
                    return null;
                });
            } catch (IOException stopped) {
                done.completeExceptionally(stopped);
            }
        });
        return done;
    }

    private void finish(List<Protocol.Edit> staged, boolean settling,
                        CompletableFuture<Boolean> done, Throwable error) {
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
            if (running) stopWorld();
            writer.shutdown();
        }
        try {
            if (error == null) {
                done.complete(true);
                if (running && settling) for (var recipient : peers.values()) sendBridge(recipient);
            } else done.completeExceptionally(error);
        } finally {
            owner.retry();
            if (inFlight == 0) drained.complete(null);
        }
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

    private void stopWorld() {
        running = false;
        owner.retry();
        List<Peer> active = List.copyOf(peers.values());
        String summary = subscriptions == null ? null : subscriptionSummary();
        var shutdown = new Thread(() -> {
            if (summary != null) System.out.println(summary);
            try { listener.close(); } catch (IOException e) { System.err.println(e.getMessage()); }
            admissions.forEach(this::abortAdmission);
            deadlines.shutdownNow();
            flushTimers.shutdownNow();
            for (var p : active) p.disconnect();
            workers.shutdownNow();
        }, "world-transports");
        transports = shutdown;
        shutdown.start();
    }

    private Thread transports;
    private boolean closed;

    @Override
    public void close() throws IOException {
        synchronized (closeLock) {
            // Returning transfers ownership of the save path. Even an interrupted caller
            // must drain every admitted write and wait for the final capture to finish.
            boolean interrupted = Thread.interrupted();
            try {
                if (closed) {
                    if (shutdownFailure != null) throw new IOException("Save shutdown failed", shutdownFailure);
                    return;
                }
                owner.control(() -> {
                    if (running) stopWorld();
                    return drained;
                }).join();
                while (transports.isAlive()) {
                    try { transports.join(); }
                    catch (InterruptedException e) { interrupted = true; }
                }
                if (shutdownFailure != null) throw new IOException("Save shutdown failed", shutdownFailure);
                if (save != null) awaitSave(owner.control(() -> submit(List.of(), false)));
            } catch (IOException failure) {
                if (shutdownFailure == null) shutdownFailure = failure;
                throw failure;
            } finally {
                writer.shutdown();
                while (!writer.isTerminated()) {
                    try { writer.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS); }
                    catch (InterruptedException e) { interrupted = true; }
                }
                owner.close();
                encoder.close();
                if (saveClaim != null) saveClaim.close();
                closed = true;
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--practice-server")) {
            dev.jayms.combat.practice.PracticeServer.main(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        boolean strict = false;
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
        Path productionFile = null, fleetRoot = null, directory = null;
        String worldId = null;
        boolean provision = false, customStorage = false;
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
                case "--strict-movement" -> strict = true;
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
                case "--directory" -> directory = Path.of(args[++i]);
                case "--fleet-root" -> fleetRoot = Path.of(args[++i]);
                case "--world-id" -> worldId = args[++i];
                case "--provision-world" -> provision = true;
                case "--world" -> { customStorage = true; save = Path.of(args[++i]); }
                case "--accounts" -> { customStorage = true; accountFile = Path.of(args[++i]); }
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
        if (directory != null || fleetRoot != null || worldId != null || provision) {
            if (directory == null || fleetRoot == null || worldId == null || customStorage
                    || explicitPort != null || create != null)
                throw new IOException("Specify --directory FILE --fleet-root ROOT --world-id ID without storage or port overrides");
            var entry = new WorldDirectory(directory).lookup(GameIdentity.of(cityGame),worldId);
            var worker = new WorldWorker(entry,fleetRoot,provision);
            var identity = SecureTransport.server(tlsDirectory);
            try (var server = launch(worker, bind, identity, seed,
                    new GameConfig(cityGame, cityGame && cycle, daySeconds, startHour,atmosphere),
                    productionFile == null ? ProductionCatalog.cityGame() : ProductionCatalog.load(productionFile),
                    generator,profile,mode,strict)) {
                serve(server,bind,identity);
            }
            return;
        }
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
                                : ProductionCatalog.load(productionFile), generator, new Streams() {}, profile, mode, strict)) {
            serve(server,bind,identity);
        }
    }

    private static void serve(MultiplayerServer server, String bind, SecureTransport.ServerIdentity identity) throws Exception {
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
