package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.AlpineScenery.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AlpineSceneryTest {
    @Test void densitySubsetsKeepAnchorsAndNeverChangeTheOctree() {
        var t = Terrain.detailed(748291,8,AlpineSettings.Season.SUMMER);
        int[] counts = new int[3];
        Set<Long> ids = new HashSet<>();
        for (int[] site : new int[][]{{-224,-672},{-224,-272},{144,-160},{-192,-304}}) {
            var p = ChunkPos.fromBlock(site[0],t.surfaceHeight(site[0],site[1]),site[1]);
            Chunk c = ChunkGenerator.generate(p,t);
            var original = c.snapshot().leaves();
            var patches = new HashSet<Integer>();
            for (var i : c.scenery()) {
                assertTrue(ids.add(i.id()));
                patches.add(Math.floorMod(i.x(),16)+16*Math.floorMod(i.z(),16));
                assertEquals(t.surfaceUnits(i.x(),i.z(),i.sx(),i.sz()),i.y()*16+i.sy());
                boolean selected = false;
                for (var density : Density.values()) {
                    boolean show = i.visible(density,0);
                    if (show) counts[density.ordinal()]++;
                    if (selected) assertTrue(show);
                    selected = show;
                    assertFalse(i.visible(density,48*48));
                }
            }
            System.out.printf("%s candidates %d patches %d%n",p,c.scenery().size(),patches.size());
            assertEquals(original,c.snapshot().leaves());
            t.clearCaches();
            assertEquals(c.scenery(),ChunkGenerator.generate(p,t).scenery());
            if (!c.scenery().isEmpty()) {
                var i = c.scenery().get(0);
                c.apply(new Protocol.Edit(i.x(),i.y(),i.z(),Blocks.ASPHALT));
                assertFalse(c.scenery().contains(i));
            }
        }
        assertTrue(counts[0] > 0 && counts[0] < counts[1] && counts[1] < counts[2]);
    }

    @Test void instanceFootprintsFitOneHeightSample() {
        for (var species : Species.values()) {
            var data = SceneryRenderer.template(species);
            assertTrue(data.indices().length > 0);
            float min = 1;
            for (int i=0;i<data.vertices().length;i+=9) {
                assertTrue(Math.abs(data.vertices()[i]) <= .125f);
                assertTrue(Math.abs(data.vertices()[i+2]) <= .125f);
                min = Math.min(min,data.vertices()[i+1]);
            }
            assertEquals(0f,min);
        }
    }
}
