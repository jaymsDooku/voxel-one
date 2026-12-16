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

    @Test void indexedReliefAgainstSingleBlockReference() {
        var terrain = Terrain.detailed(748291,8,AlpineSettings.Season.WINTER);
        var mesher = new DistantTerrainMesher(terrain,List.of());
        var reference = render(mesher,1);
        // Same indexed views at cf0c5d24. The smaller crop isolates the steep ridge.
        double[] ridge = {1.16497,2.33563,4.03508};
        double[] plateau = {.50917,.75677,.87426};
        double[] before = {.659221,1.269423,2.175378,3.714737,5.973233,11.676572};
        long bytes=0;
        int row=0;
        for (int step : new int[]{2,4,8,16,32,64}) {
            var view = render(mesher,step);
            double crop=0;
            int equal=0;
            for (int x=0;x<128;x++) for (int z=0;z<128;z++) {
                int i=z*SIZE+x;
                crop+=Math.abs(reference.heights[i]-view.heights[i]);
                if (x<127 && view.heights[i]==view.heights[i+1]) equal++;
                if (z<127 && view.heights[i]==view.heights[i+SIZE]) equal++;
            }
            double flat=equal/(2.*127*128);
            crop/=128*128;
            if (step<=8) {
                assertTrue(crop<ridge[row]*(step==8 ? .90 : .85));
                assertTrue(flat<plateau[row]-.01);
            }
            System.out.printf(Locale.ROOT,"crop %.5f flat %.5f ",crop,flat);
            double error=0;
            for (int i=0;i<SIZE*SIZE;i++) error+=Math.abs(reference.heights[i]-view.heights[i]);
            assertTrue(error/(SIZE*SIZE)<before[row++]*.96);
            bytes+=view.bytes;
            System.out.printf(Locale.ROOT,"relief %d mae %.6f triangles %d bytes %d%n",
                    step,error/(SIZE*SIZE),view.triangles,view.bytes);
        }
        long original=11743704L+3518208+960964+353632+181804+186276;
        assertTrue(bytes<original*1.15);
    }

    @Test void fractionalQuadrantsAndNegativeEdges() {
        var terrain = Terrain.detailed(748291,8,AlpineSettings.Season.WINTER);
        var mesher = new DistantTerrainMesher(terrain,List.of());
        int checked=0;
        for (int x=-32;x<0;x+=2) for (int z=-512;z< -480;z+=2) {
            var cell=TerrainPalette.coverage(terrain,x,z,2);
            if (cell.quadrants()==null) {
                assertTrue(cell.probes()==null || Arrays.stream(cell.probes()).anyMatch(t->!TerrainPalette.ground(t)));
                continue;
            }
            checked++;
            for (int dx=0;dx<2;dx++) for (int dz=0;dz<2;dz++)
                assertEquals(TerrainPalette.coverage(terrain,x+dx,z+dz,1).top(),cell.quadrants()[2*dx+dz]);
        }
        assertTrue(checked>128);
        for (int size:new int[]{32,64,128}) {
            checkBorder(mesher.prepare(new Tile(-size,-512,size)),size,size);
            checkBorder(mesher.prepare(new Tile(0,-512,size)),0,size);
        }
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
        for (int size=32;size<=1024;size*=2) {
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

    @Test void lowShouldersSplitInBothDirectionsButEditedAndWetCellsStayIntact() {
        var terrain=new Terrain(748291,6);
        var tile=new Tile(-32,-32,32);
        var volume=new DistantVolume(new DistantTerrainMesher(terrain,List.of()),terrain,tile);
        var structures=new DistantStructures();
        var cells=new TerrainPalette.Coverage[16][16];
        float[][] heights=new float[18][18];
        for (var row:heights) Arrays.fill(row,48);
        for (var row:cells) Arrays.fill(row,new TerrainPalette.Coverage(48,Blocks.GRASS,1,1,1,0,null,null));
        cells[7][8]=new TerrainPalette.Coverage(48,Blocks.GRASS,1,1,1,2,new float[]{46,46,50,50},null);
        cells[8][8]=new TerrainPalette.Coverage(48,Blocks.GRASS,1,1,1,2,new float[]{46,50,46,50},null);
        cells[9][8]=new TerrainPalette.Coverage(48,Blocks.GRASS,1,1,1,2,new float[]{46,50,50,46},null);
        var relief=RidgeCells.select(tile,cells,heights,structures,volume);
        assertEquals(1,relief.width(7,8));
        assertEquals(2,relief.depth(7,8));
        assertEquals(2,relief.width(8,8));
        assertEquals(1,relief.depth(8,8));
        assertEquals(8,relief.topVertices(8,8));
        assertEquals(16,relief.topVertices(9,8));
        assertEquals(46,relief.height(19,17));
        assertEquals(50,relief.height(19,16));
        for (boolean skirts:new boolean[]{false,true}) {
            var builder=new DistantTerrainMesher.Builder(false);
            for (int a=7;a<=8;a++) relief.walls(builder,a,8,Blocks.GRASS,skirts);
            var data=builder.finish();
            var v=data.vertices();
            int spans=0;
            for (int i=0;i<data.indices().length;i+=6) {
                int a=9*data.indices()[i], b=9*data.indices()[i+2];
                if (v[a]!=16 || v[b]!=16) continue;
                assertEquals(1,Math.abs(v[a+2]-v[b+2]));
                if (!skirts) {
                    assertEquals(1,v[a+3]);
                    assertEquals(46,Math.min(v[a+1],v[b+1]));
                    assertEquals(50,Math.max(v[a+1],v[b+1]));
                }
                spans++;
            }
            assertEquals(skirts ? 4 : 1,spans);
        }
        structures.index(new Protocol.Edit(-15,52,-16,Blocks.BRICKS));
        assertNull(RidgeCells.select(tile,cells,heights,structures,volume));
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x,int z) { return true; }
            public int grade() { return 48; }
            public int surface(int x,int z) { return x== -15 ? Blocks.WATER : Blocks.GRASS; }
        });
        for (int step:new int[]{2,4}) assertNull(TerrainPalette.coverage(terrain,-16,-16,step).quadrants());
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
