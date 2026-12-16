package dev.jayms;

import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AlpineRidgeTest {
    // Fixed 256-block square around the winter route. Look along each horizontal
    // axis, retaining the highest indexed top at every block-centre ray.
    private static final int X = 0, Z = -512, SIZE = 256;

    private static class View {
        final float[] heights = new float[SIZE*SIZE];
        int triangles, tiles;
        long bytes;
        View() { Arrays.fill(heights,Float.NEGATIVE_INFINITY); }

        void draw(Tile tile, DistantTerrainMesher.Prepared p) {
            var data = p.data();
            triangles += data.indices().length/3;
            bytes += DetailedMeshScheduler.bytes(data);
            tiles++;
            assertTrue(DetailedMeshScheduler.bytes(data) <= TerrainBuildQueue.RESULT);
            var v = data.vertices();
            var indices = data.indices();
            for (int i=0;i<p.ranges().base();i+=3) {
                int a=9*indices[i], b=9*indices[i+1], c=9*indices[i+2];
                if (v[a+4]<=0) continue;
                float x0=v[a]+tile.x()-X, z0=v[a+2]+tile.z()-Z;
                float ux=v[b]-v[a], uz=v[b+2]-v[a+2], vx=v[c]-v[a], vz=v[c+2]-v[a+2];
                float area=ux*vz-uz*vx;
                int xmax=Math.min(SIZE,(int)Math.ceil(x0+Math.max(0,Math.max(ux,vx))));
                int zmax=Math.min(SIZE,(int)Math.ceil(z0+Math.max(0,Math.max(uz,vz))));
                for (int x=Math.max(0,(int)(x0+Math.min(0,Math.min(ux,vx))));x<xmax;x++)
                    for (int z=Math.max(0,(int)(z0+Math.min(0,Math.min(uz,vz))));z<zmax;z++) {
                        float dx=x+.5f-x0, dz=z+.5f-z0;
                        float u=(dx*vz-dz*vx)/area, w=(ux*dz-uz*dx)/area;
                        if (u<0 || w<0 || u+w>1) continue;
                        int k=z*SIZE+x;
                        heights[k]=Math.max(heights[k],v[a+1]);
                    }
            }
        }

        float skyline(int ray, boolean acrossX) {
            float peak=Float.NEGATIVE_INFINITY;
            for (int i=0;i<SIZE;i++) {
                float h=heights[acrossX ? ray*SIZE+i : i*SIZE+ray];
                assertTrue(Float.isFinite(h),"Missing surface");
                peak=Math.max(peak,h);
            }
            return peak;
        }
    }

    private static View render(DistantTerrainMesher mesher, int step) {
        var view = new View();
        int size=step*16;
        for (int x=X;x<X+SIZE;x+=size) for (int z=Math.floorDiv(Z,size)*size;z<Z+SIZE;z+=size) {
            var tile=new Tile(x,z,size);
            view.draw(tile,mesher.prepare(tile));
        }
        return view;
    }

    @Test void ridgeProfiles() {
        var terrain = Terrain.detailed(748291,8,AlpineSettings.Season.WINTER);
        assertEquals(632,terrain.version);
        var mesher = new DistantTerrainMesher(terrain,List.of());
        var reference = render(mesher,2);
        // Indexed meshes at 3f140850, same camera, reference and footprint.
        double[] baseline = {2.79297,2.43359,5.69727,5.17188,10.40088,8.04199,16.62354,15.75488};
        double[] overfill = {.50269,.32813,.43530,.57129,.55078,1.42432,1.52930,2.15967};
        int i=0;
        for (int step : new int[]{8,16,32,64}) {
            var view = render(mesher,step);
            for (boolean acrossX : new boolean[]{false,true}) {
                double error=0, over=0;
                for (int ray=0;ray<SIZE;ray++) {
                    double d=view.skyline(ray,acrossX)-reference.skyline(ray,acrossX);
                    error+=Math.abs(d);
                    over+=Math.max(0,d);
                }
                assertTrue(error/SIZE<=baseline[i]+.001);
                assertTrue(over/SIZE<=overfill[i]+.17);
                if (step<=32) assertTrue(error/SIZE<baseline[i]*.95);
                i++;
                System.out.printf(Locale.ROOT,"ridge %d acrossX %s mae %.5f over %.5f triangles %d bytes %d tiles %d%n",
                        step,acrossX,error/SIZE,over/SIZE,view.triangles,view.bytes,view.tiles);
            }
        }
    }

    @Test void mixedTilesCoverTheRidgeAndFlatTilesStayCoarse() {
        var terrain = Terrain.detailed(748291,8,AlpineSettings.Season.WINTER);
        var mesher = new DistantTerrainMesher(terrain,List.of());
        var view = new View();
        for (int x=0;x<SIZE;) {
            int size=x<128 ? 128 : 64;
            for (int z=Z;z<Z+SIZE;z+=size) {
                var tile = new Tile(x,z,size);
                var mesh = mesher.prepare(tile);
                view.draw(tile,mesh);
                if (x<=128) checkBorder(mesh,x==0 ? size : 0,size);
            }
            x+=size;
        }
        for (int i=0;i<SIZE;i++) view.skyline(i,false);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x,int z) { return true; }
            public int grade() { return 180; }
            public int surface(int x,int z) { return Blocks.SNOW; }
        });
        for (int size=128;size<=1024;size*=2) {
            var flat = mesher.prepare(new Tile(-size,0,size));
            assertEquals(256*6,flat.ranges().base());
            assertEquals(0,flat.error());
        }
    }

    private static void checkBorder(DistantTerrainMesher.Prepared mesh,int edge,int size) {
        var v = mesh.data().vertices();
        var indices = mesh.data().indices();
        boolean[] covered = new boolean[size];
        for (int i=mesh.ranges().base();i<mesh.ranges().border();i+=6) {
            int a=9*indices[i], b=9*indices[i+2];
            if (v[a]!=edge || v[b]!=edge) continue;
            assertEquals(Terrain.MIN_Y,Math.min(v[a+1],v[b+1]));
            Arrays.fill(covered,(int)Math.min(v[a+2],v[b+2]),(int)Math.max(v[a+2],v[b+2]),true);
        }
        for (boolean sealed : covered) assertTrue(sealed);
    }

    @Test void mixedCellWallOwnershipSwitchesMidEdgeAndSkirtsStopAtLowerGrade() {
        var tile = new Tile(0,0,128);
        var terrain = new Terrain(748291,6);
        var volume = new DistantVolume(new DistantTerrainMesher(terrain,List.of()),terrain,tile);
        var structures = new DistantStructures();
        var cells = new TerrainPalette.Coverage[16][16];
        float[][] heights = new float[18][18];
        for (var row:heights) Arrays.fill(row,110);
        for (var row:cells) Arrays.fill(row,new TerrainPalette.Coverage(110,Blocks.SNOW,1,1,1,0,null,null));
        cells[2][2] = new TerrainPalette.Coverage(110,Blocks.SNOW,1,1,1,10,new float[]{100,120,105,115},null);
        var ridges = RidgeCells.select(tile,cells,heights,structures,volume);
        assertNotNull(ridges);
        record Span(int z,int normal,float low,float high) {}
        for (boolean skirts:new boolean[]{false,true}) {
            var builder = new DistantTerrainMesher.Builder(false);
            for (int a=1;a<=2;a++) ridges.walls(builder,a,2,Blocks.SNOW,skirts);
            var data = builder.finish();
            var v = data.vertices();
            var spans = new ArrayList<Span>();
            for (int i=0;i<data.indices().length;i+=6) {
                int a=9*data.indices()[i], b=9*data.indices()[i+2];
                if (v[a]!=16 || v[b]!=16) continue;
                assertEquals(4,Math.abs(v[a+2]-v[b+2]));
                spans.add(new Span((int)Math.min(v[a+2],v[b+2]),(int)v[a+3],
                        Math.min(v[a+1],v[b+1]),Math.max(v[a+1],v[b+1])));
            }
            if (skirts) {
                assertEquals(4,spans.size());
                for (int normal:new int[]{-1,1}) {
                    assertTrue(spans.contains(new Span(16,normal,Terrain.MIN_Y,100)));
                    assertTrue(spans.contains(new Span(20,normal,Terrain.MIN_Y,110)));
                }
            } else {
                assertEquals(List.of(new Span(16,1,100,110),new Span(20,-1,110,ridges.height(16,20))),spans);
            }
        }
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x,int z) { return true; }
            public int grade() { return 110; }
            public int surface(int x,int z) { return x<20 ? Blocks.WATER : Blocks.SNOW; }
        });
        assertNull(TerrainPalette.coverage(terrain,16,16,8).quadrants());
        structures.index(new Protocol.Edit(17,113,19,Blocks.BRICKS));
        assertNull(RidgeCells.select(tile,cells,heights,structures,volume));
    }
}
