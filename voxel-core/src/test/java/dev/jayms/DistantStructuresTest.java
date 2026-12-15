package dev.jayms;

import dev.jayms.DistantStructures.Box;
import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.*;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.render.MaterialTextures;
import java.util.*;
import org.junit.jupiter.api.Test;
import static dev.jayms.net.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class DistantStructuresTest {
    private static final Tile TILE = new Tile(-32,-32,32);

    private static Terrain flat(int version) {
        var terrain = new Terrain(748291,version);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x, int z) { return true; }
            public int grade() { return 12; }
            public int surface(int x, int z) { return GRASS; }
        });
        return terrain;
    }

    private static float[][] heights() {
        var heights = new float[18][18];
        for (var row : heights) Arrays.fill(row,13);
        return heights;
    }

    private static DistantStructures index(Collection<Edit> edits) {
        var result = new DistantStructures();
        edits.forEach(result::index);
        return result;
    }

    @Test void roadCrossingNegativeBoundaryKeepsFootprintAndTexturedBaseRange() {
        for (int version : new int[]{3,6}) {
            var terrain = flat(version);
            var road = new ArrayList<Edit>();
            for (int x = -6; x < 3; x++) road.add(new Edit(x,12,-2,ROAD_LINE_X));
            var index = index(road);
            var h = heights();
            assertEquals(List.of(new Box(26,12,30,6,1,1,ROAD_LINE_X)),index.build(terrain,TILE,h));
            assertTrue(h[14][16] < 13);
            assertEquals(List.of(new Box(0,12,30,3,1,1,ROAD_LINE_X)),
                    index.build(terrain,new Tile(0,-32,32),heights()));
            var prepared = new DistantTerrainMesher(terrain,road).prepare(TILE);
            var data = prepared.data();
            assertEquals(data.vertices().length/3,data.surface().length);
            int count = 0;
            for (int i = 0; i < prepared.ranges().base(); i += 6)
                if (data.surface()[3*data.indices()[i]+2] == MaterialTextures.layer(ASPHALT)) count++;
            assertEquals(6,count);
        }
    }

    @Test void elevatedDeckSupportsRoofAndTallTowerStaySeparate() {
        var edits = new ArrayList<Edit>();
        for (int x = -8; x < 0; x++) edits.add(new Edit(x,24,-3,ASPHALT));
        for (int y = 13; y < 24; y++) edits.add(new Edit(-8,y,-3,STONE));
        for (int y = 13; y < 90; y++) edits.add(new Edit(-1,y,-1,BRICKS));
        edits.add(new Edit(-1,92,-1,GLASS));
        for (int version : new int[]{3,6}) {
            var h = heights();
            var boxes = index(edits).build(flat(version),TILE,h);
            assertEquals(4,boxes.size());
            assertTrue(boxes.contains(new Box(24,24,29,8,1,1,ASPHALT)));
            assertTrue(boxes.contains(new Box(24,13,29,1,11,1,STONE)));
            assertTrue(boxes.contains(new Box(31,13,31,1,77,1,BRICKS)));
            assertTrue(boxes.contains(new Box(31,92,31,1,1,1,GLASS)));
            assertEquals(13,h[14][15]);
        }
    }

    @Test void cutsAndDemolitionRespectHistoryAndInvalidateEveryAncestorOnUndo() {
        var terrain = flat(6);
        var road = new Edit(-1,10,-1,ASPHALT);
        var history = new WorldVoxels.History();
        for (int y = 12; y > 10; y--) WorldVoxels.remember(history,new Edit(-1,y,-1,AIR));
        WorldVoxels.remember(history,road);
        var h = heights();
        assertEquals(List.of(new Box(31,10,31,1,1,1,ASPHALT)),index(history.values()).build(terrain,TILE,h));
        assertTrue(h[16][16] < 11);
        WorldVoxels.remember(history,road.withType(AIR));
        h = heights();
        assertTrue(index(history.values()).build(terrain,TILE,h).isEmpty());
        assertEquals(10,h[16][16]);
        var changed = DistantTerrainMesher.changedTiles(terrain,Map.of(),history);
        assertEquals(changed,DistantTerrainMesher.changedTiles(terrain,history,Map.of()));
        for (int size = 16; size <= 1024; size *= 2) assertTrue(changed.contains(new Tile(-size,-size,size)));
        assertTrue(DistantTerrainMesher.changedTiles(terrain,history,history).isEmpty());
    }

    @Test void fractionalPiecePreservesPositionAndAirRemoval() {
        for (int version : new int[]{3,6}) {
            var edit = new Edit(-2,20,-1,piece(BRICKS,1),1,1,0,1);
            var terrain = flat(version);
            assertEquals(List.of(new Box(30.5f,20,31.5f,.5f,.5f,.5f,BRICKS)),
                    index(List.of(edit)).build(terrain,TILE,heights()));
            assertTrue(index(List.of(edit,edit.withType(AIR))).build(terrain,TILE,heights()).isEmpty());
        }
    }

    @Test void floatingHalfBrickSurvivesRefinementAndDisappearsAfterRemoval() {
        var edit = new Edit(-2,20,-1,piece(BRICKS,1),1,1,0,1);
        for (int version : new int[]{3,6}) {
            var terrain = flat(version);
            for (var tile : List.of(TILE,new Tile(-16,-16,16))) {
                var placed = new DistantTerrainMesher(terrain,List.of(edit)).build(tile);
                var removed = new DistantTerrainMesher(terrain,List.of(edit.withType(AIR))).build(tile);
                var empty = new DistantTerrainMesher(terrain,List.of()).build(tile);
                assertArrayEquals(empty.indices(),removed.indices());
                assertArrayEquals(empty.vertices(),removed.vertices(),1e-6f);
                var corners = new HashSet<List<Float>>();
                float[] vertices = placed.vertices();
                for (int i = 0; i < vertices.length; i += 9) {
                    if (vertices[i+1] <= 13) continue;
                    float x = vertices[i]+tile.x(), y = vertices[i+1], z = vertices[i+2]+tile.z();
                    assertTrue(x >= -1.5f && x <= -1 && y >= 20 && y <= 20.5f && z >= -.5f && z <= 0);
                    corners.add(List.of(x,y,z));
                }
                for (float x : new float[]{-1.5f,-1})
                    for (float y : new float[]{20,20.5f})
                        for (float z : new float[]{-.5f,0})
                            assertTrue(corners.contains(List.of(x,y,z)), "version "+version+" step "+tile.step());
            }
        }
    }

    @Test void adjacentV6TileSealsCutWithoutDuplicatingRoad() {
        var terrain = flat(6);
        var edits = List.of(new Edit(-1,12,-2,AIR),new Edit(-1,11,-2,ASPHALT));
        var neighbor = new Tile(0,-32,32);
        var h = heights();
        assertTrue(index(edits).build(terrain,neighbor,h).isEmpty());
        assertTrue(h[0][16] < 12);
        var mesh = new DistantTerrainMesher(terrain,edits).prepare(neighbor);
        assertEquals(6*257,mesh.ranges().base());
        var edit = new Edit(-8,12,-2,AIR);
        var changed = DistantTerrainMesher.changedTiles(terrain,Map.of(edit.key(),edit),Map.of());
        assertTrue(changed.contains(new Tile(0,-128,128)));
    }

    @Test void denseCheckerboardIsBoundedAndDeterministic() {
        var edits = new ArrayList<Edit>();
        for (int x = -32; x < 0; x++) for (int z = -32; z < 0; z++)
            edits.add(new Edit(x,24,z,(x+z)%2 == 0 ? WOOD : BRICKS));
        var terrain = flat(3);
        var result = index(edits).build(terrain,TILE,heights());
        assertEquals(DistantStructures.MAX_BOXES,result.size());
        Collections.reverse(edits);
        assertEquals(result,index(edits).build(terrain,TILE,heights()));
    }
}
