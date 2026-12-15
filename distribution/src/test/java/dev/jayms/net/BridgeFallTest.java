package dev.jayms.net;

import static dev.jayms.net.LocalGame.BridgeState.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.*;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.city.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BridgeFallTest {
    @TempDir Path directory;
    private Path save() { return directory.resolve("world.dat"); }
    private final Vector3f eye = new Vector3f(6.5f, 24.5f, 4.5f), aim = new Vector3f(0, 0, 1);
    private final ChunkPos chunk = ChunkPos.fromBlock(6, 24, 7);
    private int cityEdits;
    private final CitySimulation.Ground ground = new CitySimulation.Ground() {
        public int type(int x, int y, int z) { return 0; }
        public void apply(List<Edit> edits) { cityEdits += edits.size(); }
        public boolean occupied(int x, int y, int z, int width, int depth) { return false; }
    };
    private LocalGame game;

    private World open() throws Exception {
        game = new LocalGame(save(), 42, 6);
        var world = new World(game.seed, game.models, game.generatorVersion);
        for (var edit : game.edits.values()) world.apply(edit);
        world.addChunk(chunk, new Chunk());
        game.startGame(GameConfig.sandbox(), ground);
        return world;
    }

    private void put(World world, Edit e) {
        WorldVoxels.remember(game.edits, e);
        world.apply(e);
    }

    private void build(World world) {
        for (int x = 4; x <= 8; x++) {
            put(world, new Edit(x, 24, 7, x == 5 ? Blocks.WOOD : Blocks.PLANKS));
            put(world, new Edit(x, 20, 7, Blocks.STONE));
        }
        for (int x : new int[]{3, 9, 13}) put(world, new Edit(x, 24, 7, Blocks.STONE));
        game.inventory.add(Blocks.PLANKS, 6);
        game.drops.put(1, new ItemDrop(1, Blocks.WOOD, 2, 13, 26, 7));
    }

    private void load(World world, long id) throws IOException {
        game.loadBridge(world, id, eye, aim, e -> false);
    }

    private void check(World world) {
        for (int x : new int[]{3, 9, 13}) assertEquals(Blocks.STONE, world.getBlock(x, 24, 7));
        for (int x = 4; x <= 8; x++) assertEquals(Blocks.STONE, world.getBlock(x, 20, 7));
        for (int type : new int[]{Blocks.WOOD, Blocks.PLANKS}) {
            long count = game.inventory.countType(type)
                    + game.drops.values().stream().filter(d -> d.type() == type).mapToInt(ItemDrop::count).sum()
                    + game.span().sources().stream().filter(e -> e.type() == type).count();
            for (int x = 4; x <= 8; x++)
                for (int y = 21; y <= 24; y++) if (world.getBlock(x, y, 7) == type) count++;
            assertEquals(type == Blocks.WOOD ? 3 : 10, count);
        }
        assertEquals(6, game.inventory.countType(Blocks.PLANKS));
        assertEquals(Map.of(1, new ItemDrop(1, Blocks.WOOD, 2, 13, 26, 7)), game.drops);
    }

    private int settle(World world) {
        for (int t = 1; t <= SpanLedger.MAX_TICKS; t++) {
            var state = game.tickBridge(world, 1f / 120, e -> false);
            if (state == SETTLED) return t;
            assertEquals(FALLING, state);
        }
        throw new AssertionError("Deck never settled");
    }

    @Test void conserveThroughDetachFallAndRest() throws Exception {
        long start, detach, reload, bytes;
        try (var world = open()) {
            build(world);
            check(world);
            game.save();
            assertEquals(9, Files.readAllBytes(save())[3]);
        }
        try (var world = open()) {
            start = System.nanoTime();
            load(world, 1);
            detach = System.nanoTime() - start;
            check(world);
            assertEquals(5, game.span().sources().size());
            assertThrows(IOException.class, () -> load(world, 1));
            assertThrows(IOException.class, () -> load(world, 2));
            assertFalse(game.edit(new Edit(4, 24, 7, Blocks.PLANKS), 0, 0));
            game.save();
            bytes = Files.size(save());
        }
        start = System.nanoTime();
        float displacement;
        try (var world = open()) {
            reload = System.nanoTime() - start;
            check(world);
            assertEquals(0, game.span().ticks());
            assertEquals(FALLING, game.tickBridge(world, .1f, e -> false));
            displacement = game.bridgeDisplacement();
            assertTrue(displacement < 0);
            game.save();
        }
        try (var world = open()) {
            assertEquals(displacement, game.bridgeDisplacement());
            int prior = game.span().ticks();
            start = System.nanoTime();
            int ticks = prior + settle(world);
            long settle = System.nanoTime() - start;
            check(world);
            game.save();
            System.out.printf("seed=42 mixed=5 drop=3 detach_us=%d pending_bytes=%d reopen_us=%d ticks=%d remaining_%d_ticks_us=%d settled_bytes=%d%n",
                    detach / 1000, bytes, reload / 1000, ticks, ticks - prior, settle / 1000, Files.size(save()));
        }
        try (var world = open()) {
            check(world);
            assertEquals(1, game.span().lastId());
            assertFalse(game.span().pending());
            assertEquals(IDLE, game.tickBridge(world, .1f, e -> false));
            for (int x = 4; x <= 8; x++) {
                assertEquals(Blocks.AIR, world.getBlock(x, 24, 7));
                assertEquals(x == 5 ? Blocks.WOOD : Blocks.PLANKS, world.getBlock(x, 21, 7));
            }
            assertThrows(IOException.class, () -> load(world, 1));
        }
    }

    @Test void blockedAndUnloadedStayPendingEvenAfterReload() throws Exception {
        var obstruction = new Edit(7, 21, 7, Blocks.STONE);
        try (var world = open()) {
            build(world);
            load(world, 1);
            assertEquals(BLOCKED, game.tickBridge(world, .1f, e -> e.y() == 22));
            world.unloadChunk(chunk);
            assertEquals(BLOCKED, game.tickBridge(world, .1f, e -> false));
            world.addChunk(chunk, new Chunk());
            put(world, obstruction);
            assertEquals(BLOCKED, game.tickBridge(world, .1f, e -> false));
            assertEquals(0, game.span().ticks());
            game.save();
        }
        try (var world = open()) {
            check(world);
            assertEquals(BLOCKED, game.tickBridge(world, .1f, e -> false));
            assertEquals(Blocks.STONE, world.getBlock(7, 21, 7));
            put(world, obstruction.withType(Blocks.AIR));
            settle(world);
            check(world);
        }
    }

    @Test void deniedWithoutMutation() throws Exception {
        try (var world = open(); var unrelated = new World(42)) {
            build(world);
            var before = Map.copyOf(game.edits);
            long revision = game.edits.revision();
            assertThrows(IOException.class, () -> load(unrelated, 1));
            assertThrows(IOException.class, () -> load(world, 0));
            assertThrows(IOException.class, () -> load(world, 2));
            assertThrows(IOException.class, () -> game.loadBridge(world, 1, eye, new Vector3f(), e -> false));
            assertThrows(IOException.class, () -> game.loadBridge(world, 1, eye, aim, e -> e.x() == 8));
            assertThrows(IOException.class, () -> game.loadBridge(world, 1, eye, aim, e -> e.y() == 21));
            assertEquals(before, game.edits);
            assertEquals(revision, game.edits.revision());
            assertEquals(0, game.span().lastId());
            check(world);
            world.unloadChunk(chunk);
            assertThrows(IOException.class, () -> load(world, 1));
            world.addChunk(chunk, new Chunk());
            for (var invalid : List.of(new Edit(9, 24, 7, Blocks.AIR), new Edit(5, 24, 6, Blocks.WOOD),
                    new Edit(8, 21, 7, Blocks.piece(Blocks.STONE, 1), 1, 0, 0, 0),
                    new Edit(8, 20, 7, Blocks.WATER), new Edit(8, 25, 7, Blocks.STONE))) {
                int old = world.getBlock(invalid.x(), invalid.y(), invalid.z());
                put(world, invalid);
                var snapshot = Map.copyOf(game.edits);
                assertThrows(IOException.class, () -> load(world, 1));
                assertEquals(snapshot, game.edits);
                put(world, new Edit(invalid.x(), invalid.y(), invalid.z(), old));
            }
            check(world);
        }
    }

    @Test void denyCityAndOversizedDeck() throws Exception {
        try (var world = open()) {
            build(world);
            game.startGame(GameConfig.cityGame(), ground);
            int initialRoads = cityEdits;
            assertThrows(IOException.class, () -> load(world, 1));
            assertEquals(initialRoads, cityEdits);
            check(world);
            game.startGame(GameConfig.sandbox(), ground);
            world.addChunk(new ChunkPos(1, 1, 0), new Chunk());
            for (int x = 9; x <= 19; x++) {
                put(world, new Edit(x, 24, 7, Blocks.PLANKS));
                put(world, new Edit(x, 20, 7, Blocks.STONE));
            }
            put(world, new Edit(20, 24, 7, Blocks.STONE));
            var snapshot = Map.copyOf(game.edits);
            assertThrows(IOException.class, () -> load(world, 1));
            assertEquals(snapshot, game.edits);
            assertFalse(game.span().pending());
        }
    }

    @Test void verifyRevisionCapacityForBothBatchesBeforeDetach() throws Exception {
        try (var world = open()) {
            build(world);
            try (var out = new DataOutputStream(Files.newOutputStream(save()))) {
                out.writeInt(9);
                out.writeLong(42);
                out.writeInt(6);
                game.models.write(out);
                game.inventory.write(out);
                out.writeByte(20);
                BrickEdits.write(out, new BrickEdits.Frame(6, -1, BrickEdits.MAX_REVISION - 5,
                        List.copyOf(game.edits.values())), game.models);
                out.writeInt(1);
                game.drops.get(1).write(out);
            }
        }
        try (var world = open()) {
            assertThrows(IOException.class, () -> load(world, 1));
            assertEquals(BrickEdits.MAX_REVISION - 5, game.edits.revision());
            check(world);
        }
    }

    @Test void denseButEmptyLandingSurvivesReloadAndSettlesWithoutUndo() throws Exception {
        try (var world = open()) {
            build(world);
            for (int x = 4; x <= 6; x++) {
                for (int n = 0; n < 3000; n++)
                    put(world, new Edit(x, 21, 7, Blocks.AIR, 4, n % 16, n / 16 % 16, n / 256));
                assertEquals(Blocks.AIR, world.getBlock(x, 21, 7));
            }
            assertTrue(game.edits.size() > BrickEdits.BATCH);
            load(world, 1);
            game.save();
        }
        try (var world = open()) {
            settle(world);
            assertFalse(game.span().pending());
            assertEquals(18, game.edits.size()); // 13 original cells plus five full landing cells
            check(world);
            game.save();
        }
        try (var world = open()) {
            check(world);
            assertEquals(Blocks.WOOD, world.getBlock(5, 21, 7));
            assertEquals(IDLE, game.tickBridge(world, .1f, e -> false));
        }
    }

    @Test void corruptOrTruncatedLedgerFailsClosed() throws Exception {
        try (var world = open()) {
            build(world);
            load(world, 1);
            game.save();
        }
        var bytes = Files.readAllBytes(save());
        Files.write(save(), Arrays.copyOf(bytes, bytes.length - 1));
        assertThrows(IOException.class, () -> new LocalGame(save(), 0));
        bytes[bytes.length - 5] ^= 1;
        Files.write(save(), bytes);
        assertThrows(IOException.class, () -> new LocalGame(save(), 0));
    }

    @Test void perpendicularDeckWithMaximumDrop() throws Exception {
        try (var world = open()) {
            world.addChunk(new ChunkPos(0, 0, 0), new Chunk());
            for (int z = 6; z <= 8; z++) {
                put(world, new Edit(6, 24, z, Blocks.PLANKS));
                put(world, new Edit(6, 11, z, Blocks.STONE));
            }
            for (int z : new int[]{5, 9}) put(world, new Edit(6, 24, z, Blocks.STONE));
            game.loadBridge(world, 1, new Vector3f(3, 24.5f, 7.5f), new Vector3f(1, 0, 0), e -> false);
            assertEquals(12, game.span().fall());
            settle(world);
            for (int z = 6; z <= 8; z++) assertEquals(Blocks.PLANKS, world.getBlock(6, 12, z));
        }
    }
}
