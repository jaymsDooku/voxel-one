package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import static dev.jayms.net.ServerMetrics.Family.*;

import dev.jayms.*;
import dev.jayms.net.city.*;
import java.io.*;
import java.net.Socket;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class CityStreamTest {
    @TempDir Path root;
    private String pin;

    private MultiplayerClient join(MultiplayerServer server, String name, boolean register) throws IOException {
        return new MultiplayerClient("127.0.0.1",server.port(),name,"test-password".toCharArray(),register,pin);
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime()+10_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("City stream timeout");
            Thread.sleep(10);
        }
    }

    private static void compare(CityFrame reference, CityFrame actual, Protocol.Pose pose) {
        assertEquals(reference.exchangeAvailable(),actual.exchangeAvailable());
        for (var b : reference.buildings()) if (b.type()==SpecialBuildings.RAIL_STATION)
            assertEquals(reference.waitingAt(b),actual.waitingAt(b));
        assertEquals(reference.elapsed(),actual.elapsed());
        assertEquals(reference.roads(),actual.roads());
        assertEquals(reference.buildings(),actual.buildings());
        assertEquals(CityMetrics.from(reference),CityMetrics.from(actual));
        assertEquals(reference.visibleCitizens().stream()
                .filter(c -> Math.hypot(c.x()-pose.x(),c.z()-pose.z())<=64).toList(),actual.visibleCitizens());
        assertEquals(reference.horses().stream()
                .filter(h -> h.rider()==pose.id() || Math.hypot(h.x()-pose.x(),h.z()-pose.z())<=64).toList(),
                actual.visibleHorses());
    }

    @Test void tlsReadyPavingPacingRepairHistoryAndReconnect() throws Exception {
        var tls = SecureTransport.server(root.resolve("tls"));
        pin = tls.fingerprint();
        var race = new Protocol.Edit(-1,80,24,Blocks.STONE);
        var fault = new MultiplayerServer.Streams() {
            MultiplayerServer owner;
            final Map<Long,CityFrame> states = new ConcurrentHashMap<>();
            volatile int skip;
            long delivered, fullBytes, deltaBytes;
            final Map<Integer,Integer> overviewSizes = new HashMap<>();
            @Override public synchronized void flushed(int id,Outbox.Frame frame) {
                if (frame.family()==CITY_OVERVIEW) overviewSizes.put(id,frame.bytes().length);
                if (frame.family()!=CITY_LOCAL) return;
                var wire = java.nio.ByteBuffer.wrap(frame.bytes());
                if (wire.getLong(2)==0) return; // Exclude baseline and repair pairs.
                long revision = wire.getLong(10);
                var full = new ByteArrayOutputStream();
                try {
                    states.get(revision).write(new DataOutputStream(full),17);
                } catch (IOException e) { throw new UncheckedIOException(e); }
                fullBytes += full.size()+1;
                deltaBytes += overviewSizes.remove(id) + frame.bytes().length;
                delivered++;
            }
            @Override public boolean deliverCityDelta(int id,long revision,CityFrame reference) {
                states.put(revision,reference);
                if (skip != id) return true;
                skip = 0;
                return false;
            }
            @Override public OutputStream socket(Socket socket) throws IOException {
                return new FilterOutputStream(socket.getOutputStream()) {
                    int flushes;
                    @Override public void flush() throws IOException {
                        if (++flushes == 2) owner.applyCityEdits(List.of(race));
                        super.flush();
                    }
                };
            }
        };
        try (var server = new MultiplayerServer("127.0.0.1",0,null,new AccountStore(null),tls.context(),
                Terrain.DEFAULT_SEED,GameConfig.cityGame(),ProductionCatalog.cityGame(),3,fault,SessionProfile.CITY)) {
            fault.owner = server;
            new Thread(new FutureTask<Void>(() -> { server.run(); return null; })).start();
            int roads;
            try (var a = join(server,"alpha",true); var b = join(server,"bravo",true);
                    var world = new World(a.seed,a.models,a.generatorVersion)) {
                assertTrue(a.chunkStream());
                assertFalse(a.initialEdits.contains(race));
                a.initialEdits.forEach(world::apply);
                Runnable poll = () -> {
                    a.poll(world::clearChunk,world::apply);
                    b.poll();
                    assertTrue(a.connected(),a.status());
                    assertTrue(b.connected(),b.status());
                };
                await(() -> {
                    poll.run();
                    return world.sample(-1,80,24)==Blocks.STONE && fault.states.containsKey(a.cityRevision);
                });
                compare(fault.states.get(a.cityRevision),a.city,a.spawn);
                roads = a.city.roads().size();
                var road = new CityCommand(CityCommand.ROAD,1,List.of(new Polygon.Point(44,24),new Polygon.Point(60,24)));
                var results = new ArrayList<String>();
                var before = server.metricsSnapshot().sent().get(CITY_OVERVIEW).messages();
                long start = System.nanoTime();
                for (int i=0;i<24;i++) assertTrue(a.cityCommand(road,results::add));
                await(() -> {
                    poll.run();
                    return results.size()==24 && a.city.roads().size()>roads && b.city.roads().size()>roads;
                });
                long count = server.metricsSnapshot().sent().get(CITY_OVERVIEW).messages()-before;
                assertTrue(count <= 2*(2+(System.nanoTime()-start)/200_000_000L));
                long rejects = server.metricsSnapshot().rejected().get(ServerMetrics.Rejection.CITY_RATE);
                assertTrue(rejects>0);
                System.out.printf("CITY burst=24 rateRejected=%d overviewMessages=%d%n",rejects,count);
                await(() -> server.metricsSnapshot().sent().get(CITY_RESULT).messages()>=24);
                assertEquals(24,server.metricsSnapshot().sent().get(CITY_RESULT).messages());
                assertEquals("",b.notice());
                compare(fault.states.get(a.cityRevision),a.city,a.spawn);
                int y = a.city.roads().stream().filter(r->r.x()==55 && r.z()==24).findFirst().orElseThrow().y();
                await(() -> { poll.run(); return world.sample(55,y,24)==Blocks.ROAD_LINE_X; });
                fault.skip = a.id;
                await(() -> { poll.run(); return server.metricsSnapshot().sent().get(CITY_BASELINE).messages()==3; });
                long repaired = a.cityRevision;
                await(() -> { poll.run(); return a.cityRevision > repaired && fault.states.containsKey(a.cityRevision); });
                compare(fault.states.get(a.cityRevision),a.city,a.spawn);
                assertEquals(1,server.metricsSnapshot().received().get(CITY_REQUEST).messages());
                assertTrue(a.historyQuery(new HistoryWire.Request(null,1,List.of("population.total"),0,30,1,100)));
                await(() -> server.metricsSnapshot().sent().get(HISTORY_REPLY).messages()==1);
                Thread.sleep(300);
                assertTrue(a.historyQuery(new HistoryWire.Request(null,2,List.of("population.total"),0,30,1,100)));
                await(() -> {
                    poll.run();
                    assertNotEquals(1,a.historyResponseRequest);
                    return a.historyResponseRequest==2;
                });
                assertEquals(2,a.historyReply.request());
                assertNull(b.historyReply);
                var far = new Protocol.Pose(a.id,512,85,24,-90,0,0,0,true);
                a.move(far);
                await(() -> { poll.run(); return a.city.visibleCitizens().isEmpty(); });
                assertTrue(a.citizens.isEmpty() && a.horses.isEmpty());
                compare(fault.states.get(a.cityRevision),a.city,far);
                a.move(a.spawn);
                await(() -> { poll.run(); return !a.citizens.isEmpty(); });
                compare(fault.states.get(a.cityRevision),a.city,a.spawn);
            }
            await(() -> server.metricsSnapshot().reservedSessions()==0);
            try (var c = join(server,"alpha",false)) {
                assertEquals(1,c.cityRevision);
                assertTrue(c.city.roads().size()>roads);
                assertNull(c.historyReply);
                await(() -> { c.poll(); return fault.states.containsKey(c.cityRevision); });
                compare(fault.states.get(c.cityRevision),c.city,c.spawn);
                synchronized (fault) {
                    assertTrue(fault.delivered > 0);
                    assertTrue(fault.deltaBytes < fault.fullBytes);
                    System.out.printf("CITY deltas=%d pairBytes=%d referenceFullBytes=%d%n",
                            fault.delivered,fault.deltaBytes,fault.fullBytes);
                }
                var m = server.metricsSnapshot();
                assertEquals(0,m.sent().get(CITY_STATE).messages());
                assertEquals(0,m.sent().get(CITY_WORLD).messages());
                assertTrue(m.backlog().peakPeerBytes()<=Outbox.MAX_BYTES);
                System.out.printf("CITY seed=%d peakPeer=%d repairs=%d%n",c.seed,m.backlog().peakPeerBytes(),
                        m.received().get(CITY_REQUEST).messages());
                for (var family : List.of(SNAPSHOT,CITY_BASELINE,CITY_OVERVIEW,CITY_LOCAL,CHUNK_PAGE,CITY_RESULT,HISTORY_REPLY))
                    System.out.printf("CITY %s %s%n",family,m.sent().get(family));
            }
        }
    }

    @Test void largeFiniteRiderAnglesAndPhasesReachNearbyClientOverTls() throws Exception {
        var tls = SecureTransport.server(root.resolve("tls"));
        pin = tls.fingerprint();
        try (var server = new MultiplayerServer("127.0.0.1",0,null,new AccountStore(null),tls.context(),
                Terrain.DEFAULT_SEED,GameConfig.cityGame(),ProductionCatalog.cityGame(),3,SessionProfile.CITY)) {
            new Thread(new FutureTask<Void>(() -> { server.run(); return null; })).start();
            try (var rider = join(server,"rider",true); var observer = join(server,"observer",true)) {
                var horse = rider.city.visibleHorses().stream().filter(h -> h.rider()==0).findFirst().orElseThrow();
                rider.move(new Protocol.Pose(rider.id,horse.x(),horse.y(),horse.z(),0,0));
                assertTrue(rider.cityCommand(new CityCommand(CityCommand.RIDE,horse.id(),List.of())));
                await(() -> {
                    rider.poll();
                    observer.poll();
                    return observer.city.visibleHorses().stream().anyMatch(h -> h.rider()==rider.id);
                });
                var pose = new Protocol.Pose(rider.id,horse.x(),horse.y()+.75f,horse.z(),
                        Float.MAX_VALUE,0,-Float.MAX_VALUE,1,false);
                assertTrue(pose.validFor(3));
                rider.move(pose);
                await(() -> {
                    for (var client : List.of(rider,observer)) {
                        client.poll();
                        assertTrue(client.connected(),client.status());
                        if (client.city.visibleHorses().stream().noneMatch(h -> h.id()==horse.id()
                                && h.yaw()==pose.yaw() && h.phase()==pose.walkPhase())) return false;
                    }
                    return true;
                });
            }
        }
    }

    @Test void motionRejectsNonFiniteAndOverflowBeforePublishingOrInstalling() throws Exception {
        var pose = new Protocol.Pose(3,8,20,24,0,0);
        for (float invalid : new float[]{Float.NaN,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY}) {
            for (boolean yaw : List.of(true,false)) {
                var horse = new CityFrame.Horse(1,8,20,24,yaw ? invalid : 0,yaw ? 0 : invalid,3);
                var frame = new CityFrame(GameConfig.cityGame(),0,List.of(),List.of(),List.of(),List.of(),List.of(horse));
                assertThrows(IOException.class,() -> new CityStream.Publication(1,frame));
            }
        }
        for (float yaw : new float[]{Float.NaN,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY})
            rejectWireMotion(pose,yaw,0);
        for (double phase : new double[]{Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,
                Math.nextUp((double)Float.MAX_VALUE),-Double.MAX_VALUE})
            rejectWireMotion(pose,0,phase);
    }

    private static void rejectWireMotion(Protocol.Pose pose, float yaw, double phase) throws IOException {
        var receiver = new CityStream.Receiver();
        var update = new CityStream.Publication(1,fixture(4,0,512)).update(null,pose);
        read(receiver,update.overview());
        // Header, entity ID and three coordinates precede yaw and phase.
        java.nio.ByteBuffer.wrap(update.local().bytes()).putFloat(34,yaw).putDouble(38,phase);
        assertThrows(IOException.class,() -> read(receiver,update.local()));
        assertEquals(0,receiver.revision());
    }

    private static CityFrame fixture(int population, double time, int remoteX) {
        var people = new ArrayList<CityFrame.Citizen>();
        for (int i=1;i<=population;i++)
            people.add(new CityFrame.Citizen(i,"Person "+i,0,i==1?8:remoteX,20,24,0,0,10,100,0,0,0,"Resting"));
        return new CityFrame(GameConfig.cityGame(),time,List.of(),List.of(),List.of(),people,
                List.of(new CityFrame.Horse(200,512,20,24,0,0,3)));
    }

    private static CityFrame read(CityStream.Receiver receiver, Outbox.Frame frame) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(frame.bytes()));
        var value = receiver.read(in.readUnsignedByte(),in);
        assertEquals(-1,in.read());
        return value;
    }

    @Test void fixedLocalityFanoutAndAtomicRecovery() throws Exception {
        var pose = new Protocol.Pose(3,8,20,24,0,0);
        for (int population : List.of(4,128)) {
            var receiver = new CityStream.Receiver();
            var first = new CityStream.Publication(1,fixture(population,0,500));
            var initial = first.update(null,pose);
            assertNull(read(receiver,initial.overview()));
            compare(fixture(population,0,500),read(receiver,initial.local()),pose);
            var next = fixture(population,1,512);
            var publication = new CityStream.Publication(2,next);
            var update = publication.update(initial.next(),pose);
            assertNull(read(receiver,update.overview()));
            assertEquals(1,receiver.revision());
            compare(next,read(receiver,update.local()),pose);
            assertEquals(22,update.local().bytes().length);
            var bytes = new ByteArrayOutputStream();
            next.write(new DataOutputStream(bytes),17);
            for (int n : List.of(100,1000)) {
                long total = 0;
                for (int id=1;id<=n;id++) {
                    var view = new Protocol.Pose(id,id%16,20,24,0,0);
                    var cursor = first.update(null,view).next();
                    var delta = publication.update(cursor,view);
                    assertEquals(22,delta.local().bytes().length);
                    assertSame(update.overview(),delta.overview());
                    total += delta.overview().bytes().length + delta.local().bytes().length;
                }
                assertTrue(total < (long)n*bytes.size());
                System.out.printf("CITY synthetic views=%d residents=%d bytes=%d full=%d%n",
                        n,population,total,n*(bytes.size()+1));
            }
            var lost = new CityStream.Publication(3,next).update(update.next(),pose);
            var later = new CityStream.Publication(4,next).update(lost.next(),pose);
            assertNull(read(receiver,later.overview()));
            assertNull(read(receiver,later.local()));
            assertTrue(receiver.waiting());
            assertEquals(2,receiver.revision());
            var repair = new CityStream.Publication(5,next).update(null,pose);
            assertNull(read(receiver,repair.overview()));
            compare(next,read(receiver,repair.local()),pose);
            assertFalse(receiver.waiting());
            assertThrows(IOException.class,()->read(receiver,later.local()));
            var invalid = new CityStream.Publication(6,next).update(null,pose);
            invalid.overview().bytes()[18] = 127;
            assertThrows(IOException.class,()->read(receiver,invalid.overview()));
            assertEquals(5,receiver.revision());
        }
    }

    @Test void missingLocalDoesNotCommitOverviewOrDisplaceFrozenScene() throws Exception {
        var receiver = new CityStream.Receiver();
        var pose = new Protocol.Pose(3,8,20,24,0,0);
        var initial = new CityStream.Publication(1,fixture(4,0,500)).update(null,pose);
        read(receiver,initial.overview());
        var before = read(receiver,initial.local());
        assertFalse(CityOccupancy.overlaps(before,0,0,0,1,1,1));
        var updated = new CityStream.Publication(2,fixture(4,1,512)).update(initial.next(),pose);
        assertNull(read(receiver,updated.overview()));
        var next = new CityStream.Publication(3,fixture(4,2,512)).update(updated.next(),pose);
        assertNull(read(receiver,next.overview()));
        assertTrue(receiver.waiting());
        assertNull(read(receiver,next.local()));
        assertEquals(1,receiver.revision());
        var malformed = new CityStream.Publication(4,fixture(4,3,512)).update(null,pose);
        read(receiver,malformed.overview());
        // Set the first entity's x coordinate to NaN.
        java.nio.ByteBuffer.wrap(malformed.local().bytes()).putFloat(22,Float.NaN);
        assertThrows(IOException.class,()->read(receiver,malformed.local()));
        assertEquals(1,receiver.revision());
    }

    @Test void stalledWriterKeepsOrderedPairsAndHitsQueueCap() throws Exception {
        var timers = Executors.newSingleThreadScheduledExecutor();
        try {
            var box = new Outbox(new ServerMetrics(),timers);
            var pose = new Protocol.Pose(3,8,20,24,0,0);
            CityStream.Cursor cursor = null;
            for (int i=1;i<=Outbox.MAX_COUNT/2;i++) {
                var update = new CityStream.Publication(i,fixture(4,i,512)).update(cursor,pose);
                assertTrue(box.offer(update.overview(),i));
                assertTrue(box.offer(update.local(),i));
                cursor = update.next();
            }
            assertEquals(Outbox.MAX_COUNT,box.queued());
            assertTrue(box.expired(Outbox.MAX_AGE+1));
            var pending = box.drain(Outbox.MAX_AGE+1);
            assertEquals(CITY_BASELINE,pending.get(0).frame().family());
            assertEquals(CITY_LOCAL,pending.get(1).frame().family());
            assertEquals(CITY_OVERVIEW,pending.get(2).frame().family());
            assertFalse(box.offer(pending.get(0).frame(),Outbox.MAX_AGE+2));
            assertTrue(box.stopped());
        } finally {
            timers.shutdownNow();
        }
    }
}
