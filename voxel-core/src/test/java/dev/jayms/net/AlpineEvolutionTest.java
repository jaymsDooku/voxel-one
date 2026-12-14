package dev.jayms.net;

import static dev.jayms.net.AlpineSettings.Season.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class AlpineEvolutionTest {
    @Test void snapshotIdentityAndBounds() {
        var t = new Terrain(748291,5);
        var copy = Terrain.evolved(748291,8,t.settings.season());
        assertEquals(t.fields(-33,-712),copy.fields(-33,-712));
        assertEquals(255,Terrain.maxY(Terrain.snapshotVersion(16,AUTUMN)));
        assertThrows(IllegalArgumentException.class, () -> Terrain.evolved(0,17,WINTER));
        assertThrows(IllegalArgumentException.class, () -> new Terrain(0,568));
    }

    private static double iceImports(Terrain t, int x, int z) {
        int[] dx = {1,0,-1,0}, dz = {0,1,0,-1};
        double sum = 0;
        for (int d = 0; d < 4; d++) {
            int u = x+dx[d], v = z+dz[d], tx = u, tz = v;
            var source = t.fields(u,v).snow();
            int low = source.ground();
            if (source.iceOut() == 0) continue;
            for (int j = 0; j < 4; j++) {
                var n = t.fields(u+dx[j],v+dz[j]);
                int h = n.snow().ground();
                if (h >= 60 && h < low && n.waterLevel() < h && !n.settlement()) {
                    tx = u+dx[j];
                    tz = v+dz[j];
                    low = h;
                }
            }
            if (tx == x && tz == z) sum += source.iceOut();
        }
        return sum;
    }

    @Test void freeSurfaceDoesNotFormIsolatedIcePillars() {
        for (int year : new int[]{8,16}) {
            Terrain w = Terrain.evolved(748291,year,WINTER);
            int spikes = 0;
            for (int x = -95; x < 95; x++)
                for (int z = -860; z < -690; z++) {
                    int neighbor = Math.max(Math.max(w.surfaceHeight(x+1,z),w.surfaceHeight(x-1,z)),
                            Math.max(w.surfaceHeight(x,z+1),w.surfaceHeight(x,z-1)));
                    if (w.surfaceHeight(x,z) - neighbor >= 6) spikes++;
                }
            assertTrue(spikes < 15, "isolated peaks " + spikes);
        }
    }

    @Test void snowAndIceAccounting() {
        Terrain winter = Terrain.evolved(748291,8,WINTER);
        Terrain summer = Terrain.evolved(748291,8,SUMMER);
        Terrain young = Terrain.evolved(748291,0,WINTER);
        int ice = 0, firn = 0, melt = 0, deep = 0, export = 0, arrivals = 0;
        for (int x = -32; x < 32; x++)
            for (int z = -810; z < -720; z++) {
                var w = winter.fields(x,z);
                var p = w.snow();
                assertEquals(p.snowfall()+p.windIn()-p.windOut()+p.iceIn()-p.iceOut()+p.creepIn()-p.creepOut()-p.melt(),
                        p.snow()+p.firn()+p.ice(),1e-9);
                assertEquals(p.windOut(),winter.fields(x+1,z).snow().windIn(),1e-9);
                assertEquals(iceImports(winter,x,z),p.iceIn(),1e-9);
                assertTrue(p.ice() <= 16);
                assertEquals(p.ground()+p.depth(),w.height());
                assertTrue(w.height() <= 255);
                assertEquals(0,young.fields(x,z).snow().ice());
                if (summer.fields(x,z).snow().melt() > p.melt()) melt++;
                if (p.iceOut() > 0) export++;
                if (p.iceIn() > 0 && p.iceLayers() > 0) arrivals++;
                if (p.firnLayers() > 0) firn++;
                if (p.freshLayers() > 1) deep++;
                if (p.iceLayers() > 0) ice++;
                for (int y = p.ground()+1; y <= w.height(); y++)
                    assertEquals(p.block(y),winter.block(x,y,z));
            }
        assertTrue(ice > 0 && firn > 0 && melt > 0 && deep > 0 && export > 0 && arrivals > 0,
                ice+"/"+firn+"/"+melt+"/"+deep+"/"+export+"/"+arrivals);
        var sample = winter.fields(-1,-768);
        winter.clearCaches();
        assertEquals(sample,winter.fields(-1,-768));
    }
}
