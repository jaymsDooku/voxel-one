package dev.jayms;

import static dev.jayms.net.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.Terrain;
import java.util.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class BrickHierarchyTest {
    static Terrain flat() {
        var terrain=new Terrain(748291,6);
        terrain.stressGrid(new Terrain.SurfaceOverlay(){
            public boolean contains(int x,int z){return true;}
            public int grade(){return 12;}
            public int surface(int x,int z){return GRASS;}
        });
        return terrain;
    }

    @Test void airConnectivityRequiresOneSixConnectedComponent() {
        var input=new VoxelBrick.Input(null);
        Arrays.fill(input.material,STONE);
        for(int x=0;x<8;x++) input.set(VoxelBrick.index(x,x<4?3:4,3),AIR,false);
        var split=new VoxelBrick(input,null);
        assertFalse(split.root().connected(Face.LEFT,Face.RIGHT),"Diagonal pockets must not connect");
        assertEquals(504,split.root().occupied());
        input.set(VoxelBrick.index(4,3,3),AIR,false);
        var joined=new VoxelBrick(input,split);
        assertTrue(joined.root().connected(Face.LEFT,Face.RIGHT));
        assertTrue(joined.root().passage());
        assertTrue(joined.root().variation()>.25);
        assertEquals(STONE,split.select(8).get(4,3,3),"Immutable old cut");
        assertEquals(AIR,joined.select(8).get(4,3,3));
        assertFalse(split.root().connected(Face.LEFT,Face.RIGHT));
    }

    @Test void smoothMassCollapsesWhileMaterialDisagreementAndCornersRefine() {
        var input=new VoxelBrick.Input(null);
        Arrays.fill(input.material,WOOD);
        var tree=new VoxelBrick(input,null);
        var counts=new int[5];
        tree.select(1).count(counts);
        assertEquals(1,counts[3]);
        Arrays.fill(input.material,0,256,BRICKS);
        var mixed=new VoxelBrick(input,tree);
        assertEquals(.5f,mixed.root().confidence());
        assertEquals(0,mixed.root().variation());
        assertEquals(BRICKS,mixed.select(8).get(4,4,0));
        assertEquals(WOOD,mixed.select(8).get(4,4,7));
        for(int x=0;x<8;x++) for(int y=0;y<8;y++) for(int z=0;z<8;z++)
            input.set(VoxelBrick.index(x,y,z),x<4 && y<4 ? AIR : WOOD,false);
        var corner=new VoxelBrick(input,null);
        assertFalse(corner.root().passage());
        assertEquals(.5f,corner.root().variation());
        assertEquals(AIR,corner.select(8).get(1,1,0));
    }

    static void same(DistantTerrainMesher.Prepared expected,DistantTerrainMesher.Prepared actual) {
        assertEquals(expected.ranges(),actual.ranges());
        assertEquals(expected.error(),actual.error());
        assertArrayEquals(expected.data().vertices(),actual.data().vertices());
        assertArrayEquals(expected.data().indices(),actual.data().indices());
        assertArrayEquals(expected.data().surface(),actual.data().surface());
    }

    @Test void materialEditTouchesOnePathAndOnlyOccupancyChangesRebuildSeam() {
        var terrain=flat();
        var cache=new BrickHierarchy();
        var tile=new Tile(0,0,32);
        var first=new Edit(7,32,0,WOOD);
        var neighbor=new Edit(8,32,0,WOOD);
        var unrelated=new Edit(20,32,0,WOOD);
        var initial=List.of(first,neighbor,unrelated);
        var source=new DistantTerrainMesher(terrain,initial,cache);
        var before=source.prepare(tile);
        assertEquals(new BrickHierarchy.Stats(3,0,1536,219,3,3,0),cache.stats());
        same(before,source.prepare(tile));
        assertEquals(3,cache.stats().reused());
        assertEquals(3,cache.stats().meshes());
        var paint=List.of(first.withType(BRICKS),neighbor,unrelated);
        same(new DistantTerrainMesher(terrain,paint).prepare(tile),
                new DistantTerrainMesher(terrain,paint,cache).prepare(tile));
        assertEquals(1537,cache.stats().leaves());
        assertEquals(222,cache.stats().parents());
        assertEquals(4,cache.stats().meshes());
        assertEquals(0,cache.stats().seams());
        var removed=List.of(neighbor,unrelated);
        same(new DistantTerrainMesher(terrain,removed).prepare(tile),
                new DistantTerrainMesher(terrain,removed,cache).prepare(tile));
        assertEquals(1,cache.stats().seams());
        assertEquals(5,cache.stats().meshes());
        // A stale queued snapshot cannot poison the next selection.
        same(before,source.prepare(tile));
        same(new DistantTerrainMesher(terrain,removed).prepare(tile),
                new DistantTerrainMesher(terrain,removed,cache).prepare(tile));
    }

    @Test void fourTileStepsShareOneSummaryUntilEviction() {
        var terrain=flat();
        var cache=new BrickHierarchy();
        var source=new DistantTerrainMesher(terrain,List.of(new Edit(2,32,3,WOOD)),cache);
        for(int n:new int[]{16,32,64,128}) source.prepare(new Tile(0,0,n));
        assertEquals(1,cache.stats().cold());
        assertEquals(3,cache.stats().reused());
        assertEquals(4,cache.stats().cuts());
        for(int i=1;i<=BrickHierarchy.LIMIT;i++) cache.sample(source,terrain,8*i,32,0,null,0);
        source.prepare(new Tile(0,0,16));
        assertEquals(BrickHierarchy.LIMIT+2,cache.stats().cold());
    }

    @Test void verticalProtectionRemovalAndFractionalChangesMatchFreshMeshes() {
        var terrain=flat();
        var cache=new BrickHierarchy();
        var tile=new Tile(0,0,64);
        var shaft=new Edit(1,6,0,AIR);
        var anchor=new Edit(5,5,3,BRICKS);
        var piece=new Edit(3,32,0,piece(WOOD,4),4,0,1,2);
        for(var edits:List.of(List.of(shaft,anchor,piece),List.of(anchor,piece.withType(piece(BRICKS,4))),
                List.of(shaft.withType(DIRT),anchor,piece),List.of(shaft,anchor,piece)))
            same(new DistantTerrainMesher(terrain,edits).prepare(tile),
                    new DistantTerrainMesher(terrain,edits,cache).prepare(tile));
        var overlay=flat().stressGrid();
        terrain.stressGrid(overlay);
        long prior=cache.stats().cold();
        new DistantTerrainMesher(terrain,List.of(anchor),cache).prepare(tile);
        assertTrue(cache.stats().cold()>prior);
    }

    @Test void negativeSeamFractionalPickingIsIndependentOfDistance() throws Exception {
        try (var world=new World()) {
            world.addChunk(new ChunkPos(-1,2,0),new Chunk());
            var rail=new Edit(-1,32,0,piece(WOOD,4),4,12,1,2);
            world.apply(rail);
            var eye=new Vector3f(-2,32.09375f,.15625f);
            var direction=new Vector3f(1,0,0);
            var exact=BlockRaycaster.cast(world,eye,direction,4);
            assertNotNull(exact);
            assertEquals(1.75f,exact.distance());
            var source=new DistantTerrainMesher(flat(),world.editsSnapshot().values());
            for(int n:new int[]{16,32,64,128}) {
                var vertices=source.build(new Tile(-n,0,n)).vertices();
                boolean found=false;
                for (int i=0;i<vertices.length;i+=9)
                    if(vertices[i]==n-.25f && vertices[i+1]==32.0625f && vertices[i+2]==.125f) found=true;
                assertTrue(found);
                assertEquals(exact,BlockRaycaster.cast(world,eye,direction,4));
                assertEquals(WOOD,dev.jayms.net.WorldVoxels.decode(world.regionValue(rail)));
            }
        }
    }
}
