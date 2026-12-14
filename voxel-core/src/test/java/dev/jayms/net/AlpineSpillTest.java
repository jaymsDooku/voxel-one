package dev.jayms.net;

import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;
import static dev.jayms.net.AlpineDrainage.*;
import static dev.jayms.net.AlpineSpill.SIZE;
import org.junit.jupiter.api.Test;

class AlpineSpillTest {
    @Test void flatFloorReachesLowestSaddle() {
        double[] tile = new double[SIZE*SIZE];
        Arrays.fill(tile,10);
        for (int i = 1; i < SIZE-1; i++)
            Arrays.fill(tile,i*SIZE+1,i*SIZE+SIZE-1,3);
        tile[SIZE/2] = 6;
        AlpineSpill.fill(tile);
        int p = (SIZE/2)*SIZE + SIZE/2;
        assertEquals(6,tile[p],1e-10);
        for (int i = 0; i < SIZE/2; i++) {
            assertTrue(tile[p-SIZE] < tile[p]);
            p -= SIZE;
        }
        assertEquals(6,tile[p]);
    }

    @Test void curvedConnectedChannelsAndTransport() {
        long seed = 748291;
        var land = new AlpineLandscape(new Geography(seed),AlpineSettings.forSeed(seed),8);
        var d = land.drainage;
        Terrain mature = new Terrain(seed,5);
        Terrain start = Terrain.evolved(seed,0,mature.settings.season());
        int changed = 0, moved = 0, deposition = 0, overflow = 0, bends = 0;
        for (int x = -480; x < 480; x += STEP)
            for (int z = -480; z < 192; z += STEP) {
                Cell a = d.cell(x,z);
                if (d.flow(a) < THRESHOLD || a.drop == 0) continue;
                Cell b = d.cell(a.tx,a.tz);
                assertTrue(a.height > b.height);
                if (a.height > land.relief(x,z)+1) overflow++;
                for (int year = 1; year <= 8; year++) {
                    var old = d.load(a,year-1);
                    var load = d.load(a,year);
                    assertEquals(load.incoming() + load.cut()-old.cut(),
                            load.carried()+load.fill()-old.fill(),1e-9);
                    if (load.fill() > old.fill()) deposition++;
                    if (load.incoming() > 0 && load.carried() > 0 && year < 8) {
                        assertTrue(d.load(b,year+1).incoming() + 1e-9 >= load.carried());
                        moved++;
                    }
                }
                if (mature.fields(x,z).water().bed() != start.fields(x,z).water().bed()) changed++;
                int dx = (a.tx-x)/STEP, dz = (a.tz-z)/STEP;
                int side = land.bend(Math.min(a.tx,x),Math.min(a.tz,z));
                var previous = mature.fields(x,z);
                for (int step=1; step<=STEP; step++) {
                    int distance = Math.min(step,STEP-step);
                    int offset = Integer.signum(side) * Math.min(Math.abs(side),distance-1);
                    if (distance < 2) offset = 0;
                    int u = x + step*dx + Math.abs(dz)*offset;
                    int v = z + step*dz + Math.abs(dx)*offset;
                    var f = mature.fields(u,v);
                    assertTrue(f.water().flow() >= THRESHOLD);
                    assertTrue(f.waterLevel() <= previous.waterLevel());
                    assertTrue(previous.height() < f.waterLevel());
                    if (step == 2 || step == STEP-2)
                        assertEquals(f.waterLevel(),mature.fields(x+step*dx,z+step*dz).waterLevel());
                    if (step == STEP/2 && mature.fields(x+step*dx,z+step*dz).water().flow() == 0)
                        bends++;
                    previous = f;
                }
            }
        assertTrue(changed > 0 && moved > 0 && deposition > 0 && overflow > 0 && bends > 0,
                changed+"/"+moved+"/"+deposition+"/"+overflow+"/"+bends);
    }
}
