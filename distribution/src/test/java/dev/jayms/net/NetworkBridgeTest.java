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

    private SessionProfile trial;

    private MultiplayerServer start(SessionProfile profile, Path save) throws Exception {
        trial = profile.trial() ? profile : null;
        return start(profile,save,new MultiplayerServer.Streams() {
            public boolean regionTrial() { return profile.trial(); }
        });
    }

    private MultiplayerServer start(SessionProfile profile, Path save, MultiplayerServer.Streams streams) throws Exception {
        var server = new MultiplayerServer("127.0.0.1",0,save,accounts,tls.context(),
                Terrain.DEFAULT_SEED,GameConfig.sandbox(),ProductionCatalog.cityGame(),3,streams,profile,
                profile.detail() ? Subscriptions.Mode.FILTER : Subscriptions.Mode.OFF);
        var listener = new FutureTask<Void>(() -> { server.run(); return null; });
        new Thread(listener).start();
        return server;
    }

    private MultiplayerClient join(MultiplayerServer server,String name) throws IOException {
        var c = new MultiplayerClient("127.0.0.1",server.port(),name,"test-password".toCharArray(),
                false,tls.fingerprint(),15000,trial);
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
                until(() -> b.players.containsKey(a.id) && b.players.get(a.id).y()==76,a,b);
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
                assertTrue(saved.edits.stream().noneMatch(e -> SpanLedger.timber(e.type())));
                assertTrue(saved.edits.containsAll(deck.removals()));
                assertEquals(1,saved.journal.bodies().size());
                assertEquals(deck.sources(),saved.journal.bodies().get(0).span().sources());
                assertFalse(saved.journal.bodies().get(0).sleeping());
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
        var models=new ModelLibrary();
        for (int remaining : List.of(9,10)) {
            var path=directory.resolve("full-"+remaining+".dat");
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

    private static class Clock implements MultiplayerServer.Streams {
        volatile long nanos;
        volatile boolean fail;
        public long bridgeNanos() { return nanos; }
        public OutputStream checkpoint(Path file) throws IOException {
            if (fail) throw new IOException("Checkpoint unavailable");
            return Files.newOutputStream(file);
        }
    }

    private static void seamIndex(MultiplayerServer server, int y) {
        for (int x : List.of(127,128))
            assertEquals(Set.of(1L),server.bridgeBodies(dev.jayms.ChunkPos.fromBlock(x,y,24)));
    }

    private static void assertMoving(Snapshot visible, BridgeJournal journal) {
        assertEquals(1,journal.bodies().size());
        var body=journal.bodies().get(0);
        assertFalse(body.sleeping());
        assertEquals(journal.tick(),visible.tick());
        assertEquals(body.id(),visible.deck().lastId());
        assertEquals(body.span().sources(),visible.deck().sources());
        assertEquals(body.span().fall(),visible.deck().fall());
        assertEquals(body.dy(),visible.displacement());
        assertTrue(body.dy()<0);
    }

    @Test void regionalDeckTransfersOnceWhileSubscribedObserverReconnects() throws Exception {
        var file=directory.resolve("seam.dat");
        var leaseFile=directory.resolve("seam-transfer.dat");
        var time=new Clock() {
            public boolean regionTrial() { return true; }
        };
        var left=new Load(1,127,80,24);
        var right=new Load(1,129,80,24);
        trial=SessionProfile.TRIAL512;
        BridgeJournal moving;
        Result receipt;
        boolean aliceWon;
        try (var server=start(trial,file,time)) {
            server.applyCityEdits(fixture().stream().map(e -> new Edit(e.x()+112,e.y(),e.z(),e.type())).toList());
            try (var a=join(server,"alice"); var b=join(server,"bob")) {
                try (var observer=join(server,"visitor")) {
                    for (var client : List.of(a,b,observer)) assertTrue(client.subscribeBridges());
                    a.move(aim(a,127));
                    b.move(aim(b,129));
                    observer.move(spectator(observer,127.5f,81,27.5f));
                    until(() -> a.bridgeReady() && b.bridgeReady() && observer.bridgeReady()
                            && a.players.containsKey(b.id) && a.players.get(b.id).x()==129.5f
                            && observer.players.containsKey(a.id) && observer.players.get(a.id).x()==127.5f
                            && List.of(a,b,observer).stream().allMatch(c -> c.covers(127,24) && c.covers(128,24)),a,b,observer);
                    for (var c : List.of(a,b,observer)) observed.get(c.id).clear();
                    assertTrue(a.requestBridge(left));
                    assertTrue(b.requestBridge(right));
                    until(() -> a.bridgeResult()!=null && b.bridgeResult()!=null
                            && a.bridge()!=null && b.bridge()!=null && observer.bridge()!=null,a,b,observer);
                    assertNotEquals(a.bridgeResult().accepted(),b.bridgeResult().accepted());
                    aliceWon=a.bridgeResult().accepted();
                    receipt=aliceWon?a.bridgeResult():b.bridgeResult();
                    assertEquals(1,receipt.body());
                    assertEquals(receipt,aliceWon?send(a,left):send(b,right));
                    time.nanos+=250_000_000L;
                    until(() -> a.bridge().tick()==30 && b.bridge().tick()==30 && observer.bridge().tick()==30,
                            a,b,observer);
                    assertEquals(a.bridge(),observer.bridge());
                    assertMoving(observer.bridge(),server.bridgeJournal());
                    for (var c : List.of(a,b,observer)) assertEquals(a.bridge().deck().removals(),observed.get(c.id));
                }
                AdmissionStage.await(server,2);
                seamIndex(server,80);
                var body=server.bridgeJournal().bodies().get(0);
                var west=HandoffTrial.Region.at(body.span().sources().get(0).x(),24);
                var east=HandoffTrial.Region.at(body.span().sources().get(4).x(),24);
                var from=new HandoffTrial.Lease(west,1,30);
                String key="body/"+body.id();
                var handoff=HandoffTrial.create(leaseFile,time,new HandoffTrial.Snapshot(from,Map.of(key,body.toString())));
                time.nanos+=250_000_000L;
                until(() -> a.bridge().tick()==60 && b.bridge().tick()==60,a,b);
                moving=server.bridgeJournal();
                var next=moving.bodies().get(0);
                var request=new HandoffTrial.Transfer(1,from,east,moving.tick(),Map.of(key,next.toString()));
                var owner=handoff.transfer(request,stage -> {});
                assertEquals(owner,handoff.transfer(request,stage -> fail()));
                assertEquals(handoff.current(),handoff.neighbor(west));
                var effects=new ArrayList<String>();
                assertFalse(handoff.apply(from,60,key,effects::add));
                assertTrue(handoff.apply(owner,60,key,effects::add));
                assertEquals(List.of(next.toString()),effects);
                try (var observer=join(server,"visitor")) {
                    assertTrue(observer.subscribeBridges());
                    observer.move(spectator(observer,129.5f,81,27.5f));
                    until(() -> observer.bridge()!=null && observer.bridgeReady(),a,b,observer);
                    assertEquals(a.bridge(),b.bridge());
                    assertEquals(a.bridge(),observer.bridge());
                    assertMoving(observer.bridge(),moving);
                    assertEquals(moving,server.bridgeJournal());
                    seamIndex(server,80);
                    seamIndex(server,70);
                    server.persist();
                    assertEquals(moving,readCheckpoint(file).journal);
                }
            }
        }
        try (var server=start(trial,file,time); var a=join(server,"alice"); var b=join(server,"bob")) {
            assertEquals(moving,server.bridgeJournal());
            seamIndex(server,80);
            seamIndex(server,70);
            a.move(aim(a,127));
            b.move(aim(b,129));
            assertTrue(a.subscribeBridges());
            assertTrue(b.subscribeBridges());
            until(() -> a.bridge()!=null && b.bridge()!=null
                    && List.of(a,b).stream().allMatch(c -> c.covers(127,24) && c.covers(128,24)),a,b);
            for (var c : List.of(a,b)) observed.get(c.id).clear();
            assertMoving(a.bridge(),moving);
            assertEquals(a.bridge(),b.bridge());
            assertEquals(receipt,aliceWon?send(a,left):send(b,right));
            var recovered=HandoffTrial.reopen(leaseFile,time);
            var east=new HandoffTrial.Lease(new HandoffTrial.Region(1,0),2,60);
            var west=new HandoffTrial.Lease(new HandoffTrial.Region(0,0),1,30);
            assertFalse(recovered.apply(west,60,"body/1",value -> fail()));
            assertTrue(recovered.apply(east,60,"body/1",value -> {
                assertEquals(moving.bodies().get(0).toString(),value);
                time.nanos+=1_000_000_000L;
            }));
            until(() -> a.bridge()==null && b.bridge()==null,a,b);
            var settled=readCheckpoint(file);
            assertEquals(1,settled.journal.bodies().size());
            assertTrue(settled.journal.bodies().get(0).sleeping());
            assertEquals(moving.revision()+5,settled.journal.revision());
            assertEquals(5,settled.edits.stream().filter(e -> SpanLedger.timber(e.type())).count());
            for (var c : List.of(a,b))
                assertEquals(moving.bodies().get(0).span().destinations(),observed.get(c.id));
            seamIndex(server,70);
        }
    }

    private static void assertIndexed(MultiplayerServer server, long id, int y) {
        for (int x : List.of(15,16))
            assertEquals(Set.of(id),server.bridgeBodies(dev.jayms.ChunkPos.fromBlock(x,y,24)));
    }

    @Test void interruptedCrossChunkFallMatchesUninterruptedAndSleepingReplay() throws Exception {
        Path live=directory.resolve("live.dat"), interrupted=directory.resolve("interrupted.dat");
        Clock time=new Clock();
        BridgeJournal blocked, moving;
        Checkpoint settled;
        Result receipt;
        try (var server=start(SessionProfile.BRICKS,live,time)) {
            server.applyCityEdits(fixture());
            try (var a=join(server,"alice"); var b=join(server,"bob")) {
                assertTrue(a.subscribeBridges());
                assertTrue(b.subscribeBridges());
                a.move(aim(a,15));
                b.move(aim(b,17));
                until(() -> a.bridgeReady() && b.bridgeReady(),a,b);
                assertTrue(a.loadBridge(aim(a,15),15,80,24));
                until(() -> a.bridgeResult()!=null && a.bridge()!=null && b.bridge()!=null,a,b);
                receipt=a.bridgeResult();
                assertTrue(receipt.accepted());
                assertEquals(server.bridgeJournal(),readCheckpoint(live).journal);
                assertIndexed(server,1,80);
                time.nanos+=250_000_001L;
                until(() -> a.bridge().tick()==30 && b.bridge().tick()==30,a,b);
                assertEquals(a.bridge(),b.bridge());
                b.move(spectator(b,16.5f,75,24.5f));
                until(() -> a.players.get(b.id).y()==75,a,b);
                time.nanos+=300_000_000L;
                until(() -> server.bridgeJournal().tick()==66,a,b);
                server.persist();
                blocked=readCheckpoint(live).journal;
                assertEquals(120,blocked.remainder());
                assertEquals(30,blocked.bodies().get(0).span().ticks());
                assertEquals(a.bridge().displacement(),blocked.bodies().get(0).dy());
                try (var observer=join(server,"visitor")) {
                    assertTrue(observer.subscribeBridges());
                    observer.move(spectator(observer,32.5f,81,27.5f));
                    until(() -> observer.bridge()!=null,observer);
                    assertEquals(66,observer.bridge().tick());
                    assertEquals(a.bridge().deck(),observer.bridge().deck());
                    assertEquals(a.bridge().displacement(),observer.bridge().displacement());
                    Files.copy(live,interrupted);
                }
                b.move(aim(b,17));
                until(() -> a.players.get(b.id).y()>80,a,b);
                time.nanos+=350_000_000L;
                until(() -> a.bridge().tick()==108 && b.bridge().tick()==108,a,b);
                moving=server.bridgeJournal();
                assertEquals(72,moving.bodies().get(0).span().ticks());
                time.nanos+=500_000_000L;
                until(() -> a.bridge()==null && b.bridge()==null,a,b);
                settled=readCheckpoint(live);
                assertTrue(settled.journal.bodies().get(0).sleeping());
                assertEquals(server.bridgeJournal(),settled.journal);
                assertIndexed(server,1,70);
            }
        }
        // A fresh owner reads the interrupted world without a city sidecar.
        try (var server=start(SessionProfile.BRICKS,interrupted,time);
             var a=join(server,"Alice"); var b=join(server,"bob"); var observer=join(server,"visitor")) {
            assertEquals(blocked,server.bridgeJournal());
            assertIndexed(server,1,80);
            assertIndexed(server,1,70);
            assertThrows(IllegalStateException.class, () -> server.applyCityEdits(List.of(new Edit(16,70,24,0))));
            for (var client : List.of(a,b,observer)) {
                assertTrue(client.initialEdits.stream().noneMatch(e -> SpanLedger.timber(e.type())));
                assertTrue(client.subscribeBridges());
            }
            a.move(aim(a,15));
            b.move(aim(b,17));
            observer.move(spectator(observer,32.5f,81,27.5f));
            until(() -> a.bridge()!=null && b.bridge()!=null && observer.bridge()!=null,a,b,observer);
            assertEquals(66,a.bridge().tick());
            assertEquals(blocked.bodies().get(0).dy(),a.bridge().displacement());
            assertEquals(a.bridge(),b.bridge());
            assertEquals(a.bridge(),observer.bridge());
            assertEquals(receipt,send(a,new Load(1,15,80,24)));
            assertTrue(observed.get(a.id).isEmpty());
            time.nanos+=350_000_000L;
            until(() -> a.bridge().tick()==108 && b.bridge().tick()==108 && observer.bridge().tick()==108,a,b,observer);
            assertEquals(moving,server.bridgeJournal());
            assertEquals(moving.bodies().get(0).dy(),a.bridge().displacement());
            assertEquals(a.bridge(),b.bridge());
            assertEquals(a.bridge(),observer.bridge());
            time.nanos+=500_000_000L;
            until(() -> a.bridge()==null && b.bridge()==null && observer.bridge()==null,a,b,observer);
            for (var client : List.of(a,b,observer)) {
                assertNull(client.displayedBridge(System.nanoTime()));
                assertEquals(moving.bodies().get(0).span().destinations(),observed.get(client.id));
            }
            assertEquals(settled,readCheckpoint(interrupted));
            assertEquals(settled.journal,server.bridgeJournal());
            System.out.printf(Locale.ROOT,"restart tick=%d steps=%d pose=%.6f speed=%.6f sleeping=%d revision=%d%n",
                    moving.tick(),moving.bodies().get(0).span().ticks(),moving.bodies().get(0).dy(),
                    moving.bodies().get(0).speed(),settled.journal.lastBody(),settled.journal.revision());
        }
        // Sleeping geometry is represented once by the global voxel stream.
        try (var server=start(SessionProfile.STANDARD,interrupted,time); var a=join(server,"alice")) {
            assertEquals(settled.journal,server.bridgeJournal());
            assertIndexed(server,1,70);
            assertEquals(settled.edits,a.initialEdits);
            assertEquals(5,a.initialEdits.stream().filter(e -> SpanLedger.timber(e.type())).count());
            assertTrue(a.subscribeBridges());
            until(a::bridgeReady,a);
            assertEquals(receipt,send(a,new Load(1,15,80,24)));
            assertNull(a.bridge());
            assertTrue(observed.get(a.id).isEmpty());
            server.applyCityEdits(List.of(new Edit(16,70,24,0)));
            assertTrue(server.bridgeJournal().bodies().isEmpty());
            for (int x : List.of(15,16))
                assertTrue(server.bridgeBodies(dev.jayms.ChunkPos.fromBlock(x,70,24)).isEmpty());
            var rebuild=new ArrayList<>(fixture());
            for(int x=14;x<=18;x++) rebuild.add(new Edit(x,70,24,0));
            server.applyCityEdits(rebuild);
            assertTrue(a.loadBridge(aim(a,15),15,80,24));
            until(() -> a.bridgeResult().sequence()==2,a);
            assertEquals(2,a.bridgeResult().body());
        }
    }

    @Test void pausedSettlementDefersOnlyLandingAndRevalidatesDisconnectedPeer() throws Exception {
        var settling = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var deferred = new CountDownLatch(1);
        var streams = new MultiplayerServer.Streams() {
            volatile long time;
            int checkpoints;
            public long bridgeNanos() { return time; }
            public void window(WorldOwner.Window window) {
                if (window.deferred() > 0) deferred.countDown();
            }
            public OutputStream checkpoint(Path file) throws IOException {
                if (++checkpoints == 2) {
                    settling.countDown();
                    try {
                        if (!release.await(10,TimeUnit.SECONDS)) throw new IOException("Settlement gate timeout");
                    } catch (InterruptedException e) { throw new IOException(e); }
                }
                return Files.newOutputStream(file);
            }
        };
        var file = directory.resolve("settling.dat");
        try (var server = start(SessionProfile.STANDARD,file,streams)) {
            server.applyCityEdits(fixture());
            try (var a = join(server,"alice"); var b = join(server,"bob")) {
                assertTrue(a.subscribeBridges());
                until(a::bridgeReady,a,b);
                assertTrue(a.loadBridge(aim(a,15),15,80,24));
                until(() -> a.bridgeResult()!=null && a.bridge()!=null,a,b);
                streams.time = 1_000_000_000L;
                assertTrue(settling.await(5,TimeUnit.SECONDS));
                b.move(spectator(b,15.5f,70,24.5f));
                assertTrue(deferred.await(2,TimeUnit.SECONDS));
                var unrelated = spectator(a,22,81,27);
                a.move(unrelated);
                until(() -> unrelated.equals(b.players.get(a.id)),a,b);
                var stale = server.inspect(() -> {
                    var peer = ((Map<?,?>)MixedHost.field(server,"peers")).get(b.id);
                    ((Outbox)MixedHost.field(peer,"box")).stop();
                    return peer;
                });
                release.countDown();
                AdmissionStage.await(server,1);
                assertNotEquals(70,((Pose)MixedHost.field(stale,"pose")).y());
                assertTrue(server.bridgeJournal().bodies().get(0).sleeping());
            } finally { release.countDown(); }
        }
    }

    @Test void receiptSurvivesLostCheckpointAndCannotLeakBeforeCommit() throws Exception {
        var live = directory.resolve("committing.dat");
        var crash = directory.resolve("crash.dat");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var streams = new MultiplayerServer.Streams() {
            public long bridgeNanos() { return 0; }
            public void phase(DurableStore.Phase phase) throws IOException {
                if (phase == DurableStore.Phase.PREPARED) {
                    entered.countDown();
                    try {
                        if (!release.await(5,TimeUnit.SECONDS)) throw new IOException("Gate timeout");
                    } catch (InterruptedException e) { throw new IOException(e); }
                }
                if (phase == DurableStore.Phase.COMMITTED) throw new IOException("Publication interrupted");
            }
        };
        var request = new Load(7,15,80,24);
        Result receipt;
        try (var server = start(SessionProfile.STANDARD, live, streams); var a = join(server,"alice")) {
            server.applyCityEdits(fixture());
            assertTrue(a.subscribeBridges());
            until(a::bridgeReady,a);
            observed.get(a.id).clear();
            a.move(aim(a,15));
            assertTrue(a.requestBridge(request));
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                long ticks = server.metricsSnapshot().activity().get(ServerMetrics.Operation.TICK).work().completed();
                until(() -> server.metricsSnapshot().activity().get(ServerMetrics.Operation.TICK).work().completed() > ticks,a);
                assertNull(a.bridge());
                assertNull(a.bridgeResult());
                assertTrue(observed.get(a.id).stream().noneMatch(e -> e.type()==Blocks.AIR));
                assertThrows(IllegalStateException.class, () -> server.applyCityEdits(List.of(new Edit(15,80,24,0))));
            } finally {
                release.countDown();
            }
            until(() -> a.bridge()!=null && a.bridgeResult()!=null,a);
            receipt = a.bridgeResult();
            assertTrue(receipt.accepted());
            assertFalse(Files.exists(live));
            for (var suffix : List.of(".journal",".after",".after.city"))
                Files.copy(Path.of(live+suffix),Path.of(crash+suffix));
        }
        // The fixture has no canonical world. Server startup must recover before seed selection.
        try (var server = start(SessionProfile.STANDARD,crash,new Clock()); var a = join(server,"alice")) {
            assertTrue(a.subscribeBridges());
            a.move(aim(a,15));
            until(() -> a.bridge()!=null,a);
            assertEquals(receipt,send(a,request));
            assertFalse(send(a,new Load(7,17,80,24)).accepted());
            assertFalse(send(a,new Load(6,15,80,24)).accepted());
            assertEquals(1,server.bridgeJournal().lastBody());
            assertEquals(fixture().size()+5,server.bridgeJournal().revision());
            assertTrue(observed.get(a.id).isEmpty());
        }
    }

    @Test void checkpointFailureCannotPublishAPartialTransition() throws Exception {
        var time=new Clock();
        var file=directory.resolve("rollback.dat");
        try(var server=start(SessionProfile.STANDARD,file,time)) {
            server.applyCityEdits(fixture());
            try(var a=join(server,"alice")) {
                assertTrue(a.subscribeBridges());
                until(a::bridgeReady,a);
                time.fail=true;
                assertTrue(a.loadBridge(aim(a,15),15,80,24));
                until(() -> a.bridgeResult()!=null,a);
                assertFalse(a.bridgeResult().accepted());
                assertTrue(observed.get(a.id).isEmpty());
                assertEquals(0,server.bridgeJournal().lastBody());
                assertTrue(server.bridgeJournal().bodies().isEmpty());
                time.fail=false;
                assertTrue(a.loadBridge(aim(a,15),15,80,24));
                until(() -> a.bridge()!=null,a);
                assertEquals(1,a.bridge().deck().lastId());
                var committed=readCheckpoint(file);
                time.fail=true;
                time.nanos+=1_000_000_000L;
                until(() -> server.bridgeJournal().tick()==120,a);
                assertFalse(server.bridgeJournal().bodies().get(0).sleeping());
                assertEquals(committed,readCheckpoint(file));
                assertEquals(5,observed.get(a.id).size());
                time.fail=false;
                time.nanos+=100_000_000L;
                until(() -> a.bridge()==null,a);
                assertEquals(10,observed.get(a.id).size());
                assertTrue(readCheckpoint(file).journal.bodies().get(0).sleeping());
            } finally {
                time.fail=false;
            }
        }
    }

    private record Checkpoint(List<Edit> edits, BridgeJournal journal) {}

    private static Checkpoint readCheckpoint(Path file) throws IOException {
        try (var in=new DataInputStream(Files.newInputStream(file))) {
            assertEquals(Protocol.MAGIC,in.readInt());
            assertEquals(-10,in.readInt());
            in.readLong();
            int generator=in.readInt();
            var models=ModelLibrary.read(in);
            var frame=BrickEdits.read(in,generator,models,true);
            for(int n=in.readInt();n>0;n--) {
                in.readUTF();
                Inventory.read(in,true);
                in.readUnsignedByte();
            }
            for(int n=in.readInt();n>0;n--) ItemDrop.read(in,true);
            var journal=BridgeJournal.read(in,generator,frame.revision());
            assertEquals(-1,in.read());
            return new Checkpoint(frame.edits(),journal);
        }
    }
}
