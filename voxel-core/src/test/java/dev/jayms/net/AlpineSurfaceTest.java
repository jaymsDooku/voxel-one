package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AlpineSurfaceTest {
    @Test void mirroredSceneryAnchorsAreDistinct() {
        var ids = new java.util.HashSet<Long>();
        for (int x = -32; x < 32; x++) for (int z = -192; z < 192; z++)
            assertTrue(ids.add(AlpineScenery.id(748291,x,z)));
    }

    private final Terrain t = Terrain.detailed(748291,8,AlpineSettings.Season.SUMMER);

    @Test void bankRetainsWetFaceAndUnmodifiedWater() {
        int x = 65, z = -721;
        var n = t.fields(x+1,z);
        int y = t.surfaceHeight(x,z);
        assertEquals(y,n.waterLevel());
        var bank = t.cell(x,y,z);
        assertFalse(bank.flat());
        for (int u=0;u<16;u++) assertEquals(16,bank.height(15,u));
        for (int h=n.snow().ground()+1;h<=n.waterLevel();h++)
            assertEquals(Blocks.WATER,t.block(x+1,h,z));
    }

    @Test void screeAndCliffUseRealSubcolumnsWithoutChangingDeepRock() {
        int x = 64;
        for (int z : new int[]{-751,-748}) {
            int y = t.surfaceHeight(x,z);
            var c = t.cell(x,y,z);
            assertFalse(c.flat());
            boolean undercut = false, slope = false;
            for (int u=0;u<16;u+=4) for (int v=0;v<16;v+=4) {
                int h = c.height(u,v);
                assertTrue(h >= 8 && h <= 16);
                assertEquals(y*16+h,t.surfaceUnits(x,z,u,v));
                if (c.material(u,0,v) == 0) undercut = true;
                if (h != c.height(0,0)) slope = true;
            }
            if (t.fields(x,z).shape().cliff()) assertTrue(undercut);
            else assertTrue(slope);
            var legacy = Terrain.evolved(t.seed,t.years,t.settings.season());
            for (int h=y-3;h>=Terrain.MIN_Y;h--)
                assertEquals(legacy.block(x,h,z),t.block(x,h,z));
        }
    }
}
