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
                // V6 edit buckets also revert any adaptive ground in that bucket.
                if (version!=6) assertEquals(72,full.ranges().base()-cut.ranges().base());
                assertTrue(faces(full,Blocks.WOOD) <= 144*6);
                assertArrayEquals(full.data().vertices(),mesher.build(tile).vertices());
            }
        }
    }

    // Orthographic view down -Z. Project indexed front triangles onto quarter-block
    // X rays. The whole tile counts each foliage ray once even when stands overlap.
    private record Profile(int rays, int crown, int support, float bottom, float trunkTop, float join, float top) {}

    private static Profile profile(DistantTerrainMesher.Prepared mesh, Tile tile, Terrain.TreeSite site) {
        float cx = site.x()-tile.x()+.5f, cz = site.z()-tile.z()+.5f;
        float bottom = Float.POSITIVE_INFINITY, join = Float.NEGATIVE_INFINITY, top = join, trunkTop = join;
        var rays = new BitSet();
        int crown = 0, support = 0;
        var v = mesh.data().vertices();
        var indices = mesh.data().indices();
        for (int i=0;i<mesh.ranges().base();i+=3) {
            int a=indices[i]*9, b=indices[i+1]*9, c=indices[i+2]*9;
            if (v[a+5]!=1) continue;
            boolean foliage = matches(v,a,Blocks.LEAVES) || matches(v,a,Blocks.PINE_NEEDLES);
            if (!foliage && !matches(v,a,Blocks.WOOD)) continue;
            if (tile.step()>=8) assertTrue(i<mesh.ranges().casters());
            float x0=Math.min(v[a],Math.min(v[b],v[c])), x1=Math.max(v[a],Math.max(v[b],v[c]));
            float y0=Math.min(v[a+1],Math.min(v[b+1],v[c+1])), y1=Math.max(v[a+1],Math.max(v[b+1],v[c+1]));
            int left=Math.max(0,Math.round(4*x0)), right=Math.min(tile.size()*4,Math.round(4*x1));
            if (foliage && right>left) rays.set(left,right);
            // Isolate the square stand centred on this sampled site, excluding overlaps in depth.
            if (Math.abs((x0+x1)*.5f-cx)>.001 || Math.abs(v[a+2]-(x1-x0)*.5f-cz)>.001) continue;
            if (foliage) {
                assertTrue(matches(v,a,site.foliage()));
                crown = right-left;
                top = y1;
                join = y0;
            } else {
                support = right-left;
                bottom = y0;
                trunkTop = y1;
            }
        }
        return new Profile(rays.cardinality(),crown,support,bottom,trunkTop,join,top);
    }

    private static boolean matches(float[] vertices, int offset, int type) {
        var color = Blocks.color(type);
        for (int k=0;k<3;k++) if (Math.abs(vertices[offset+6+k]-color[k])>1e-5) return false;
        return true;
    }

    // Read the indexed ground under this trunk, including split bands.
    private static float ground(DistantTerrainMesher.Prepared mesh,Tile tile,Terrain.TreeSite site) {
        float x=site.x()-tile.x()+.5f, z=site.z()-tile.z()+.5f;
        var v=mesh.data().vertices();
        var indices=mesh.data().indices();
        for (int i=0;i<mesh.ranges().base();i+=6) {
            int a=indices[i]*9,b=indices[i+2]*9;
            if (v[a+4]!=1 || matches(v,a,Blocks.WOOD) || matches(v,a,Blocks.LEAVES)
                    || matches(v,a,Blocks.PINE_NEEDLES)) continue;
            if (x>=Math.min(v[a],v[b]) && x<Math.max(v[a],v[b])
                    && z>=Math.min(v[a+2],v[b+2]) && z<Math.max(v[a+2],v[b+2])) return v[a+1];
        }
        return fail("Missing ground beneath sampled tree");
    }

    @Test void indexedCrownsStaySupportedAcrossAllCutsAndReturnAfterUndo() {
        Terrain terrain = new Terrain(748291,6);
        var site = terrain.treeSite(-16,-16);
        assertEquals(Blocks.LEAVES,site.foliage());
        var edit = new Protocol.Edit(site.x()+1,site.ground()+site.height(),site.z(),Blocks.AIR);
        var mesher = new DistantTerrainMesher(terrain,List.of());
        for (int step : new int[]{4,8,16,32,64}) {
            var tile = owner(site,step*16);
            var full = mesher.prepare(tile);
            var p = profile(full,tile,site);
            long bytes = DetailedMeshScheduler.bytes(full.data());
            System.out.printf("Forest step %d %s %d triangles %d bytes%n",step,p,
                    full.data().indices().length/3,bytes);
            assertTrue(bytes<=TerrainBuildQueue.RESULT);
            assertTrue(p.rays>=p.crown && p.crown>p.support && p.crown<=4*site.height());
            assertEquals(4,p.support);
            float grade = ground(full,tile,site);
            assertEquals(grade,p.bottom);
            assertEquals(p.trunkTop,p.join);
            assertEquals(grade+site.height(),p.top);
            assertEquals(3,p.top-p.join);
            assertTrue(DistantTerrainMesher.affected(terrain,tile,edit));
            var cut = new DistantTerrainMesher(terrain,List.of(edit)).prepare(tile);
            assertEquals(0,profile(cut,tile,site).crown);
            assertEquals(step==4 ? 6 : 4,faces(full,Blocks.WOOD)-faces(cut,Blocks.WOOD));
            assertEquals(6,faces(full,site.foliage())-faces(cut,site.foliage()));
            assertEquals(full.error(),cut.error());
            var restored = new DistantTerrainMesher(terrain,List.of()).build(tile);
            assertArrayEquals(full.data().vertices(),restored.vertices());
            assertArrayEquals(full.data().indices(),restored.indices());
        }
    }

    @Test void needleCrownCrossingNegativeSeamHasOneOwner() {
        var terrain = new Terrain(748291,6);
        var fir = terrain.treeSite(-992,0);
        assertEquals(Blocks.PINE_NEEDLES,fir.foliage());
        var mesher = new DistantTerrainMesher(terrain,List.of());
        for (int step : new int[]{8,16,32,64}) {
            var tile = owner(fir,16*step);
            var p = profile(mesher.prepare(tile),tile,fir);
            assertEquals(5,p.top-p.join);
            assertEquals(p.trunkTop,p.join);
            assertTrue(p.crown<4*fir.height() && p.crown/8f>fir.z()+.5f);
            var neighbour = new Tile(tile.x(),-tile.size(),tile.size());
            assertEquals(0,profile(mesher.prepare(neighbour),neighbour,fir).crown);
        }
    }

    @Test void buildingExcludesOnlyOverlappingStand() {
        var terrain = new Terrain(748291,6);
        var site = terrain.treeSite(-16,-16);
        var tile = owner(site,512);
        // Both edits are outside the tree's voxel footprint. Only the nearer
        // brick intersects the expanded crown of the sampled stand.
        for (int dx : new int[]{3,4}) {
            var brick = new Protocol.Edit(site.x()+dx,34,site.z()+1,Blocks.BRICKS);
            var full = new DistantTerrainMesher(terrain,List.of(brick)).prepare(tile);
            assertEquals(dx==3 ? 0 : 28,profile(full,tile,site).crown);
        }
    }

    @Test void waterAndOverlayHaveNoTrees() {
        var terrain = new Terrain(748291,6);
        var fir = terrain.treeSite(16,0);
        assertEquals(Blocks.WATER,TerrainPalette.coverage(terrain,96,0,32).material());
        var tile = owner(fir,512);
        var wet = new DistantTerrainMesher(terrain,List.of()).prepare(tile);
        assertEquals(0,profile(wet,tile,fir).crown);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x, int z) { return true; }
            public int grade() { return 12; }
            public int surface(int x, int z) { return Blocks.WATER; }
        });
        var mesher = new DistantTerrainMesher(terrain,List.of());
        for (int size=64;size<=1024;size*=2) {
            var mesh = mesher.prepare(new Tile(-size,-size,size));
            assertEquals(0,faces(mesh,Blocks.LEAVES)+faces(mesh,Blocks.PINE_NEEDLES)+faces(mesh,Blocks.WOOD));
            assertEquals(256,faces(mesh,Blocks.WATER));
            assertEquals(0,mesh.ranges().casters());
        }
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
