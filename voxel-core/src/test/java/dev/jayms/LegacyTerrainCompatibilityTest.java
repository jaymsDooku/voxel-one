package dev.jayms;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.jayms.net.Terrain;
import org.junit.jupiter.api.Test;

final class LegacyTerrainCompatibilityTest {
    // Captured on 2dbdea2 before introducing alpine terrain. Changing these values
    // would require a compatibility investigation for existing saved worlds.
    @Test
    void terrainV1ThroughV3RetainsItsGeneratedBlocks() {
        assertEquals(-1187841555581379148L, fingerprint(1));
        assertEquals(1000328118461795927L, fingerprint(2));
        assertEquals(1248677773555644289L, fingerprint(3));
    }

    private static long fingerprint(int version) {
        long hash = 17;
        for (long seed : new long[] {748291, -91, 42}) {
            Terrain terrain = new Terrain(seed, version);
            for (int x : new int[] {-513, -301, -17, -16, -1, 0, 8, 63, 132, 210, 418, 799}) {
                for (int z : new int[] {-728, -384, -129, -72, -1, 0, 24, 128, 232, 448, 581}) {
                    var column = terrain.column(x, z);
                    hash = 31 * hash + column.height();
                    hash = 31 * hash + column.biome().name().hashCode();
                    hash = 31 * hash + terrain.surfaceHeight(x, z);
                    for (int y = -33; y <= 96; y++) {
                        hash = 31 * hash + terrain.block(x, y, z);
                    }
                }
            }
        }
        return hash;
    }
}
