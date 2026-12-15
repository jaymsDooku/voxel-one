package dev.jayms;

import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.DistantTerrainMesher.Prepared;
import dev.jayms.net.*;
import dev.jayms.net.Protocol.Edit;
import java.util.*;
import org.junit.jupiter.api.Test;
import static dev.jayms.net.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

class DistantVolumeTest {
    private static Terrain flat(int version) {
        var terrain = new Terrain(748291,version);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x, int z) { return true; }
            public int grade() { return 12; }
            public int surface(int x, int z) { return GRASS; }
        });
        return terrain;
    }

    @Test void reductionsIncludeYAndSelectDifferentMixedSurfaces() {
        for (int k=0;k<8;k++) {
            var input = new VoxelBrick.Input(null);
            int leaf = VoxelBrick.index((k&1)*4,(k&2)*2,(k&4));
            input.set(leaf,WOOD,true);
            var brick = new VoxelBrick(input,null);
            assertEquals(1<<k,brick.root().mask());
            assertEquals(WOOD,brick.select(8).get((k&1)*4,(k&2)*2,k&4));
        }
        for (int step : new int[]{1,2,4,8}) {
            var input = new VoxelBrick.Input(null);
            for (int x=0;x<8;x++) for (int y=0;y<8;y++) for (int z=0;z<8;z++)
                if (y<5) input.material[VoxelBrick.index(x,y,z)] = y==4 ? GRASS : STONE;
            var counts = new int[5];
            var cut=new VoxelBrick(input,null).select(step);
            cut.count(counts);
            assertTrue(counts[Integer.numberOfTrailingZeros(step)]>0);
            assertEquals(switch(step) { case 1->5; case 2->6; case 4->4; default->8; } *64,
                    java.util.stream.IntStream.range(0,512).filter(i->cut.get(i&7,i>>3&7,i>>6)!=AIR).count());
        }
    }

    // Axis-aligned ray through the actual indexed quads, in tile coordinates.
    // Include skirts and all non-caster faces. Report signed normal separately.
    private static List<Float> hits(Prepared mesh, Face normal, double u,double v) {
        return hits(mesh,normal,u,v,mesh.ranges().all());
    }

    private static List<Float> hits(Prepared mesh, Face normal, double u,double v,int count) {
        var hits = new ArrayList<Float>();
        float[] p = mesh.data().vertices();
        int[] indices = mesh.data().indices();
        int axis = normal.dx()!=0 ? 0 : normal.dy()!=0 ? 1 : 2;
        for (int i=0;i<count;i+=6) {
            int a=indices[i]*9, b=indices[i+2]*9;
            if (p[a+3]!=normal.dx() || p[a+4]!=normal.dy() || p[a+5]!=normal.dz()) continue;
            int j=(axis+1)%3, k=(axis+2)%3;
            if (u>Math.min(p[a+j],p[b+j]) && u<Math.max(p[a+j],p[b+j]) &&
                    v>Math.min(p[a+k],p[b+k]) && v<Math.max(p[a+k],p[b+k])) hits.add(p[a+axis]);
        }
        Collections.sort(hits);
        return hits;
    }

    @Test void authoredArchAndFloatingLayersPreserveClearanceAndCasterPrefix() {
        var edits = new ArrayList<Edit>();
        for (int x=1;x<=10;x++) {
            edits.add(new Edit(x,23,2,BRICKS));
            edits.add(new Edit(x,25,2,GLASS));
            if (x==1 || x==10) for (int y=13;y<23;y++) edits.add(new Edit(x,y,2,STONE));
        }
        for (int version : new int[]{3,6}) for (int size : new int[]{16,32,64,128}) {
            var mesh = new DistantTerrainMesher(flat(version),edits).prepare(new Tile(0,0,size));
            assertTrue(mesh.ranges().volume().descended()>0);
            assertEquals(List.of(23f,25f),hits(mesh,Face.BOTTOM,2.5,5.5));
            assertEquals(List.of(13f,24f,26f),hits(mesh,Face.TOP,2.5,5.5));
            assertEquals(List.of(2f,11f),hits(mesh,Face.RIGHT,17.5,2.5));
            assertEquals(List.of(1f,10f),hits(mesh,Face.LEFT,17.5,2.5));
            assertEquals(List.of(11f),hits(mesh,Face.RIGHT,23.5,2.5));
            if (size==128) {
                boolean deck = false;
                for (int i=0;i<mesh.ranges().casters();i++) {
                    int a = mesh.data().indices()[i]*9;
                    float y = mesh.data().vertices()[a+1];
                    assertTrue(y<=24);
                    deck |= y==24;
                }
                assertTrue(deck);
            }
        }
    }

    @Test void shaftReachesGeneratedCaveUnderAnIntactCeiling() {
        for (int version : new int[]{3,6}) {
            var terrain = new Terrain(748291,version);
            assertEquals(AIR,terrain.block(4,20,0));
            assertNotEquals(AIR,terrain.block(4,21,0));
            var edits = new ArrayList<Edit>();
            for (int x=2;x<=3;x++) for (int z=0;z<=1;z++) for (int y=21;y<=26;y++)
                edits.add(new Edit(x,y,z,AIR));
            for (int size : new int[]{16,32,64,128}) {
                var mesh = new DistantTerrainMesher(terrain,edits).prepare(new Tile(0,0,size));
                assertTrue(mesh.ranges().volume().bricks()>=2);
                assertTrue(hits(mesh,Face.BOTTOM,.5,4.5).contains(21f));
                assertFalse(hits(mesh,Face.TOP,.5,2.5).stream().anyMatch(y->y>=20 && y<=27));
                assertTrue(hits(mesh,Face.RIGHT,23.5,.5).contains(2f));
                assertTrue(hits(mesh,Face.LEFT,23.5,.5).contains(4f));
            }
        }
    }

    @Test void uneditedCaveExposedByCliffIsDiscoveredFromHalo() {
        for (int version : new int[]{3,6}) {
            var terrain = new Terrain(748291,version);
            // Reveal a generated cave wall by lowering the adjacent terrain.
            terrain.stressGrid(new Terrain.SurfaceOverlay() {
                public boolean contains(int x, int z) { return x>=4; }
                public int grade() { return 17; }
                public int surface(int x, int z) { return GRASS; }
            });
            var mesh = new DistantTerrainMesher(terrain,List.of()).prepare(new Tile(0,0,16));
            assertTrue(mesh.ranges().volume().bricks()>0);
            assertTrue(hits(mesh,Face.BOTTOM,.5,3.5).contains(21f));
            assertFalse(hits(mesh,Face.RIGHT,20.5,.5).contains(4f));
            assertTrue(hits(mesh,Face.RIGHT,21.5,.5).contains(4f));
        }
    }

    @Test void selectedLegacyTilesContributeToF3WithoutCasterChanges() {
        var source = new DistantTerrainMesher(flat(3),List.of(new Edit(2,20,3,WOOD)));
        try (var renderer = new DistantTerrainRenderer(748291,3)) {
            for (int size : new int[]{16,32,64}) {
                var tile = new Tile(0,0,size);
                var mesh = source.prepare(tile);
                renderer.recordRanges(tile,mesh.ranges());
                var stats = renderer.stats(List.of(tile));
                assertEquals(1,stats.bricks());
                assertEquals(List.of(1,0,0,0),stats.voxelNodes());
                assertTrue(stats.descended()>0);
                assertEquals(0,renderer.casterRevision());
                assertEquals(mesh.data().indices().length,mesh.ranges().base());
            }
            assertEquals(0,renderer.stats(List.of()).bricks());
        }
    }

    @Test void intactNeighbourClosesBuriedTunnelOnlyUntilExcavationCrossesSeam() {
        for (int size : new int[]{16,32,64,128}) for (boolean open : new boolean[]{false,true}) {
            var edits = new ArrayList<Edit>();
            for (int y=10;y<=12;y++) edits.add(new Edit(2,y,3,AIR));
            edits.add(new Edit(1,10,3,AIR));
            edits.add(new Edit(0,10,3,AIR));
            if (open) edits.add(new Edit(-1,10,3,AIR));
            var source = new DistantTerrainMesher(flat(6),edits);
            var west = source.prepare(new Tile(-size,0,size));
            var east = source.prepare(new Tile(0,0,size));
            var walls = hits(west,Face.RIGHT,10.5,3.5,west.ranges().base());
            assertEquals(!open,walls.contains((float)size));
            if (open) assertTrue(walls.contains(size-1f));
            assertFalse(hits(east,Face.LEFT,10.5,3.5,east.ranges().base()).contains(0f));
        }
    }

    @Test void refilledBuriedCutDoesNotExposeAdjacentGround() {
        var terrain = flat(6);
        var tile = new Tile(-32,0,32);
        var cut = new Edit(0,10,3,AIR);
        var source = new DistantTerrainMesher(terrain,List.of(cut,cut.withType(STONE)));
        var west = source.prepare(tile);
        assertFalse(hits(west,Face.RIGHT,10.5,3.5,west.ranges().base()).contains(32f));
    }

    @Test void negativeSeamHasOneOwnerAndInvalidatesBothNeighbours() {
        var edits = List.of(new Edit(-1,20,1,WOOD),new Edit(0,20,1,WOOD));
        var terrain = flat(3);
        var source = new DistantTerrainMesher(terrain,edits);
        var before = Map.of(edits.get(0).key(),edits.get(0));
        var changed = DistantTerrainMesher.changedTiles(terrain,before,Map.of());
        for (int size : new int[]{16,32,64,128}) {
            var west = new Tile(-size,0,size);
            var east = new Tile(0,0,size);
            assertTrue(changed.containsAll(List.of(west,east)));
            assertTrue(hits(source.prepare(west),Face.RIGHT,20.5,1.5).isEmpty());
            assertTrue(hits(source.prepare(east),Face.LEFT,20.5,1.5).isEmpty());
        }
    }

    @Test void mixedCutChangesActualGroundButLeavesUndergroundTunnelOpen() {
        var edits = new ArrayList<Edit>();
        for (int x=0;x<8;x++) edits.add(new Edit(x,10,1,AIR));
        var source = new DistantTerrainMesher(flat(6),edits);
        var fine = source.prepare(new Tile(0,0,16));
        var coarse = source.prepare(new Tile(0,0,64));
        assertNotEquals(hits(fine,Face.TOP,6.5,6.5),hits(coarse,Face.TOP,6.5,6.5));
        for (var mesh : List.of(fine,coarse)) {
            assertTrue(hits(mesh,Face.BOTTOM,1.5,6.5).contains(11f));
            assertTrue(hits(mesh,Face.TOP,1.5,6.5).contains(10f));
            assertFalse(hits(mesh,Face.RIGHT,10.5,1.5).stream().anyMatch(x->x<8));
        }
    }

    @Test void excessiveFaceCountRollsBackBeforeChangingGrade() {
        var edits = new ArrayList<Edit>();
        for (int x=0;x<8;x++) for (int z=0;z<8;z++) for (int y=16;y<32;y++)
            if ((x+y+z)%2==0) edits.add(new Edit(x,y,z,BRICKS));
        edits.add(new Edit(0,10,0,AIR));
        var mesh = new DistantTerrainMesher(flat(6),edits).prepare(new Tile(0,0,32));
        assertEquals(1,mesh.ranges().volume().fallback());
        assertEquals(0,mesh.ranges().volume().bricks());
        assertEquals(13f,hits(mesh,Face.TOP,.5,.5).get(0));
    }

    @Test void overflowKeepsWholeGroupsAndRevertsToBoxes() {
        var edits = new ArrayList<Edit>();
        for (int x=0;x<128;x+=8) for (int z=0;z<128;z+=8) edits.add(new Edit(x,24,z,BRICKS));
        var source = new DistantTerrainMesher(flat(6),edits);
        var mesh = source.prepare(new Tile(0,0,128));
        assertEquals(DistantVolume.MAX_BRICKS,mesh.ranges().volume().bricks());
        assertTrue(mesh.ranges().volume().fallback()>0);
        for (var edit : edits)
            assertEquals(List.of(13f,25f),hits(mesh,Face.TOP,edit.z()+.5,edit.x()+.5));
        assertEquals(0,source.prepare(new Tile(0,0,256)).ranges().volume().bricks());
    }
}
