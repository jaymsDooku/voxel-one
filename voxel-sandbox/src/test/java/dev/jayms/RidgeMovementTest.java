package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.AlpineSettings;
import dev.jayms.net.Terrain;
import dev.jayms.net.model.ModelLibrary;
import dev.jayms.player.Player;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class RidgeMovementTest {
    @Test void jumpLandAndWalkUpGeneratedQuarterStep() throws Exception {
        int snapshot = Terrain.detailVersion(8,AlpineSettings.Season.WINTER);
        try (var world = new World(748291,new ModelLibrary(),snapshot)) {
            var pos = ChunkPos.fromBlock(51,220,-480);
            world.addChunk(pos,ChunkGenerator.generate(pos,world.terrain()));
            var player = new Player(new Vector3f(51.5f,222,-479.5f),180,0,new Camera());
            for (int i=0;i<90;i++) player.step(world,1f/60,0,0,false,false);
            assertTrue(player.grounded());
            assertEquals(220.75,player.position().y,.002);
            player.step(world,1f/60,0,0,true,false);
            assertFalse(player.grounded());
            assertTrue(player.position().y>220.85);
            for (int i=0;i<90;i++) player.step(world,1f/60,0,0,false,false);
            assertEquals(220.75,player.position().y,.002);
            for (int i=0;i<14;i++) player.step(world,1f/60,1,0,false,false);
            assertTrue(player.position().x<51);
            assertTrue(player.grounded());
            assertEquals(221,player.position().y,.002);
        }
    }
}
