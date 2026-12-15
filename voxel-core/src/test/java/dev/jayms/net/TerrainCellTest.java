package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class TerrainCellTest {
    @Test void versionRangesAndTopPlanes() {
        assertEquals(3,new Terrain(42).version);
        for (int version : new int[]{0,7,568,599,668})
            assertThrows(IllegalArgumentException.class, () -> new Terrain(1,version));
        for (var season : AlpineSettings.Season.values()) {
            assertFalse(Terrain.detailedVersion(Terrain.snapshotVersion(16,season)));
            var detail = Terrain.detailed(100,16,season);
            assertTrue(Terrain.detailedVersion(detail.version));
            assertEquals(16,detail.years);
            assertEquals(season,detail.settings.season());
        }
        for (int version = 1; version <= 5; version++) {
            var terrain = new Terrain(42,version);
            for (int x : new int[]{-17,-16,-1,0,15,16}) {
                int y = terrain.surfaceHeight(x,-16);
                assertEquals((y+1)*16,terrain.surfaceUnits(x,-16));
                assertEquals(terrain.block(x,y,-16),terrain.cell(x,y,-16).material(15,15,15));
                assertEquals(0,terrain.cell(x,terrain.maxY()+1,-16).height());
            }
        }
    }
}
