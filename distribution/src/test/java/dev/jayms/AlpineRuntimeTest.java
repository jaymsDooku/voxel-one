package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.model.ModelLibrary;
import dev.jayms.render.WorldSkyVisibility;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AlpineRuntimeTest {
    @Test void selectionAndEditsSurviveReload(@TempDir Path directory) throws Exception {
        Path save = directory.resolve("world.dat");
        var game = new LocalGame(save, 42, 4);
        var roof = new Protocol.Edit(0, 255, 0, Blocks.STONE);
        game.edits.put(roof.key(), roof);
        game.save();
        var restored = new LocalGame(save, -1);
        assertEquals(42, restored.seed);
        assertEquals(4, restored.generatorVersion);
        assertEquals(roof, restored.edits.get(roof.key()));
        var city = new CitySaves(save).create("Alpine", null, 23, 4);
        assertEquals(4, new LocalGame(city, 0).generatorVersion);
        for (int version = 1; version <= 3; version++) {
            Path old = directory.resolve("old" + version);
            new LocalGame(old, 42, version).save();
            var legacy = new LocalGame(old, 0, 4);
            assertEquals(version, legacy.generatorVersion);
            assertFalse(legacy.edit(new Protocol.Edit(0, 96, 0, 0), Blocks.STONE, 0));
            assertFalse(new Protocol.Pose(1, 0, 128, 0, 0, 0).validFor(version));
        }
        assertTrue(new Protocol.Pose(1, 0, 287, 0, 0, 0).validFor(4));
        assertFalse(new Protocol.Pose(1, 0, 288, 0, 0, 0).validFor(4));
        assertFalse(new Protocol.Edit(0, 256, 0, Blocks.STONE).validFor(4));
    }

    private void travel(World world, int x, int y) throws Exception {
        long deadline = System.nanoTime() + 15_000_000_000L;
        do {
            world.streamAsync(x, y, 0, 2_000_000);
            assertTrue(System.nanoTime() < deadline, "Streaming stalled");
            Thread.sleep(1);
        } while (!world.nearbyReady(x, 0, 0));
        assertTrue(world.isLoaded(x, Terrain.MIN_Y, 0));
        assertTrue(world.isLoaded(x, 287, 0));
        assertTrue(world.skyColumnReady(new ChunkPos(x / 16, 0, 0)));
    }

    @Test void tallColumnsReplayAndTrackSkyAcrossTravel() throws Exception {
        try (var world = new World(42, new ModelLibrary(), 4)) {
            world.apply(new Protocol.Edit(0, 255, 0, Blocks.STONE));
            travel(world, 0, 248);
            assertEquals(128, world.lightingBase());
            assertEquals(Blocks.STONE, world.getBlock(0, 255, 0));
            assertEquals(0f, WorldSkyVisibility.build(world).sample(.5f, 254, .5f));
            travel(world, 0, 20);
            assertEquals(-32, world.lightingBase());
            assertTrue(world.requiresSkyCeiling(0, 0));
            travel(world, 512, 240);
            assertTrue(world.skyTerrainEquivalent(new ChunkPos(32, 0, 0)));
            assertFalse(world.isLoaded(0, 255, 0));
            travel(world, 0, 245);
            assertEquals(Blocks.STONE, world.getBlock(0, 255, 0));
        }
    }
}
