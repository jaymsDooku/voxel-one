package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;
import java.util.*;
import org.junit.jupiter.api.Test;

class DistantCasterTest {
    @Test void cutUsesResidentSiblingsWithoutOverlappingParents() {
        var plan = new DistantTerrainPlan(-16, 16, .01f, 900, true, 0);
        var root = plan.roots().stream().filter(n -> !n.children().isEmpty()).findFirst().orElseThrow();
        var ready = new HashSet<Tile>();
        ready.add(root.tile());
        for (var child : root.children()) {
            assertEquals(List.of(root.tile()), plan.shadowCut(ready));
            ready.add(child.tile());
        }
        assertEquals(4, plan.shadowCut(ready).size());
        var all = plan.shadowCut(new HashSet<>(plan.tiles()));
        assertTrue(all.size() <= 475);
        assertTrue(all.stream().allMatch(tile -> tile.step() >= 8));
        assertEquals(plan.roots().size() * 1024L * 1024,
                all.stream().mapToLong(t -> (long) t.size() * t.size()).sum());
    }

    @Test void opaquePrefixSkipsTransparentColumnsAndSkirtsOnBothGenerators() {
        for (int version : new int[]{3,6}) {
            Terrain terrain = new Terrain(1234, version);
            terrain.stressGrid(new Terrain.SurfaceOverlay() {
                public boolean contains(int x, int z) { return true; }
                public int grade() { return 12; }
                public int surface(int x, int z) {
                    if (x < 32) return Blocks.WATER;
                    if (x < 64) return Blocks.GLASS;
                    return Blocks.STONE;
                }
            });
            var prepared = new DistantTerrainMesher(terrain,List.of()).prepare(new Tile(0,0,128));
            int[] indices = prepared.data().indices();
            float[] vertices = prepared.data().vertices();
            assertEquals(8 * 16 * 6, prepared.ranges().casters());
            for (int i = 0; i < prepared.ranges().casters(); i++) {
                int offset = indices[i] * 9;
                assertTrue(vertices[offset] >= 64);
                assertEquals(1, vertices[offset+4]);
            }
            // One unique face per six indices even after moving non-casters back.
            Set<Integer> faces = new HashSet<>();
            for (int i = 0; i < indices.length; i += 6) assertTrue(faces.add(indices[i]));
            assertEquals(vertices.length / 36, faces.size());
        }
    }
}
