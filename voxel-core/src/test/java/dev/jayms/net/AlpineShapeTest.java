package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

class AlpineShapeTest {
    @Test void derivatives() {
        for (int r : new int[]{2,10}) {
            var g = AlpineLandscape.gradient(20,20-3*r,20+3*r,20-4*r,20+4*r,r);
            assertEquals(5, g.slope());
            assertEquals(0, g.curvature());
        }
        assertTrue(AlpineLandscape.gradient(4,2,2,1,1,2).curvature() < 0);
        assertTrue(AlpineLandscape.gradient(0,2,2,1,1,2).curvature() > 0);
        assertTrue(AlpineLandscape.scarp(37,.8) - AlpineLandscape.scarp(35,.8) > 2);
    }

    @Test void classifiedSurfaceBlocks() {
        Terrain t = new Terrain(748291,4);
        var landscape = new AlpineLandscape(new Geography(748291), t.settings);
        var forms = EnumSet.noneOf(Geography.Landform.class);
        int cliffs = 0, stones = 0, sand = 0;
        for (int x = -1800; x < 1800; x += 31)
            for (int z = -2600; z < 0; z += 23) {
                var f = t.fields(x,z);
                var shape = f.shape();
                forms.add(shape.landform());
                if (f.water().flow() > 0) continue;
                int top = t.block(x,f.height(),z);
                if (shape.cliff()) {
                    assertTrue(f.geology() > .42);
                    assertEquals(Blocks.STONE, top);
                    cliffs++;
                }
                if (shape.scree()) {
                    assertTrue(landscape.rockSource(x,z,shape.dx(),shape.dz()));
                    assertEquals(0, f.ecology().treeChance());
                    assertEquals(Geography.Landform.HOLLOW, shape.landform());
                    if (top == Blocks.SAND) sand++;
                    if (top == Blocks.STONE) stones++;
                }
            }
        assertEquals(3, forms.size());
        assertTrue(cliffs > 10 && stones > 10 && sand > 10, cliffs + "/" + stones + "/" + sand);
    }
}
