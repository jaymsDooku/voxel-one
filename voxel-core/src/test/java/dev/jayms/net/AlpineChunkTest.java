package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.ChunkGenerator;
import dev.jayms.ChunkPos;
import org.junit.jupiter.api.Test;

class AlpineChunkTest {
    @Test void generatedChunksMatchDirectSampling() throws Exception {
        Terrain terrain = new Terrain(748291,4);
        for (int cz : new int[]{-48,-6,19})
            for (int cy = -2; cy <= terrain.maxY()/16; cy++) {
                var pos = new ChunkPos(-1,cy,cz);
                try (var chunk = ChunkGenerator.generate(pos, terrain)) {
                    for (int x = 0; x < 16; x++)
                        for (int z = 0; z < 16; z++)
                            for (int y = 0; y < 16; y++)
                                assertEquals(terrain.block(x-16,cy*16+y,cz*16+z),
                                        chunk.getBlock(x,y,z));
                }
            }
    }
}
