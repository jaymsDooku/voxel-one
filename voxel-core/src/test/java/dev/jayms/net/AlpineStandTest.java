package dev.jayms.net;

import static dev.jayms.net.AlpineStand.Species.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

class AlpineStandTest {
    @Test void contrastingNichesAndSuccession() {
        var world = new Terrain(748291,5);
        var g = new Geography(748291);
        var species = EnumSet.noneOf(AlpineStand.Species.class);
        double max = 0, min = 1;
        for (int x = -1200; x < 1200; x+=19)
            for (int z = -1200; z < 0; z+=21) {
                var f = world.fields(x,z);
                var stand = f.stand();
                species.add(stand.species());
                if (stand.species() == NONE) continue;
                var first = AlpineStand.develop(g,x,z,f,0);
                assertEquals(BIRCH, first.species());
                assertTrue(stand.cover() > first.cover());
                if (stand.species() == FIR) assertTrue(f.moisture() > .6);
                if (stand.species() == PINE)
                    assertTrue(f.height() > f.ecology().treeline()-35 || f.moisture() < .52);
                if (f.moisture() > .58 && f.shape().slope() < .3 && f.height() < 50) {
                    min = Math.min(min,stand.density());
                    max = Math.max(max,stand.density());
                }
            }
        assertEquals(EnumSet.allOf(AlpineStand.Species.class),species);
        assertTrue(min < .1 && max > .5);
    }

    @Test void actualEvergreenCrowns() {
        Terrain t = new Terrain(748291,5);
        int pines = 0;
        for (int x = -160; x < 160; x++)
            for (int z = -100; z < 24; z++) {
                var f = t.fields(x,z);
                if (f.stand().species() != PINE || t.block(x,f.height()+1,z) != Blocks.WOOD) continue;
                pines++;
                int top = f.height()+f.stand().height();
                assertEquals(Blocks.PINE_NEEDLES,t.block(x,top,z));
                assertEquals(Blocks.AIR,f.stand().voxel(1,f.stand().height(),0));
                assertEquals(Blocks.PINE_NEEDLES,f.stand().voxel(1,f.stand().height()-1,0));
            }
        assertTrue(pines > 0);
    }
}
