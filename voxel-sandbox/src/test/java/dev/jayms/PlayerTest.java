package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;
import dev.jayms.player.Player;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class PlayerTest {
    private World floor() {
        World w = new World();
        Chunk c = new Chunk();
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) c.setBlock(x, 0, z, 3);
        w.addChunk(new ChunkPos(0, 0, 0), c);
        return w;
    }

    @Test
    void gravityLandingAndJump() {
        World w = floor();
        Player p = new Player(new Vector3f(8, 5, 8), 0, 0, new Camera());
        for (int i = 0; i < 120; i++) p.step(w, 1f / 60, 0, 0, false, false);
        assertEquals(1, p.position().y, .002);
        assertTrue(p.grounded());
        p.step(w, 1f / 60, 0, 0, true, false);
        assertTrue(p.position().y > 1.1);
        assertFalse(p.grounded());
        int takeoffs = 0;
        for (int i = 0; i < 120; i++) {
            boolean landed = p.grounded();
            p.step(w, 1f / 60, 0, 0, true, false);
            if (landed && !p.grounded()) takeoffs++;
        }
        assertTrue(takeoffs >= 2, "Holding jump should launch again after each landing");
        for (int i = 0; i < 120; i++) p.step(w, 1f / 60, 0, 0, false, false);
        assertEquals(1, p.position().y, .002);
        assertTrue(p.grounded());
    }

    @Test
    void wallsStopMovementAndDiagonalSpeedIsNormalized() {
        World w = floor();
        for (int y = 1; y < 4; y++) w.setBlock(9, y, 8, 3);
        Player p = new Player(new Vector3f(8, 1.001f, 8.5f), 0, 0, new Camera());
        for (int i = 0; i < 60; i++) p.step(w, 1f / 60, 1, 0, false, false);
        assertEquals(8.7, p.position().x, .002);
        Player diagonal = new Player(new Vector3f(3, 1.001f, 3), 0, 0, new Camera());
        diagonal.step(w, .1f, 1, 1, false, false);
        Vector3f displacement = diagonal.position().sub(3, diagonal.position().y, 3);
        assertTrue(displacement.length() > .2 && displacement.length() < .5);
    }

    @Test
    void pendingSolidPlacementStopsMovementAndLateBlocksRecover() {
        World w = floor();
        Player p = new Player(new Vector3f(8.5f, 1.001f, 8.5f), 0, 0, new Camera());
        w.setBlock(9, 1, 8, 3); // Optimistic placement reserves collision before the server reply.
        for (int i = 0; i < 60; i++) p.step(w, 1f / 60, 1, 0, false, false);
        assertFalse(p.collides(w));
        assertTrue(p.position().x < 8.701f);
        w.setBlock(8, 1, 8, 3); // A remote edit arrives overlapping the client's newer position.
        p.resolvePenetration(w);
        assertFalse(p.collides(w));
        Vector3f recovered = p.position();
        for (int i = 0; i < 60; i++) p.step(w, 1f / 60, 0, recovered.z < 8 ? -1 : 1, false, false);
        assertTrue(
                p.position().distance(recovered) > 1,
                "Recovered " + recovered + " then " + p.position());
    }

    @Test
    void flightAscendsHoversDescendsAndReturnsToGravity() {
        World w = floor();
        Player p = new Player(new Vector3f(8, 3, 8), 0, 0, new Camera());
        p.toggleFlight();
        for (int i = 0; i < 30; i++) p.step(w, 1f / 60, 0, 0, true, false, false);
        assertTrue(p.position().y > 6);
        float height = p.position().y;
        for (int i = 0; i < 120; i++) p.step(w, 1f / 60, 0, 0, false, false, false);
        assertTrue(p.position().y >= height);
        float hovering = p.position().y;
        for (int i = 0; i < 30; i++) p.step(w, 1f / 60, 0, 0, false, false, false);
        assertEquals(hovering, p.position().y, .001);
        for (int i = 0; i < 30; i++) p.step(w, 1f / 60, 0, 0, false, false, true);
        assertTrue(p.position().y < hovering - 3);
        p.toggleFlight();
        for (int i = 0; i < 180; i++) p.step(w, 1f / 60, 0, 0, false, false);
        assertEquals(1, p.position().y, .002);
        assertTrue(p.grounded());
    }

    @Test
    void accelerationIsSmoothAndAnimationStopsAtRest() {
        World w = floor();
        Player p = new Player(new Vector3f(3, 1.001f, 8), 0, 0, new Camera());
        p.step(w, 1f / 60, 1, 0, false, false);
        float first = p.position().x - 3;
        p.step(w, 1f / 60, 1, 0, false, false);
        float second = p.position().x - 3 - first;
        assertTrue(second > first);
        for (int i = 0; i < 30; i++) p.step(w, 1f / 60, 1, 0, false, false);
        assertTrue(p.walkAmount() > .8);
        assertTrue(p.walkPhase() > 0);
        for (int i = 0; i < 120; i++) p.step(w, 1f / 60, 0, 0, false, false);
        assertTrue(p.walkAmount() < .001);
    }

    @Test
    void negativeChunkCoordinatesAndWorldEdge() {
        World w = floor();
        Player p = new Player(new Vector3f(.4f, 1.001f, 8), 180, 0, new Camera());
        for (int i = 0; i < 60; i++) p.step(w, 1f / 60, 1, 0, false, false);
        assertTrue(p.position().x >= .299f);
        Chunk c = new Chunk();
        w.addChunk(new ChunkPos(-1, 0, -1), c);
        w.setBlock(-1, 1, -1, 3);
        assertEquals(3, w.getBlock(-1, 1, -1));
    }

    @Test
    void mountedPlayerMovesDismountsAndKeepsCollision() {
        World world = new World();
        Chunk chunk = new Chunk();
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++) chunk.setBlock(x, 0, z, Blocks.STONE);
        world.addChunk(new ChunkPos(0, 0, 0), chunk);
        var player = new Player(new Vector3f(3.5f, 1.01f, 3.5f), 0, 0, new Camera());
        player.mount(true, new Vector3f(3.5f, 1.01f, 3.5f));
        player.toggleFlight();
        assertFalse(player.flying());
        for (int n = 0; n < 30; n++) player.step(world, .02f, 1, 0, false, false);
        assertTrue(player.position().x > 6);
        assertTrue(player.position().y > 1.7f);
        player.mount(false, null);
        player.step(world, .1f, 0, 0, false, false);
        assertFalse(player.mounted());
        assertEquals(1, player.position().y, .02);
        assertFalse(player.collides(world));
    }

    @Test
    void modelsUseActualVoxelsForCollisionAndRayHits() throws Exception {
        World world = new World();
        Chunk chunk = new Chunk();
        for (int x = 0; x < 16; x++)
            for (int z = 0; z < 16; z++) chunk.setBlock(x, 0, z, Blocks.STONE);
        world.addChunk(new ChunkPos(0, 0, 0), chunk);
        world.setBlock(8, 1, 8, Blocks.FLOWER_POT);
        Player beside = new Player(new Vector3f(9.15f, 1.001f, 8.5f), 0, 0, new Camera());
        assertFalse(beside.collides(world));
        Player inside = new Player(new Vector3f(8.5f, 1.001f, 8.5f), 0, 0, new Camera());
        assertTrue(inside.collides(world));
        assertNull(
                BlockRaycaster.cast(
                        world, new Vector3f(8.95f, 1.35f, 12), new Vector3f(0, 0, -1), 6));
        assertNotNull(
                BlockRaycaster.cast(
                        world, new Vector3f(8.5f, 1.35f, 12), new Vector3f(0, 0, -1), 6));
        assertEquals(1, chunk.models().size());
        world.setBlock(8, 1, 8, 0);
        assertTrue(chunk.models().isEmpty());
    }

    @Test
    void playerCanStandAtSettlementAndWadeOutOfRiver() {
        Terrain terrain = new Terrain(Terrain.DEFAULT_SEED);
        int riverX = -1;
        for (int x = 40; x < 100; x++) {
            var f = terrain.fields(x, 24);
            if (f.waterLevel() > f.height() + 2) {
                riverX = x;
                break;
            }
        }
        assertTrue(riverX > 0);
        World world = new World(Terrain.DEFAULT_SEED);
        for (int cx = -1; cx <= 7; cx++)
            for (int cz = 0; cz <= 2; cz++)
                for (int cy = 0; cy <= 3; cy++) {
                    ChunkPos pos = new ChunkPos(cx, cy, cz);
                    world.addChunk(pos, ChunkGenerator.generate(pos, terrain));
                }
        var player =
                new Player(
                        new Vector3f(8.5f, 27.01f, 24.5f), 0, 0, new Camera());
        for (int i = 0; i < 120; i++) player.step(world, 1f / 60, 0, 0, false, false);
        assertTrue(player.grounded());
        assertEquals(27, player.position().y, .02);
        var f = terrain.fields(riverX, 24);
        player =
                new Player(
                        new Vector3f(riverX + .5f, f.waterLevel() + 1.01f, 24.5f),
                        180,
                        0,
                        new Camera());
        for (int i = 0; i < 120; i++) player.step(world, 1f / 60, 0, 0, false, false);
        assertTrue(player.grounded());
        assertEquals(
                f.height() + 1,
                player.position().y,
                .02,
                "Water should not behave like solid terrain");
        for (int i = 0; i < 360; i++) player.step(world, 1f / 60, 1, 0, i % 45 == 0, false);
        assertTrue(
                player.position().x < riverX - 8,
                "Shaped banks should allow exit on foot with jumps: "
                        + player.position()
                        + ", riverX="
                        + riverX);
    }
}
