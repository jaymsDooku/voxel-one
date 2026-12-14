package dev.jayms.net;

import static dev.jayms.net.AlpineDrainage.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class AlpineDrainageTest {
    @Test void connectedChannelsAndFallingWater() {
        for (long seed : new long[]{748291, -819}) {
            Terrain terrain = new Terrain(seed,4);
            var drainage = new AlpineDrainage(new AlpineLandscape(new Geography(seed), terrain.settings));
            int widened = 0, falls = 0, joins = 0, deposits = 0, cuts = 0, seams = 0, outlets = 0;
            for (int x = -640; x <= 384; x += STEP)
                for (int z = -320; z <= 280; z += STEP) {
                    var a = drainage.cell(x,z);
                    if (drainage.flow(a) < THRESHOLD || a.drop == 0) continue;
                    var b = drainage.cell(a.tx,a.tz);
                    assertTrue(a.height > b.height);
                    assertTrue(drainage.flow(b) >= THRESHOLD);
                    if (b.height <= Geography.SEA_LEVEL) outlets++;
                    if (Math.floorDiv(x,16) != Math.floorDiv(a.tx,16)
                            || Math.floorDiv(z,16) != Math.floorDiv(a.tz,16)) seams++;
                    int dx = (a.tx-x)/STEP, dz = (a.tz-z)/STEP;
                    int previousBed = Terrain.MIN_Y, previousTop = Terrain.MAX_Y;
                    for (int i = 0; i <= STEP; i++) {
                        int u = x + i*dx, v = z + i*dz;
                        var f = terrain.fields(u,v);
                        var w = f.water();
                        assertTrue(w.flow() >= THRESHOLD && w.level() <= previousTop);
                        assertTrue(w.level() > previousBed);
                        assertEquals(w.bed(), f.height());
                        assertEquals(w.level(), terrain.surfaceHeight(u,v));
                        for (int y = w.bed()+1; y <= w.level(); y++)
                            assertEquals(Blocks.WATER, terrain.block(u,y,v));
                        if (i == 0 && w.incision() >= 1) {
                            assertTrue(w.bed() < a.height - 2);
                            cuts++;
                        }
                        if (i == STEP && w.deposit() >= .5) {
                            assertTrue(drainage.incision(a) > 0);
                            assertEquals(Blocks.SAND, terrain.block(u,w.bed(),v));
                            deposits++;
                        }
                        if (w.waterfall()) {
                            assertTrue(w.level() - w.bed() > 5);
                            assertTrue(terrain.fields(u+dx,v+dz).waterLevel() <= w.level()-5);
                            falls++;
                        }
                        if (i > 0 && i < STEP && w.level() > Geography.SEA_LEVEL)
                            for (int side : new int[]{-1,1}) {
                                if (terrain.fields(u+side*dz,v+side*dx).water().flow() > 0) {
                                    widened++;
                                    int mx = u+side*dz, mz = v+side*dx;
                                    var edge = terrain.fields(mx,mz);
                                    var next = terrain.fields(mx+dx,mz+dz);
                                    if (next.water().flow() > 0)
                                        assertTrue(Math.min(edge.waterLevel(), next.waterLevel())
                                                > Math.max(edge.height(), next.height()));
                                    continue;
                                }
                                assertTrue(terrain.surfaceHeight(u+side*dz,v+side*dx) >= w.level());
                            }
                        previousBed = w.bed();
                        previousTop = w.level();
                    }
                    int tributaries = 0;
                    for (int offset : new int[]{STEP,-STEP}) {
                        if (drainage.cell(a.tx+offset,a.tz).drainsTo(a.tx,a.tz)) tributaries++;
                        if (drainage.cell(a.tx,a.tz+offset).drainsTo(a.tx,a.tz)) tributaries++;
                    }
                    if (tributaries > 1) joins++;
                }
            assertTrue(widened > 0 && falls > 0 && joins > 0 && cuts > 0 && deposits > 0 && seams > 0 && outlets > 0,
                    falls + "/" + joins + "/" + cuts + "/" + deposits + "/" + seams + "/" + outlets);
        }
    }

    @Test void thermalBalanceAndOrderIndependence() {
        assertEquals(0, transfer(1));
        assertTrue(transfer(6) > 0);
        assertEquals(-transfer(6), transfer(-6));
        Terrain terrain = new Terrain(-819,4);
        var fields = new Geography.Fields[512];
        int loss = 0, gain = 0;
        for (int i = 0; i < fields.length; i++) {
            fields[i] = terrain.fields(i-512,-480);
            if (fields[i].water().thermal() < 0) loss++;
            if (fields[i].water().thermal() > 0) gain++;
        }
        terrain.clearCaches();
        for (int i = fields.length-1; i >= 0; i--)
            assertEquals(fields[i], terrain.fields(i-512,-480));
        assertTrue(loss > 0 && gain > 0);
    }
}
