package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class AlpineReliefTest {
    @Test void rangesAndLegacyCeilings() {
        for (long seed : new long[]{748291, -819}) {
            Terrain terrain = new Terrain(seed, 4);
            int max = 0;
            for (int x = -2100; x < 2100; x += 51)
                for (int z = -1800; z < 0; z += 49) {
                    int h = terrain.fields(x,z).height();
                    if (h > max) assertTrue(terrain.block(x,h,z) != Blocks.AIR);
                    max = Math.max(max, h);
                }
            assertTrue(max > 150 && max <= terrain.maxY() - 15, "peak " + max);
            assertEquals(26, terrain.column(8,24).height());
            for (int version = 1; version <= 3; version++) {
                Terrain old = new Terrain(seed, version);
                assertEquals(95, old.maxY());
                assertEquals(Blocks.AIR, old.block(8,96,24));
            }
        }
    }

    @Test void settingsChangeTheRangeProfile() {
        Geography g = new Geography(3);
        var base = new AlpineLandscape(g, AlpineSettings.DEFAULT);
        var p = base.warp(-58, -309, 3);
        assertEquals(p, base.warp(-58, -309, 3));
        assertNotEquals(p.x() + 58, p.z() + 309);
        assertNotEquals(p, base.warp(-58, -309, 1));
        for (var settings : new AlpineSettings[]{
                new AlpineSettings(1,.52,2.03,92), new AlpineSettings(6,.2,2.03,92),
                new AlpineSettings(6,.52,1.4,92), new AlpineSettings(6,.52,2.03,0)}) {
            var other = new AlpineLandscape(g, settings);
            if (settings.warpStrength() == 0)
                assertEquals(new AlpineLandscape.Point(-58,-309), other.warp(-58,-309,3));
            Terrain custom = new Terrain(3, settings), canonical = new Terrain(3, AlpineSettings.DEFAULT);
            assertEquals(canonical.fields(8,24), custom.fields(8,24));
            boolean changed = false;
            for (int x = -2200; x <= 0; x += 20)
                changed |= canonical.column(x,-309).height() != custom.column(x,-309).height();
            assertTrue(changed);
            double delta = 0;
            for (int x = -2200; x <= 0; x += 5)
                delta += Math.abs(base.relief(x,-309) - other.relief(x,-309));
            assertTrue(delta > 100);
        }
        assertThrows(IllegalArgumentException.class, () -> new AlpineSettings(9,.5,2,0));
        assertThrows(IllegalArgumentException.class, () -> new AlpineSettings(3,Double.NaN,2,0));
        assertThrows(IllegalArgumentException.class, () -> new AlpineSettings(3,.5,4,0));
        assertThrows(IllegalArgumentException.class, () -> new AlpineSettings(3,.5,2,Double.POSITIVE_INFINITY));
    }
}
