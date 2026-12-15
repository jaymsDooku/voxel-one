package dev.jayms.net;

import dev.jayms.net.BridgeWire.*;
import dev.jayms.net.Protocol.*;
import dev.jayms.net.city.*;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class NetworkBridgeTest {
    @TempDir Path directory;
    private SecureTransport.ServerIdentity tls;
    private AccountStore accounts;
    private final Map<Integer,List<Edit>> observed = new HashMap<>();

    @BeforeEach void accounts() throws Exception {
        tls = SecureTransport.server(directory.resolve("tls"));
        accounts = new AccountStore(null);
        for (String name : List.of("alice","bob","visitor"))
            accounts.register(name,"test-password".toCharArray());
    }

    private MultiplayerServer start(SessionProfile profile, Path save) throws Exception {
        var server = new MultiplayerServer("127.0.0.1",0,save,accounts,tls.context(),
                Terrain.DEFAULT_SEED,GameConfig.sandbox(),ProductionCatalog.cityGame(),3,profile);
        var listener = new FutureTask<Void>(() -> { server.run(); return null; });
        new Thread(listener).start();
        return server;
    }

    private MultiplayerClient join(MultiplayerServer server,String name) throws IOException {
        var c = new MultiplayerClient("127.0.0.1",server.port(),name,"test-password".toCharArray(),
                false,tls.fingerprint());
        observed.put(c.id,new ArrayList<>());
        return c;
    }

    private void until(BooleanSupplier ready, MultiplayerClient... clients) throws Exception {
        long deadline=System.nanoTime()+5_000_000_000L;
        while (!ready.getAsBoolean()) {
            for (var c : clients) {
                observed.get(c.id).addAll(c.poll());
                assertTrue(c.connected(),c.status());
            }
            if (System.nanoTime()>=deadline) fail("Timed out: "+Arrays.stream(clients)
                    .map(c -> c.status()+" "+c.bridgeResult()+" "+c.bridge()).toList());
            Thread.sleep(3);
        }
    }

    private static Pose aim(MultiplayerClient c,int x) {
        return new Pose(c.id,x+.5f,81.01f,27.5f,-90,-35);
    }

    private static Pose spectator(MultiplayerClient c,float x,float y,float z) {
        return new Pose(c.id,x,y,z,-90,-35,0,0,true);
    }

    private static List<Edit> fixture() {
        var result = new ArrayList<Edit>();
        for (int x=13; x<=19; x++) {
            result.add(new Edit(x,80,24,x==13 || x==19 ? Blocks.STONE : x==16 ? Blocks.WOOD : Blocks.PLANKS));
            result.add(new Edit(x,69,24,Blocks.STONE));
            result.add(new Edit(x,80,27,Blocks.STONE));
        }
        return result;
    }

    private Result send(MultiplayerClient client, Load load) throws Exception {
        Result previous=client.bridgeResult();
        assertTrue(client.requestBridge(load));
        until(() -> previous!=client.bridgeResult(),client);
        assertEquals(load.sequence(),client.bridgeResult().sequence());
        return client.bridgeResult();
    }

    @Test void competingLoadsAgreeAcrossChunkBoundaryOnAllProfiles() throws Exception {
        for (var profile : SessionProfile.values()) exercise(profile);
    }

    private void exercise(SessionProfile profile) throws Exception {
        Path file=directory.resolve(profile+".dat");
        try (var server=start(profile,file)) {
            server.applyCityEdits(fixture());
            try (var a=join(server,"Alice"); var b=join(server,"bob"); var legacy=join(server,"visitor")) {
                assertTrue(a.subscribeBridges());
                assertTrue(b.subscribeBridges());
                until(() -> a.bridgeReady() && b.bridgeReady(),a,b);
                a.move(spectator(a,15.5f,81.01f,27.5f));
                var denied=send(a,new Load(1,15,80,24));
                assertFalse(denied.accepted());
                a.move(aim(a,15));
                assertEquals(denied,send(a,new Load(1,15,80,24)));
                assertFalse(send(a,new Load(2,17,80,24)).accepted()); // Not the first visible cell.
                assertFalse(send(a,new Load(0,15,80,24)).accepted());
                // Position both contenders before releasing their socket writers.
                b.move(aim(b,17));
                until(() -> a.players.containsKey(b.id) && a.players.get(b.id).x()==17.5f,a,b);
                var left=new Load(4,15,80,24);
                var right=new Load(4,17,80,24);
                long started=System.nanoTime();
                assertTrue(a.requestBridge(left));
                assertTrue(b.requestBridge(right));
                until(() -> a.bridgeResult()!=null && a.bridgeResult().sequence()==4 && b.bridgeResult()!=null,a,b);
                long latency=System.nanoTime()-started;
                assertNotEquals(a.bridgeResult().accepted(),b.bridgeResult().accepted(),
                        () -> a.bridgeResult()+" / "+b.bridgeResult());
                var winner=a.bridgeResult().accepted()?a:b;
                var load=winner==a?left:right;
                var receipt=winner.bridgeResult();
                until(() -> a.bridge()!=null && b.bridge()!=null,a,b);
                assertEquals(1,receipt.body());
                assertEquals(a.bridge().deck(),b.bridge().deck());
                var deck=a.bridge().deck();
                assertEquals(5,deck.sources().size());
                assertEquals(Blocks.WOOD,deck.sources().get(2).type());
                assertEquals(receipt,send(winner,load));
                assertTrue(send(winner,new Load(4,16,80,24)).message().contains("Conflicting"));
                assertTrue(send(winner,new Load(3,15,80,24)).message().contains("Stale"));
                until(() -> a.bridge()!=null && a.bridge().displacement()<0,a,b);
                // Occupancy pauses settlement while the observer crosses interest boundaries.
                a.move(spectator(a,15.5f,76,24.5f));
                until(() -> b.players.get(a.id).y()==76,a,b);
                b.move(spectator(b,48.5f,81,27.5f));
                until(() -> b.bridge()==null,a,b);
                assertNotNull(a.bridge());
                assertTrue(a.bridge().tick()>receipt.tick());
                assertEquals(deck.removals(),observed.get(a.id));
                assertEquals(deck.removals(),observed.get(b.id));
                assertThrows(IllegalStateException.class, () -> server.applyCityEdits(deck.destinations()));
                assertThrows(IllegalStateException.class, () -> server.applyCityEdits(List.of(new Edit(13,80,24,0))));
                server.persist();
                var saved=readCheckpoint(file);
                assertEquals(5,saved.stream().filter(e -> SpanLedger.timber(e.type())).count());
                assertTrue(saved.containsAll(deck.destinations()));
                assertNotNull(a.bridge());
                // Chunk 2 is near only the eastern end of the span in chunk 1.
                b.move(spectator(b,32.5f,81,27.5f));
                until(() -> b.bridge()!=null,a,b);
                assertEquals(a.bridge().displacement(),b.bridge().displacement());
                assertEquals(deck,b.bridge().deck());
                a.move(aim(a,15));
                until(() -> a.bridge()==null && b.bridge()==null && observed.get(legacy.id).size()>=10,a,b,legacy);
                assertNull(legacy.bridge());
                assertEquals(receipt,send(winner,load)); // Replay after settlement.
                var expected=new ArrayList<>(deck.removals());
                expected.addAll(deck.destinations());
                for(var c : List.of(a,b,legacy)) {
                    assertEquals(expected,observed.get(c.id));
                    assertTrue(c.drops.isEmpty());
                }
                var stats=server.metricsSnapshot().sent().get(ServerMetrics.Family.BRIDGE_BODY);
                System.out.printf(Locale.ROOT,"%s request pair %.3f ms, body frames %d bytes %d%n",
                        profile,latency/1e6,stats.messages(),stats.bytes());
            }
        }
    }

    @Test void staleReceiptsCannotBeReusedAcrossLoginsAndOccludersBlockLoading() throws Exception {
        try (var server=start(SessionProfile.STANDARD,null)) {
            server.applyCityEdits(fixture());
            var wall=new Edit(15,81,26,Blocks.STONE);
            server.applyCityEdits(List.of(wall));
            try (var a=join(server,"alice")) {
                assertTrue(a.subscribeBridges());
                until(a::bridgeReady,a);
                a.move(aim(a,15));
                var denied=send(a,new Load(1,15,80,24));
                assertFalse(denied.accepted());
                assertTrue(denied.message().contains("visible"),denied.message());
                for (int i=2;i<=33;i++) assertTrue(a.requestBridge(new Load(i,15,80,24)));
                until(() -> a.bridgeResult().sequence()==33,a);
                assertTrue(observed.get(a.id).isEmpty());
            }
            AdmissionStage.await(server,0);
            server.applyCityEdits(List.of(wall.withType(Blocks.AIR)));
            try (var a=join(server,"ALICE"); var observer=join(server,"bob")) {
                assertTrue(a.subscribeBridges());
                until(a::bridgeReady,a);
                a.move(aim(a,15));
                assertTrue(send(a,new Load(1,15,80,24)).message().contains("Stale"));
                assertFalse(send(a,new Load(33,15,80,24)).accepted());
                observer.move(spectator(observer,16.5f,75,24.5f));
                until(() -> a.players.containsKey(observer.id) && a.players.get(observer.id).y()==75,a,observer);
                assertTrue(a.loadBridge(aim(a,15),15,80,24));
                until(() -> a.bridgeResult().sequence()==34,a);
                assertFalse(a.bridgeResult().accepted());
                assertTrue(observed.get(a.id).isEmpty());
                observer.move(aim(observer,17));
                until(() -> a.players.get(observer.id).y()>80,a,observer);
                assertTrue(a.loadBridge(aim(a,15),15,80,24));
                until(() -> a.bridgeResult().sequence()==35,a);
                assertTrue(a.bridgeResult().accepted(),a.bridgeResult().message());
            }
        }
    }

    @Test void reserveBothBatchesBeforeChangingTheAuthoritativeRevision() throws Exception {
        var path=directory.resolve("full.dat");
        var models=new ModelLibrary();
        for (int remaining : List.of(9,10)) {
            try (var out=new DataOutputStream(Files.newOutputStream(path))) {
                out.writeInt(Protocol.MAGIC);
                out.writeInt(-9);
                out.writeLong(Terrain.DEFAULT_SEED);
                out.writeInt(3);
                models.write(out);
                BrickEdits.write(out,new BrickEdits.Frame(3,-1,BrickEdits.MAX_REVISION-remaining,fixture()),models);
                out.writeInt(0);
                out.writeInt(0);
            }
            try (var server=start(SessionProfile.BRICKS,path); var a=join(server,"alice")) {
                assertTrue(a.subscribeBridges());
                until(a::bridgeReady,a);
                assertTrue(a.loadBridge(aim(a,15),15,80,24));
                until(() -> a.bridgeResult()!=null,a);
                assertEquals(remaining==10,a.bridgeResult().accepted());
                if (remaining==9) {
                    assertEquals(List.of(),observed.get(a.id));
                    assertTrue(a.bridgeResult().message().contains("reserve"));
                } else {
                    assertThrows(IllegalStateException.class, () -> server.applyCityEdits(List.of(new Edit(99,81,24,0))));
                    until(() -> observed.get(a.id).size()==10,a);
                }
            }
        }
    }

    @Test void boundedMessagesRejectMalformedDeckAndNonfiniteState() throws Exception {
        var deck=new SpanLedger(1,fixture().stream().filter(e -> SpanLedger.timber(e.type())).toList(),10,0);
        var snap=new Snapshot(45,deck,-1);
        for (var message: List.of(snap,new Delta(52,1,-2),new Remove(60,1),new Ready(0,0),
                new Result(45,2,1,"ok"))) {
            byte[] bytes=message.frame().bytes();
            var in=new DataInputStream(new ByteArrayInputStream(bytes));
            assertEquals(message,BridgeWire.read(in.readUnsignedByte(),in,3));
            assertEquals(-1,in.read());
        }
        var invalid=snap.frame().bytes();
        invalid[22]=(byte)(SpanLedger.MAX_LENGTH+1);
        for (byte[] bytes : List.of(invalid,new Delta(46,1,Float.NaN).frame().bytes(),
                new Remove(-1,3).frame().bytes(),new Snapshot(1,deck,-11).frame().bytes(),
                Arrays.copyOf(snap.frame().bytes(),28))) {
            var in=new DataInputStream(new ByteArrayInputStream(bytes));
            assertThrows(IOException.class,()->BridgeWire.read(in.readUnsignedByte(),in,3));
        }
    }

    private static List<Edit> readCheckpoint(Path file) throws IOException {
        try (var in=new DataInputStream(Files.newInputStream(file))) {
            assertEquals(Protocol.MAGIC,in.readInt());
            int version=in.readInt();
            in.readLong();
            int generator=in.readInt();
            var models=ModelLibrary.read(in);
            if (version==-9) return BrickEdits.read(in,generator,models,true).edits();
            assertEquals(-8,version);
            var edits=new ArrayList<Edit>();
            for(int n=in.readInt();n>0;n--) edits.add(Edit.read(in));
            return edits;
        }
    }
}
