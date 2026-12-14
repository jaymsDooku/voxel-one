package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import java.util.HashSet;
import dev.jayms.ChunkGenerator;
import dev.jayms.ChunkPos;
import org.junit.jupiter.api.Test;

class AlpineMaterialTest {
    @Test void ordinaryStoneRemainsHarvestableNearSpawn() {
        for (long seed : new long[]{748291,-819,81}) {
            var t = new Terrain(seed,5);
            int deposits = 0;
            for (int x = -128; x <= 128; x += 8)
                for (int z = -128; z <= 128; z += 8) {
                    var f = t.fields(x,z);
                    // Match the quarry eligibility and vertical search of CityHarvesting.
                    if (f.geology() < .4 || f.settlement() || f.waterLevel() >= f.height()) continue;
                    for (int y = f.height()-16; y <= f.height()-5; y++)
                        if (t.block(x,y,z) == Blocks.STONE) deposits++;
                }
            assertTrue(deposits >= 32, "stone deposits for seed " + seed);
        }
    }

    @Test void geologicalUnitsAndTransitionScatter() {
        var t = new Terrain(748291,5);
        var units = new HashSet<Integer>();
        int edges = 0;
        for (int x = -100; x < 100; x++)
            for (int z = -790; z < -690; z++) {
                var f = t.fields(x,z);
                int y = f.snow().ground();
                int surface = t.block(x,y,z);
                units.add(surface);
                if (f.shape().scree() || f.rockExposure() || f.waterLevel() > y) continue;
                if (surface == Blocks.GRAVEL && t.block(x+1,t.fields(x+1,z).snow().ground(),z)
                        == Blocks.GRASS) edges++;
            }
        for (int type : new int[]{Blocks.GRANITE,Blocks.SHALE,Blocks.LIMESTONE,Blocks.GRAVEL})
            assertTrue(units.contains(type), "missing " + type);
        assertTrue(edges > 0);
        for (int id = Blocks.FIRN; id <= Blocks.GRAVEL; id++) {
            assertTrue(Blocks.valid(id));
            assertFalse(Blocks.isModel(id));
            assertFalse(Blocks.name(id).startsWith("Model"));
            assertEquals(3,Blocks.color(id).length);
        }
        for (int id = 190; id < 199; id++) assertFalse(Blocks.valid(id));
    }

    @Test void crossChunkPineBranches() throws Exception {
        Terrain t = new Terrain(748291,5);
        for (int x = -640; x < -1; x++) {
            if (Math.floorMod(x,16) != 15) continue;
            for (int z = -400; z < 0; z++) {
                var f = t.fields(x,z);
                if (f.stand().species() != AlpineStand.Species.PINE) continue;
                int top = f.height()+f.stand().height();
                if (t.block(x,top-1,z) != Blocks.WOOD ||
                        t.block(x+1,top-1,z) != Blocks.PINE_NEEDLES) continue;
                for (int pass = 0; pass < 2; pass++) {
                    t.clearCaches();
                    int cx = Math.floorDiv(x,16), cz = Math.floorDiv(z,16);
                    var crown = new ChunkPos(cx,Math.floorDiv(top,16),cz);
                    var branch = new ChunkPos(cx+1,Math.floorDiv(top-1,16),cz);
                    try (var a = ChunkGenerator.generate(pass == 0 ? crown : branch,t);
                         var b = ChunkGenerator.generate(pass == 0 ? branch : crown,t)) {
                        assertEquals(Blocks.PINE_NEEDLES,(pass == 0 ? a : b).getBlock(15,top%16,z&15));
                        assertEquals(Blocks.PINE_NEEDLES,(pass == 0 ? b : a).getBlock(0,(top-1)%16,z&15));
                    }
                }
                return;
            }
        }
        fail("Expected a pine spanning a negative-coordinate chunk boundary");
    }
}
