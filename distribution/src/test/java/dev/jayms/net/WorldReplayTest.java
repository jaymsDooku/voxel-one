package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import static dev.jayms.net.ServerMetrics.Family.*;
import static dev.jayms.net.MixedHost.field;

import dev.jayms.net.city.*;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(180)
class WorldReplayTest {
    @TempDir Path root;
    private static final int WARM = 32, SAMPLES = 160;
    private static final int SEED = 748291;
    private SecureTransport.ServerIdentity tls;

    // Run-length recorded input. At each window apply these actions in order, then
    // one alternating 128-cell batch, then four ordered 12.5 ms detail groups.
    private record Input(int window, int sequence, String action, int value) {}
    private static final List<Input> RECORDING = List.of(
            new Input(1, 1, "swap", 1),
            new Input(32, 2, "save", 0),
            new Input(38, 3, "move", 1),
            new Input(48, 4, "swap", 2),
            new Input(56, 5, "move", 2),
            new Input(96, 6, "move", 3),
            new Input(132, 7, "swap", 3),
            new Input(159, 8, "move", 4));

    static final class Probe implements MultiplayerServer.Streams {
        volatile long clock;
        final List<WorldOwner.Window> windows = new CopyOnWriteArrayList<>();
        final CountDownLatch entered = new CountDownLatch(1), release;
        final CountDownLatch encoding = new CountDownLatch(1), resume;
        Probe(boolean slow) {
            release = new CountDownLatch(slow ? 1 : 0);
            resume = new CountDownLatch(slow ? 1 : 0);
        }

        public boolean deliverCityDelta(int id, long revision, CityFrame reference) {
            if (entered.getCount() == 0 && resume.getCount() != 0) {
                encoding.countDown();
                try {
                    if (!resume.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("Encoder gate timeout");
                } catch (InterruptedException e) { throw new IllegalStateException(e); }
            }
            return true;
        }
        public long worldNanos() { return clock; }
        public long bridgeNanos() { return clock; }
        public void window(WorldOwner.Window sample) { windows.add(sample); }
        public OutputStream checkpoint(Path path) throws IOException {
            entered.countDown();
            try {
                if (!release.await(30,TimeUnit.SECONDS)) throw new IOException("Storage gate timeout");
            } catch (InterruptedException e) { throw new InterruptedIOException(); }
            return Files.newOutputStream(path);
        }
    }

    private MultiplayerServer start(Path file, Probe probe) throws IOException {
        return new MultiplayerServer("127.0.0.1",0,file,new AccountStore(null),tls.context(),SEED,
                GameConfig.cityGame(),ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,
                probe,SessionProfile.MIXED128,Subscriptions.Mode.FILTER);
    }

    private record State(ModelLibrary models, SortedMap<String,Protocol.Edit> edits,
            SortedMap<String,Inventory> inventories, SortedMap<String,Integer> health,
            SortedMap<Integer,ItemDrop> drops, CityFrame city, BridgeJournal journal,
            SortedMap<Integer,Protocol.Pose> players) {
        String hash(boolean live) throws Exception { return hash(live,city); }
        String hash(boolean live, CityFrame snapshot) throws Exception {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),digest))) {
                out.writeLong(SEED);
                out.writeInt(Terrain.CURRENT_VERSION);
                models.write(out);
                out.writeInt(edits.size());
                for (var edit : edits.values()) edit.write(out);
                out.writeInt(inventories.size());
                for (var entry : inventories.entrySet()) {
                    out.writeUTF(entry.getKey());
                    entry.getValue().write(out);
                    out.writeInt(health.get(entry.getKey()));
                }
                out.writeInt(drops.size());
                for (var drop : drops.values()) drop.write(out);
                snapshot.write(out,18);
                if (live) {
                    journal.write(out);
                    for (var player : players.values()) player.write(out);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        }
    }

    @SuppressWarnings("unchecked")
    private static State state(MultiplayerServer server) {
        return server.inspect(() -> {
            var players = new TreeMap<Integer,Protocol.Pose>();
            for (var peer : ((Map<?,?>)field(server,"peers")).values()) {
                var pose = (Protocol.Pose)field(peer,"pose");
                players.put(pose.id(),pose);
            }
            var inventories = new TreeMap<String,Inventory>();
            ((Map<String,Inventory>)field(server,"inventories")).forEach((k,v) -> inventories.put(k,v.copy()));
            return new State(((ModelLibrary)field(server,"models")).copy(),
                    new TreeMap<>((WorldVoxels.History)field(server,"edits")), inventories,
                    new TreeMap<>((Map<String,Integer>)field(server,"health")),
                    new TreeMap<>((Map<Integer,ItemDrop>)field(server,"drops")),
                    ((CitySimulation)field(server,"city")).frame(),server.bridgeJournal(),players);
        });
    }

    private static void until(MultiplayerClient client, BooleanSupplier ready) throws Exception {
        long end = System.nanoTime()+10_000_000_000L;
        do {
            client.poll();
            assertTrue(client.connected(),client.status());
            if (ready.getAsBoolean()) return;
            Thread.sleep(2);
        } while (System.nanoTime() < end);
        fail("Input receipt timed out");
    }

    private static long bytes(MultiplayerServer server, ServerMetrics.Family family) {
        return server.metricsSnapshot().sent().get(family).bytes();
    }

    private static void input(Input entry, MultiplayerClient client, MultiplayerServer server, Probe probe)
            throws Exception {
        switch (entry.action) {
            case "save" -> {
                server.autosave();
                assertTrue(probe.entered.await(5,TimeUnit.SECONDS));
            }
            case "swap" -> {
                long previous = bytes(server,INVENTORY);
                client.swap(0,entry.value);
                until(client,() -> bytes(server,INVENTORY)>previous);
            }
            case "move" -> {
                var p = client.spawn;
                var pose = new Protocol.Pose(p.id(),p.x()+entry.value,p.y(),p.z(),0,0,0,0,true,0,0,false);
                assertTrue(client.offerMove(pose));
                until(client,() -> server.inspect(() -> {
                    var peer = ((Map<?,?>)field(server,"peers")).get(client.id);
                    return peer != null && pose.equals(field(peer,"pose"));
                }));
            }
            default -> fail("Unknown recording entry");
        }
    }

    private static List<Protocol.Edit> batch(Protocol.Pose spawn,int type) {
        var edits = new ArrayList<Protocol.Edit>();
        int x = 16*(int)Math.floor(spawn.x()/16), z = 16*(int)Math.floor(spawn.z()/16);
        for (int i=0;i<128;i++)
            edits.add(new Protocol.Edit(x+i%16,80+i/256,z+i/16%16,type));
        return List.copyOf(edits);
    }

    private String replay(int run, boolean slow) throws Exception {
        var file = root.resolve("run"+run);
        var probe = new Probe(slow);
        State finalState;
        try (var server = start(file,probe)) {
            var listener = new FutureTask<Void>(() -> { server.run(); return null; });
            new Thread(listener).start();
            try (var client = new MultiplayerClient("127.0.0.1",server.port(),"fixture",
                    "test-password".toCharArray(),true,tls.fingerprint(),15000,SessionProfile.MIXED128)) {
                AdmissionStage.await(server,1);
                until(client,() -> bytes(server,INVENTORY)>0);
                var batches = List.of(batch(client.spawn,Blocks.STONE),batch(client.spawn,Blocks.DIRT));
                int sequence = 0;
                long city = 0, pages = 0;
                for (int step=0;step<WARM+SAMPLES;step++) {
                    if (step==WARM) {
                        city = bytes(server,CITY_OVERVIEW);
                        pages = bytes(server,CHUNK_PAGE);
                    }
                    // The first post-capture overview has compressed. Hold the real
                    // encoder as well as storage through a MOVE and another city step.
                    if (slow && step==38) assertTrue(probe.encoding.await(2,TimeUnit.SECONDS));
                    if (step==40) probe.resume.countDown();
                    for (Input entry : RECORDING) if (entry.window==step) {
                        assertEquals(++sequence,entry.sequence);
                        input(entry,client,server,probe);
                    }
                    server.applyCityEdits(batches.get(step%2));
                    for (int i=0;i<4;i++)
                        server.inspect(() -> probe.clock+=12_500_000);
                    server.inspect(() -> null);
                    assertEquals(step+1,probe.windows.size());
                    client.poll();
                }
                assertEquals(RECORDING.size(),sequence);
                long initialCity = city, initialPages = pages;
                until(client,() -> bytes(server,CITY_OVERVIEW)>initialCity && bytes(server,CHUNK_PAGE)>initialPages);
                if (slow) assertEquals(1,probe.release.getCount());
                probe.release.countDown();
                server.persist();
                assertEquals(2,server.metricsSnapshot().activity().get(ServerMetrics.Operation.CHECKPOINT).work().completed());
                assertNull(server.transportFailure());
                finalState = state(server);
                assertEquals(1,finalState.players.size());
                assertEquals(9.6,finalState.city.elapsed(),.001);
                report(probe,run,slow,bytes(server,CITY_OVERVIEW)-city,bytes(server,CHUNK_PAGE)-pages,finalState.hash(true));
            } finally {
                probe.resume.countDown();
                probe.release.countDown();
            }
        }
        try (var recovered = start(file,new Probe(false))) {
            var restored = state(recovered);
            var saved = CitySimulation.load(file.resolveSibling(file.getFileName()+".city"));
            // Restore initializes transient travel again. Compare the entire saved
            // frame via the save reader, plus durable structures on the live simulation.
            assertEquals(finalState.city.elapsed(),restored.city.elapsed());
            assertEquals(finalState.city.buildings(),restored.city.buildings());
            assertEquals(finalState.city.roads(),restored.city.roads());
            assertEquals(finalState.city.citizens().size(),restored.city.citizens().size());
            assertEquals(finalState.hash(false),restored.hash(false,saved),"persisted state");
        }
        return finalState.hash(true);
    }

    private static void report(Probe probe,int run,boolean slow,long city,long pages,String hash) {
        var windows = probe.windows.subList(WARM,WARM+SAMPLES);
        var busy = windows.stream().mapToLong(WorldOwner.Window::busy).sorted().toArray();
        long p99 = busy[(int)Math.ceil(SAMPLES*.99)-1];
        System.out.printf(Locale.ROOT,
                "NET14 run=%d slow=%s hash=%s city=%d pages=%d p50/95/99/maxMs=%.3f/%.3f/%.3f/%.3f lateNs=%d skipped=%d depth=%d ageMs=%.3f deferred=%d%n",
                run,slow,hash,city,pages,busy[SAMPLES/2-1]/1e6,busy[151]/1e6,p99/1e6,busy[SAMPLES-1]/1e6,
                windows.stream().mapToLong(WorldOwner.Window::late).max().orElseThrow(),
                windows.stream().mapToLong(WorldOwner.Window::skipped).sum(),
                windows.stream().mapToInt(WorldOwner.Window::depth).max().orElseThrow(),
                windows.stream().mapToLong(WorldOwner.Window::age).max().orElseThrow()/1e6,
                windows.stream().mapToInt(WorldOwner.Window::deferred).max().orElseThrow());
        // Shared CI workers can be descheduled by unrelated builds. The dedicated
        // acceptance command enforces wall time, all runs enforce correctness.
        if (Boolean.getBoolean("net14.enforceBudget"))
            assertTrue(p99<=35_000_000,"35 ms owner budget");
    }

    @Test void replay() throws Exception {
        tls = SecureTransport.server(root.resolve("tls"));
        var hashes = new HashSet<String>();
        for (int i=0;i<6;i++) hashes.add(replay(i,i%2==1));
        assertEquals(1,hashes.size());
    }
}
