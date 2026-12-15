package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.AlpineSettings;
import dev.jayms.net.Terrain;
import java.util.*;
import org.junit.jupiter.api.Test;

class TerrainSkirtTest {
    @Test void v5AlwaysUsesTheCompleteMesh() {
        var terrain = Terrain.evolved(748291,8,AlpineSettings.Season.WINTER);
        var mesh = new DistantTerrainMesher(terrain,List.of()).prepare(new Tile(32,-480,32));
        int count = mesh.data().indices().length;
        assertEquals(count,mesh.ranges().base());
        assertEquals(count,mesh.ranges().border());
        assertEquals(count,mesh.ranges().all());
    }

    @Test void maskAndFadesControlOnlyTheSkirtExtensions() {
        var terrain = Terrain.detailed(748291,8,AlpineSettings.Season.WINTER);
        var tile = new Tile(32,-480,32);
        var mesh = new DistantTerrainMesher(terrain,List.of()).prepare(tile);
        var ranges = mesh.ranges();
        assertTrue(ranges.base() < ranges.border());
        assertTrue(ranges.border() < ranges.all());
        assertEquals(ranges.all(),mesh.data().indices().length);
        var tiles = new HashSet<>(List.of(tile,new Tile(0,-480,32),new Tile(64,-480,32),
                new Tile(32,-448,32),new Tile(32,-512,32)));
        int[] rows = new int[16];
        // Tile covers columns 1,2 and rows 1,2 in this mask.
        assertEquals(ranges.base(),DistantTerrainRenderer.visibleIndices(tile,ranges,rows,1,-31,tiles,Set.of()));
        var parent = new Tile(0,-512,64);
        assertEquals(ranges.border(),DistantTerrainRenderer.visibleIndices(tile,ranges,rows,1,-31,tiles,Set.of(parent)));
        rows[1] = 1;
        assertEquals(ranges.border(),DistantTerrainRenderer.visibleIndices(tile,ranges,rows,1,-31,tiles,Set.of()));
        rows[1] = 2;
        assertEquals(ranges.all(),DistantTerrainRenderer.visibleIndices(tile,ranges,rows,1,-31,tiles,Set.of()));
        rows[1] = rows[2] = 6;
        assertEquals(0,DistantTerrainRenderer.visibleIndices(tile,ranges,rows,1,-31,tiles,Set.of()));
        // Moving the mask one column makes part of the tile visible again.
        assertEquals(ranges.all(),DistantTerrainRenderer.visibleIndices(tile,ranges,rows,2,-31,tiles,Set.of()));
        assertEquals(ranges.base(),DistantTerrainRenderer.visibleIndices(tile,ranges,rows,-200,111,tiles,Set.of()));
        tiles.remove(new Tile(0,-480,32));
        assertEquals(ranges.border(),DistantTerrainRenderer.visibleIndices(tile,ranges,rows,-200,111,tiles,Set.of()));
    }
}
