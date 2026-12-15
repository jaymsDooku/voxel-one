package dev.jayms.net;

import static dev.jayms.net.HeadlessBuilder.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.city.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;

class HeadlessBuilderTest {
    @TempDir Path temp;

    private final class LocalServer implements AutoCloseable {
        final MultiplayerServer server;
        final FutureTask<Void> task;
        final Thread thread;
        final ConnectionFactory factory;

        LocalServer(GameConfig config, long seed) throws Exception {
            var tls = SecureTransport.server(temp.resolve("tls"));
            server = new MultiplayerServer("127.0.0.1", 0, temp.resolve("world.dat"),
                    new AccountStore(temp.resolve("accounts")), tls.context(), seed, config);
            factory = (name, register) -> new MultiplayerClient("127.0.0.1", server.port(),
                    name, ("synthetic-only-" + name).toCharArray(), register, tls.fingerprint());
            task = new FutureTask<>(() -> {
                server.run();
                return null;
            });
            thread = new Thread(task, "headless-loopback");
            thread.start();
        }

        @Override
        public void close() throws Exception {
            try {
                server.close();
            } finally {
                thread.join(5000);
                assertFalse(thread.isAlive(), "server did not stop");
                task.get();
            }
        }
    }

    private static void until(String phase, BooleanSupplier ready, HeadlessBuilder... peers)
            throws Exception {
        long start = System.nanoTime();
        do {
            for (var peer : peers) peer.poll();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() - start < 10_000_000_000L);
        fail("Timeout waiting for " + phase);
    }

    @Test
    void schedulesReplayIndependently() {
        var cell = new Protocol.Edit(8, 12, 24, Blocks.AIR);
        var first = race(42, 0, cell);
        var second = race(42, 1, cell);
        assertEquals(second, race(42, 1, cell));
        assertEquals(first, race(42, 0, cell));
        assertNotEquals(first.get(4), second.get(4));
        assertNotEquals(first.get(0), race(43, 0, cell).get(0));
    }

    private static boolean sees(HeadlessBuilder viewer, HeadlessBuilder other) {
        return other.pose().equals(viewer.observe().players().get(other.pose().id()));
    }

    private static List<Slot> items(HeadlessBuilder... peers) {
        return Arrays.stream(peers).flatMap(p -> p.observe().inventory().stream())
                .filter(slot -> slot.count() != 0).toList();
    }

    @Test
    void oneBreakAndOnePickupSurviveBothReconnects() throws Exception {
        try (var local = new LocalServer(GameConfig.sandbox(), 42);
                var a = new HeadlessBuilder("builder0", local.factory, true);
                var b = new HeadlessBuilder("builder1", local.factory, true)) {
            var spawn = a.pose();
            int x = (int) spawn.x(), y = (int) Math.floor(spawn.y()) - 1, z = (int) spawn.z();
            var cell = new Protocol.Edit(x, y, z, Blocks.AIR);
            int material = a.type(x, y, z);
            assertNotEquals(Blocks.AIR, material);
            assertEquals(material, b.type(x, y, z));
            assertTrue(items(a, b).isEmpty());
            var peers = List.of(a, b);
            var scripts = List.of(race(42, 0, cell), race(42, 1, cell));
            // Submit the whole tick before waiting for any reply.
            for (int tick = 0; tick <= 5; tick++) {
                for (int i = 0; i < peers.size(); i++) {
                    peers.get(i).executeTick(scripts.get(i), tick);
                }
                if (tick == 1) until("both starting poses", () -> sees(a, b) && sees(b, a), a, b);
                if (tick == 3) {
                    until("edit results and shared drop", () -> !a.pending(cell) && !b.pending(cell)
                            && a.type(x, y, z) == Blocks.AIR && b.type(x, y, z) == Blocks.AIR
                            && a.observe().drops().size() == 1
                            && a.observe().drops().equals(b.observe().drops()), a, b);
                    var metrics = local.server.metricsSnapshot();
                    assertEquals(2, metrics.received().get(ServerMetrics.Family.BLOCK).messages());
                    assertEquals(1L, metrics.rejected().get(ServerMetrics.Rejection.EDIT_DENIED));
                    ItemDrop drop = a.observe().drops().values().iterator().next();
                    assertEquals(material, drop.type());
                    assertEquals(1, drop.count());
                    assertTrue(items(a, b).isEmpty());
                }
            }
            until("both approaches and pickup", () -> sees(a, b) && sees(b, a)
                    && a.observe().drops().isEmpty() && b.observe().drops().isEmpty()
                    && !items(a, b).isEmpty(), a, b);
            assertEquals(List.of(new Slot(material, 1)), items(a, b));
            var before = peers.stream().map(HeadlessBuilder::observe).toList();
            for (int i = 0; i < peers.size(); i++) {
                var builder = peers.get(i);
                var other = peers.get(1 - i);
                int oldId = before.get(i).session();
                builder.executeTick(scripts.get(i), 6 + i * 2);
                until("departure", () -> !other.observe().players().containsKey(oldId), other);
                builder.executeTick(scripts.get(i), 7 + i * 2);
                var snapshot = builder.observe();
                assertNotEquals(oldId, snapshot.session());
                assertEquals(before.get(i).inventory(), snapshot.inventory());
                assertTrue(snapshot.drops().isEmpty());
                assertEquals(Blocks.AIR, builder.type(x, y, z));
                until("rejoin", () -> sees(other, builder) && sees(builder, other), a, b);
            }
            assertEquals(List.of(new Slot(material, 1)), items(a, b));
        }
    }

    @Test
    void roadReachesBothCityFramesAndWorlds() throws Exception {
        try (var local = new LocalServer(GameConfig.cityGame(), Terrain.DEFAULT_SEED);
                var a = new HeadlessBuilder("builder0", local.factory, true);
                var b = new HeadlessBuilder("builder1", local.factory, true)) {
            var road = new Step(0, new City(new CityCommand(CityCommand.ROAD, 1,
                    List.of(new Polygon.Point(44, 24), new Polygon.Point(60, 24)))));
            a.executeTick(List.of(road), 0);
            until("road replication", () -> List.of(a, b).stream().allMatch(p ->
                    p.observe().city().roads().stream().anyMatch(r ->
                            r.x() == 55 && r.z() == 24 && r.type() == 1
                                    && p.type(55, r.y(), 24) == Blocks.ROAD_LINE_X)), a, b);
            assertEquals(a.observe().city().roads(), b.observe().city().roads());
        }
    }
}
