package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

class AlpineClimateTest {
    @Test void seasonsAndExposure() {
        assertTrue(AlpineLandscape.sunlight(0,-1) > AlpineLandscape.sunlight(0,1));
        Terrain winter = new Terrain(748292, 4);
        assertEquals(AlpineSettings.Season.WINTER, winter.settings.season());
        Terrain summer = new Terrain(748292, AlpineSettings.DEFAULT);
        var zones = EnumSet.noneOf(Geography.Zone.class);
        int melts = 0, sheltered = 0;
        for (int x = -2000; x < 1800; x += 33)
            for (int z = -2800; z < 0; z += 27) {
                var w = winter.fields(x,z);
                var s = summer.fields(x,z);
                assertEquals(w.height(), s.height());
                assertEquals(48, s.ecology().snowline() - w.ecology().snowline(), 1e-10);
                zones.add(w.ecology().zone());
                if (w.ecology().zone() == Geography.Zone.NIVAL) {
                    assertEquals(Blocks.SNOW, winter.block(x,w.height(),z));
                    if (summer.block(x,s.height(),z) != Blocks.SNOW) melts++;
                }
                if (w.waterLevel() <= w.height() && w.ecology().rainShadow() > .8) {
                    assertTrue(w.moisture() < .57);
                    sheltered++;
                }
            }
        assertEquals(EnumSet.allOf(Geography.Zone.class), zones);
        assertTrue(melts > 20 && sheltered > 20);
    }

    @Test void treesAndMarineCooling() {
        Terrain terrain = new Terrain(748291,4);
        Geography noise = new Geography(terrain.seed);
        int trunks = 0, limited = 0;
        for (int x = -64; x < 64; x++) {
            var sea = terrain.fields(x,320);
            assertTrue(sea.height() < Geography.SEA_LEVEL);
            assertEquals(.48 + .4 * noise.noise(x / 420., 320 / 420., 91)
                    + .18 * (sea.ecology().sunlight() - .8), sea.temperature(), 1e-10);
            for (int z = -2200; z < 0; z += 7) {
                var f = terrain.fields(x,z);
                if (terrain.block(x,f.height()+1,z) == Blocks.WOOD) {
                    assertTrue(f.height() < f.ecology().treeline());
                    trunks++;
                }
                if (f.height() >= f.ecology().treeline()) {
                    assertEquals(0, f.ecology().treeChance());
                    limited++;
                }
            }
        }
        assertTrue(trunks > 0 && limited > 0, trunks + "/" + limited);
    }
}
