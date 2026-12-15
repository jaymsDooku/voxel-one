package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class DistantForestTest {
    private static Tile owner(Terrain.TreeSite site, int size) {
        return new Tile(Math.floorDiv(site.x(),size)*size, Math.floorDiv(site.z(),size)*size, size);
    }

    private static int faces(DistantTerrainMesher.Prepared mesh, int type) {
        int count = 0;
        var vertices = mesh.data().vertices();
        var rgb = Blocks.color(type);
        for (int i = 0; i < mesh.ranges().base()/6*36; i += 36)
            if (Math.abs(rgb[0]-vertices[i+6]) < 1e-5f && Math.abs(rgb[1]-vertices[i+7]) < 1e-5f
                    && Math.abs(rgb[2]-vertices[i+8]) < 1e-5f) count++;
        return count;
    }

    @Test void negativeCoordinatesMatchSeededTrunksAndCrownMaterials() {
        for (int version : new int[]{3,5,6}) {
            var terrain = new Terrain(748291,version);
            var site = terrain.treeSite(-48,version == 3 ? -47 : -35);
            assertNotNull(site);
            assertEquals(Blocks.WOOD,terrain.block(site.x(),site.ground()+1,site.z()));
            assertEquals(version == 3 ? Blocks.LEAVES : Blocks.PINE_NEEDLES,site.foliage());
            var edit = new Protocol.Edit(site.x(),site.ground()+1,site.z(),Blocks.AIR);
            for (int size : new int[]{32,64}) {
                var tile = owner(site,size);
                var mesher = new DistantTerrainMesher(terrain,List.of());
                var full = mesher.prepare(tile);
                var cut = new DistantTerrainMesher(terrain,List.of(edit)).prepare(tile);
                assertTrue(DistantTerrainMesher.affected(terrain,tile,edit));
                assertEquals(6, faces(full,Blocks.WOOD)-faces(cut,Blocks.WOOD));
                assertEquals(6, faces(full,site.foliage())-faces(cut,site.foliage()));
                assertEquals(full.error(),cut.error());
                assertEquals(72,full.ranges().base()-cut.ranges().base());
                assertTrue(faces(full,Blocks.WOOD) <= 144*6);
                assertArrayEquals(full.data().vertices(),mesher.build(tile).vertices());
            }
        }
    }

    @Test void nestedStandSamplesBecomeTintOnlyAtLongRange() {
        Terrain terrain = new Terrain(748291,6);
        var site = terrain.treeSite(-16,-16);
        assertEquals(Blocks.LEAVES,site.foliage());
        var edit = new Protocol.Edit(site.x()+1,site.ground()+site.height(),site.z(),Blocks.AIR);
        for (int size : new int[]{128,256,512}) {
            var tile = owner(site,size);
            assertTrue(DistantTerrainMesher.affected(terrain,tile,edit));
            var full = new DistantTerrainMesher(terrain,List.of()).prepare(tile);
            var cut = new DistantTerrainMesher(terrain,List.of(edit)).prepare(tile);
            assertEquals(0,faces(full,Blocks.WOOD));
            assertEquals(size <= 256 ? 36 : 0,full.ranges().base()-cut.ranges().base());
            assertFalse(Arrays.equals(full.data().vertices(),cut.data().vertices()));
            assertEquals(full.error(),cut.error());
        }
    }

    @Test void waterAndOverlayHaveNoTrees() {
        var terrain = new Terrain(748291,6);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x, int z) { return true; }
            public int grade() { return 12; }
            public int surface(int x, int z) { return Blocks.WATER; }
        });
        var mesh = new DistantTerrainMesher(terrain,List.of()).prepare(new Tile(-128,-128,128));
        assertEquals(0,faces(mesh,Blocks.LEAVES)+faces(mesh,Blocks.PINE_NEEDLES)+faces(mesh,Blocks.WOOD));
        assertEquals(256,faces(mesh,Blocks.WATER));
    }

    @Test void globallyAlignedProbeBudgetAndOwnership() {
        for (int spacing : new int[]{6,12}) {
            int previous = 1;
            for (int size = 32; size <= 1024; size *= 2) {
                int stride = DistantTerrainMesher.treeStride(size,spacing);
                assertEquals(0,stride%previous);
                assertTrue((size+spacing*stride-1)/(spacing*stride)+1 <= 12);
                previous = stride;
            }
        }
        var terrain = new Terrain(748291,6);
        var site = terrain.treeSite(-16,-16);
        var edit = new Protocol.Edit(site.x(),site.ground()+1,site.z(),Blocks.AIR);
        int owned = 0;
        for (int x = -128; x <= -64; x += 32)
            for (int z = -128; z <= -64; z += 32)
                if (DistantTerrainMesher.affected(terrain,new Tile(x,z,32),edit)) owned++;
        assertEquals(1,owned);
    }
}
