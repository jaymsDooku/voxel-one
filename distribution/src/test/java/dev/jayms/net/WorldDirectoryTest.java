package dev.jayms.net;

import static dev.jayms.GameIdentity.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.GameIdentity;
import dev.jayms.net.city.*;
import dev.jayms.net.mobile.MobileGateway;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(90)
class WorldDirectoryTest {
    @TempDir Path root;
    SecureTransport.ServerIdentity tls;
    static final String HOST = "127.0.0.1", PASSWORD = "test-password";
    Path file;
    int north, south, city;
    WorldDirectory directory;

    @BeforeEach void setup() throws Exception {
        tls = SecureTransport.server(root.resolve("tls"));
        file = root.resolve("directory");
        try (var a = new ServerSocket(0); var b = new ServerSocket(0); var c = new ServerSocket(0)) {
            north = a.getLocalPort();
            south = b.getLocalPort();
            city = c.getLocalPort();
        }
        configure();
        for (var game : new GameIdentity[]{SANDBOX,CITY}) {
            var accounts = new AccountStore(root.resolve(game.key).resolve("accounts.db"));
            accounts.register("Alice",PASSWORD.toCharArray());
            if (game == SANDBOX) accounts.register("Bob",PASSWORD.toCharArray());
        }
    }

    String row(GameIdentity game,String id,int port) {
        return game.key+" "+id+" "+HOST+" "+port+" "+tls.fingerprint()+" 1\n";
    }

    void configure() throws IOException {
        Files.writeString(file,row(SANDBOX,"north",north)+row(SANDBOX,"south",south)+row(CITY,"north",city));
        directory = new WorldDirectory(file);
    }

    MultiplayerServer start(GameIdentity game,String id,boolean provision,long seed) throws Exception {
        var worker = new WorldWorker(directory.lookup(game,id),root,provision);
        var server = MultiplayerServer.launch(worker,HOST,tls,seed,
                game == CITY ? GameConfig.cityGame() : GameConfig.sandbox(),
                ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,SessionProfile.STANDARD,
                Subscriptions.Mode.OFF,true);
        new Thread(() -> {
            try { server.run(); } catch (IOException e) { throw new UncheckedIOException(e); }
        }).start();
        return server;
    }

    MultiplayerClient login(GameIdentity game,int port,String name) throws IOException {
        return new MultiplayerClient(HOST,port,name,PASSWORD.toCharArray(),false,tls.fingerprint(),
                15000,null,directory,game);
    }

    void released(MultiplayerServer worker) throws Exception {
        for (int i=0; i<500 && worker.metricsSnapshot().reservedSessions()!=0; i++) Thread.sleep(10);
        assertEquals(0,worker.metricsSnapshot().reservedSessions());
    }

    @Test void returnAfterMoveThroughDesktopAndGateway() throws Exception {
        try (var entry = start(SANDBOX,"south",true,22)) {
            try (var home = start(SANDBOX,"north",true,11);
                    var cityHome = start(CITY,"north",true,33);
                    var alice = login(SANDBOX,north,"Alice");
                    var other = login(CITY,city,"alice")) {
                assertEquals(11,alice.seed);
                assertEquals(33,other.seed);
                assertThrows(MultiplayerClient.AuthenticationException.class,
                        () -> login(SANDBOX,south,"ALICE"));
            }
            assertThrows(IOException.class, () -> login(SANDBOX,south,"Alice"));
            try (var port = new ServerSocket(0)) { north = port.getLocalPort(); }
            configure();
            try (var home = start(SANDBOX,"north",false,99)) {
                try (var alice = login(SANDBOX,south,"Alice")) {
                    assertEquals(11,alice.seed);
                    assertTrue(alice.strictMovement);
                    assertEquals(32,alice.sessionLimit);
                }
                released(home);
                try (var bob = login(SANDBOX,north,"Bob")) {
                    var error = assertThrows(MultiplayerClient.AuthenticationException.class,
                            () -> login(SANDBOX,south,"Alice"));
                    assertEquals(SessionProfile.FULL,error.getMessage());
                }
                released(home);
                gatewayLogin(home);
                assertEquals(0,entry.metricsSnapshot().reservedSessions());
                assertEquals("north",Files.readString(root.resolve("sandbox/alice.home")));
            }
        }
    }

    private void gatewayLogin(MultiplayerServer home) throws Exception {
        String property = "voxel.worldDirectory";
        String old = System.setProperty(property,file.toString());
        var target = new MobileGateway.Target(HOST,south,tls.fingerprint());
        try (var gateway = new MobileGateway(0,target,target)) {
            gateway.start();
            String json = """
                    {"game":"sandbox","username":"Alice","password":"test-password"}
                    """;
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+gateway.port()+"/mobile/v1/login"))
                    .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
            var response = HttpClient.newHttpClient().send(request,HttpResponse.BodyHandlers.ofString());
            assertEquals(200,response.statusCode());
            assertEquals(1,home.metricsSnapshot().reservedSessions());
        } finally {
            if (old == null) System.clearProperty(property);
            else System.setProperty(property,old);
        }
    }

    @Test void staleWrongGameAndMissingDirectoryEntriesCannotRedirect() throws Exception {
        try (var entry = start(SANDBOX,"south",true,22); var other = start(CITY,"north",true,33)) {
            Files.writeString(root.resolve("sandbox/alice.home"),"north");
            Files.writeString(root.resolve("sandbox/alice.assigned"),"north");
            for (String row : new String[]{"",row(SANDBOX,"north",city),row(SANDBOX,"north",north)}) {
                Files.writeString(file,row(SANDBOX,"south",south)+row);
                directory = new WorldDirectory(file);
                assertThrows(IOException.class, () -> login(SANDBOX,south,"Alice"));
                assertEquals(0,other.metricsSnapshot().reservedSessions());
                assertEquals(0,entry.metricsSnapshot().reservedSessions());
            }
            assertThrows(IOException.class, () -> new MultiplayerClient(HOST,south,"guest",PASSWORD.toCharArray(),
                    true,tls.fingerprint(),15000,null,directory,SANDBOX));
        }
    }

    @Test void lostOrEditedHomeRecordCannotMoveAnAccount() throws Exception {
        try (var home = start(SANDBOX,"north",true,11);
                var entry = start(SANDBOX,"south",true,22)) {
            try (var alice = login(SANDBOX,north,"Alice")) { assertEquals(11,alice.seed); }
            released(home);
            var record = root.resolve("sandbox/alice.home");
            Files.delete(record);
            assertThrows(IOException.class, () -> login(SANDBOX,south,"Alice"));
            assertTrue(Files.notExists(record));
            Files.writeString(record,"south");
            assertThrows(IOException.class, () -> login(SANDBOX,south,"Alice"));
            assertEquals(0,entry.metricsSnapshot().reservedSessions());
        }
    }

    @Test void pendingReadyConsumesLastSlotAndDisconnectReleasesAccount() throws Exception {
        try (var worker = start(SANDBOX,"north",true,11)) {
            try (var socket = SecureTransport.connect(HOST,north,tls.fingerprint())) {
                var out = new DataOutputStream(socket.getOutputStream());
                out.writeInt(WorldDirectory.MAGIC);
                out.writeInt(Protocol.VERSION);
                out.writeUTF("sandbox");
                out.writeUTF("north");
                out.writeByte(Protocol.LOGIN | MovementWire.LOGIN_FLAG);
                out.writeUTF("Alice");
                out.writeUTF(PASSWORD);
                out.flush();
                var in = new DataInputStream(socket.getInputStream());
                assertEquals(WorldDirectory.MAGIC,in.readInt());
                assertEquals(Protocol.VERSION,in.readInt());
                assertTrue(in.readBoolean());
                var full = assertThrows(MultiplayerClient.AuthenticationException.class,
                        () -> login(SANDBOX,north,"Bob"));
                assertEquals(SessionProfile.FULL,full.getMessage());
                assertTrue(Files.notExists(root.resolve("sandbox/bob.home")));
            }
            released(worker);
            try (var alice = login(SANDBOX,north,"alice")) { assertEquals(11,alice.seed); }
        }
    }

    @Test void lastSlotRaceAssignsOnlyTheWinner() throws Exception {
        try (var worker = start(SANDBOX,"north",true,11)) {
            var gate = new CyclicBarrier(2);
            var attempts = new java.util.ArrayList<FutureTask<MultiplayerClient>>();
            for (String name : new String[]{"Alice","Bob"}) {
                var attempt = new FutureTask<MultiplayerClient>(() -> {
                    gate.await();
                    try { return login(SANDBOX,north,name); }
                    catch (MultiplayerClient.AuthenticationException refused) {
                        assertEquals(SessionProfile.FULL,refused.getMessage());
                        return null;
                    }
                });
                attempts.add(attempt);
                new Thread(attempt).start();
            }
            try (var a = attempts.get(0).get(); var b = attempts.get(1).get()) {
                assertNotEquals(a == null,b == null);
                assertEquals(1,worker.metricsSnapshot().reservedSessions());
                assertEquals(a != null,Files.exists(root.resolve("sandbox/alice.home")));
                assertEquals(b != null,Files.exists(root.resolve("sandbox/bob.home")));
            }
        }
    }

    private MultiplayerServer mixed(boolean provision, Subscriptions.Mode mode) throws IOException {
        var worker = new WorldWorker(directory.lookup(SANDBOX,"north"),root,provision);
        return MultiplayerServer.launch(worker,HOST,tls,provision ? 11 : 22,
                GameConfig.sandbox(),ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,
                SessionProfile.MIXED128,mode,false);
    }

    @Test void invalidOptionsAndBusyPortLeaveMixedWorldAvailableForProvisioning() throws Exception {
        Files.writeString(file,row(SANDBOX,"north",north).replace(" 1\n"," 125\n"));
        directory = new WorldDirectory(file);
        assertEquals(125,directory.lookup(SANDBOX,"north").limit());
        assertThrows(IllegalArgumentException.class, () -> mixed(true,Subscriptions.Mode.OFF));
        try (var occupied = new ServerSocket(north,1,InetAddress.getByName(HOST))) {
            assertThrows(BindException.class, () -> mixed(true,Subscriptions.Mode.FILTER));
        }
        assertTrue(Files.notExists(root.resolve("sandbox/world-north.identity")));
        assertTrue(Files.notExists(root.resolve("sandbox/world-north")));
        try (var original = mixed(true,Subscriptions.Mode.FILTER)) {
            assertEquals(north,original.port());
        }
        try (var restarted = mixed(false,Subscriptions.Mode.FILTER)) {
            new Thread(() -> {
                try { restarted.run(); } catch (IOException e) { throw new UncheckedIOException(e); }
            }).start();
            try (var alice = login(SANDBOX,north,"Alice")) {
                assertEquals(11,alice.seed);
                assertEquals(128,alice.sessionLimit);
            }
        }
    }

    @Test void missingSaveCannotBeRecreatedAndLimitIsBounded() throws Exception {
        try (var server = start(SANDBOX,"north",true,11)) { assertEquals(north,server.port()); }
        Path folder = root.resolve("sandbox/world-north");
        Files.delete(folder.resolve("world.dat"));
        assertThrows(IOException.class, () -> start(SANDBOX,"north",false,22));
        Files.move(folder,root.resolve("archive"));
        assertThrows(IOException.class, () -> start(SANDBOX,"north",true,22));
        Files.writeString(file,row(SANDBOX,"south",south).replace(" 1\n"," 33\n"));
        directory = new WorldDirectory(file);
        assertThrows(IOException.class, () -> start(SANDBOX,"south",true,22));
        Files.writeString(file,row(SANDBOX,"../south",south));
        assertThrows(IOException.class, () -> new WorldDirectory(file));
    }
}
