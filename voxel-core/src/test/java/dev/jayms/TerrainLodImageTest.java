package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.net.Terrain;
import dev.jayms.net.Blocks;
import dev.jayms.DistantTerrainPlan.Tile;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Headless orthographic rasterization of production mesh indices, with a height buffer.
 * Pixel centres are half-block coordinates, so edges on integer world coordinates never
 * require an arbitrary hole-filling rule. */
class TerrainLodImageTest {
    private static final class View {
        final int size;
        final BufferedImage image;
        final float[] height;

        View(int size) {
            this.size = size;
            image = new BufferedImage(size,size,BufferedImage.TYPE_INT_ARGB);
            height = new float[size*size];
            Arrays.fill(height, Float.NEGATIVE_INFINITY);
        }

        void draw(MeshData mesh, int ox, int oz) {
            int[] indices = mesh.indices();
            float[] v = mesh.vertices();
            for (int i=0; i<indices.length; i+=3) {
                int a=indices[i]*9, b=indices[i+1]*9, c=indices[i+2]*9;
                if (v[a+4] <= 0) continue;
                float x0=v[a]+ox, z0=v[a+2]+oz;
                float ux=v[b]-v[a], uz=v[b+2]-v[a+2], vx=v[c]-v[a], vz=v[c+2]-v[a+2];
                float area=ux*vz-uz*vx;
                if (area==0) continue;
                int xMin=(int)(x0+Math.min(0,Math.min(ux,vx))), xMax=(int)(x0+Math.max(0,Math.max(ux,vx)));
                int zMin=(int)(z0+Math.min(0,Math.min(uz,vz))), zMax=(int)(z0+Math.max(0,Math.max(uz,vz)));
                for (int z=Math.max(0,zMin); z<Math.min(size,zMax); z++)
                    for (int x=Math.max(0,xMin); x<Math.min(size,xMax); x++) {
                    float dx=x+.5f-x0, dz=z+.5f-z0;
                    float u=(dx*vz-dz*vx)/area, w=(ux*dz-uz*dx)/area;
                    if (u<0 || w<0 || u+w>1) continue;
                    float y=(1-u-w)*v[a+1]+u*v[b+1]+w*v[c+1];
                    int pixel=z*size+x;
                    if (y<=height[pixel]) continue;
                    height[pixel]=y;
                    int rgb=0xff;
                    for (int k=6; k<9; k++)
                        rgb=(rgb<<8)|Math.round(255*((1-u-w)*v[a+k]+u*v[b+k]+w*v[c+k]));
                    image.setRGB(x,z,rgb);
                }
            }
        }

        void compare(View other) {
            long error=0;
            double elevation=0;
            for (int x=0; x<size; x++) for (int z=0; z<size; z++) {
                int a=image.getRGB(x,z), b=other.image.getRGB(x,z);
                assertTrue(a>>>24==255 && b>>>24==255, "Uncovered mesh pixel");
                for (int shift=0; shift<=16; shift+=8)
                    error+=Math.abs(((a>>shift)&255)-((b>>shift)&255));
                elevation+=Math.abs(height[z*size+x]-other.height[z*size+x]);
            }
            double mean=error/(3.*size*size), vertical=elevation/(size*size);
            System.out.printf(Locale.ROOT,"LOD %d RGB MAE %.2f elevation MAE %.2f%n",size,mean,vertical);
            assertTrue(mean<30,"Visible palette discontinuity");
            assertTrue(vertical<Math.max(3,size/16.),"Visible height discontinuity");
        }
    }

    // Apply each textured face's mean just as the distant shader does at a large
    // footprint. The coarse mesh already includes it in its vertex colours.
    private static View alpinePatch(DistantTerrainMesher mesher,int leftStep,int rightStep) {
        var view = new View(256);
        for (int side=0;side<2;side++) {
            int size=16*(side==0 ? leftStep : rightStep);
            for (int x=side==0 ? Math.floorDiv(-64,size)*size : 0; x<side*192;x+=size)
                for (int z=Math.floorDiv(-512,size)*size;z<-256;z+=size) {
                    var data=mesher.build(new Tile(x,z,size));
                    if (data.surface()!=null) for (int i=0;i<data.surface().length;i+=3) {
                        int layer=(int)data.surface()[i+2];
                        if (layer>=0) for (int c=6;c<9;c++)
                            data.vertices()[i*3+c]*=dev.jayms.render.MaterialTextures.mean(layer);
                    }
                    view.draw(data,x+64,z+512);
                }
        }
        return view;
    }

    @Test void alpineColourAgainstUnitCut() {
        for (int version:new int[]{632,634}) {
            var mesher=new DistantTerrainMesher(new Terrain(748291,version),List.of());
            // Indexed baseline at 478f47bc. Step zero denotes the mixed cut.
            double[] before=version==632
                    ? new double[]{13.55952,17.63673,20.28957,22.41268,28.68887,29.41669,19.66985}
                    : new double[]{15.36936,20.86420,24.32260,27.17730,32.47497,34.91221,23.43825};
            int row=0;
            View reference=alpinePatch(mesher,1,1);
            for (int step:new int[]{2,4,8,16,32,64,0}) {
                View patch=step==0 ? alpinePatch(mesher,4,8) : alpinePatch(mesher,step,step);
                long error=0;
                for (int x=0;x<256;x++) for (int z=0;z<256;z++) {
                    int a=reference.image.getRGB(x,z), b=patch.image.getRGB(x,z);
                    assertEquals(255,(a&b)>>>24);
                    for (int shift=0;shift<=16;shift+=8)
                        error+=Math.abs(((a>>shift)&255)-((b>>shift)&255));
                }
                double mae=error/(3.*256*256);
                assertTrue(mae<before[row++], "Colour regression at "+version+" step "+step);
                System.out.printf(Locale.ROOT,"Alpine %d step %d RGB MAE %.5f%n",version,step,mae);
            }
        }
    }

    // Reconstruct V6's former footprint-only estimate, including both water guards.
    private static float footprintError(Terrain terrain, Tile tile) {
        float error = 0;
        boolean wet = false, dry = false;
        for (int x=0;x<tile.size();x+=tile.step()) for (int z=0;z<tile.size();z+=tile.step()) {
            var cell = TerrainPalette.coverage(terrain,tile.x()+x,tile.z()+z,tile.step());
            error = Math.max(error,cell.error());
            if (cell.material()==Blocks.WATER) wet=true;
            else dry=true;
        }
        return wet && dry ? Math.max(error,tile.step()) : error;
    }

    private record Cut(int tiles, double mae) {}

    private static Cut cut(DistantTerrainMesher mesher, Tile patch, boolean ortho,
                           float error, float[] reference) {
        var plan = new DistantTerrainPlan(patch.x()-256,patch.z(),ortho ? .006f : 1.536f,
                800,ortho,0,1024,12,t -> t.equals(patch) ? error : Double.NaN);
        var view = new View(patch.size());
        int count = 0;
        for (var t : plan.select(new HashSet<>(plan.tiles()))) {
            int x=t.x()-patch.x(), z=t.z()-patch.z();
            if (x>=patch.size() || z>=patch.size() || x+t.size()<=0 || z+t.size()<=0) continue;
            view.draw(mesher.build(t),x,z);
            count++;
        }
        double sum = 0;
        for (int i=0;i<reference.length;i++) sum+=Math.abs(view.height[i]-reference[i]);
        assertTrue(Double.isFinite(sum),"Uncovered patch");
        return new Cut(count,sum/reference.length);
    }

    @Test void selectedSurfaceErrorAgainstUnitSamples() {
        for (String name : List.of("flat","smooth","terraced","slope","rough")) {
            var terrain = new Terrain(748291,Terrain.DETAIL_VERSION);
            var patch = switch (name) {
                case "slope" -> new Tile(-64,-384,64);
                case "rough" -> new Tile(-128,-512,64);
                default -> new Tile(128,-256,64);
            };
            if (name.equals("flat") || name.equals("terraced"))
                terrain.stressGrid(new Terrain.SurfaceOverlay() {
                    public boolean contains(int x,int z) { return name.equals("flat") || (x & 15)<8; }
                    public int grade() { return 48; }
                    public int surface(int x,int z) { return Blocks.GRASS; }
                });
            var mesher = new DistantTerrainMesher(terrain,List.of());
            float old = footprintError(terrain,patch), measured = mesher.prepare(patch).error();
            float[] reference = new float[64*64];
            for (int i=0;i<reference.length;i++)
                reference[i] = TerrainPalette.coverage(terrain,patch.x()+i%64,patch.z()+i/64,1).top();
            for (boolean ortho : new boolean[]{false,true}) {
                var before = cut(mesher,patch,ortho,old,reference);
                var after = cut(mesher,patch,ortho,measured,reference);
                System.out.printf(Locale.ROOT,"%s ortho=%s %.3f -> %.3f %s -> %s%n",
                        name,ortho,old,measured,before,after);
                if (name.equals("slope") || name.equals("terraced")) {
                    assertEquals(1,before.tiles);
                    assertEquals(4,after.tiles);
                    assertTrue(after.mae < .75 * before.mae, name);
                } else {
                    assertEquals(before,after);
                    assertEquals(name.equals("rough") ? 4 : 1,after.tiles);
                }
            }
        }
    }

    @Test void parentAndFourChildrenAgreeAcrossNegativeTileJoins() throws Exception {
        Path output = Files.createDirectories(Path.of("target","terrain-qa"));
        var mesher = new DistantTerrainMesher(new Terrain(748291,5),List.of());
        for (int size : new int[]{32,64,128,256}) {
            int x=-size, z=-768;
            View parent = new View(size), children = new View(size);
            View coarseJoin = new View(size), mixedJoin = new View(size);
            var tile = mesher.build(new DistantTerrainPlan.Tile(x,z,size));
            parent.draw(tile,0,0);
            // Centre a second camera on the actual join with the western neighbour.
            var west = mesher.build(new DistantTerrainPlan.Tile(x-size,z,size));
            coarseJoin.draw(west,-size/2,0);
            coarseJoin.draw(tile,size/2,0);
            mixedJoin.draw(west,-size/2,0);
            for (int i=0; i<size; i+=size/2) for (int j=0; j<size; j+=size/2) {
                var sub = mesher.build(new DistantTerrainPlan.Tile(x+i,z+j,size/2));
                children.draw(sub,i,j);
                if (i==0) mixedJoin.draw(sub,size/2,j);
            }
            ImageIO.write(parent.image,"png",output.resolve("parent-"+size+".png").toFile());
            ImageIO.write(children.image,"png",output.resolve("children-"+size+".png").toFile());
            ImageIO.write(coarseJoin.image,"png",output.resolve("coarse-join-"+size+".png").toFile());
            ImageIO.write(mixedJoin.image,"png",output.resolve("mixed-join-"+size+".png").toFile());
            parent.compare(children);
            coarseJoin.compare(mixedJoin);
        }
    }

    @Test void imageChecksCatchRemovedTrianglesAndPaletteCorruption() {
        var tile = new DistantTerrainMesher(new Terrain(748291,5),List.of())
                .build(new DistantTerrainPlan.Tile(-64,-768,64));
        View expected=new View(64), hole=new View(64), changed=new View(64);
        expected.draw(tile,0,0);
        hole.draw(new MeshData(tile.vertices(),Arrays.copyOfRange(tile.indices(),6,tile.indices().length)),0,0);
        assertThrows(AssertionError.class, () -> expected.compare(hole));
        float[] v=tile.vertices().clone();
        for (int i=6;i<v.length;i+=9) { v[i]=1; v[i+1]=0; v[i+2]=1; }
        changed.draw(new MeshData(v,tile.indices()),0,0);
        assertThrows(AssertionError.class, () -> expected.compare(changed));
    }

    /** Looking down toward -Z. Project one world unit to four pixels and pitch
     * the camera so the top planes and the exposed vertical spans both register. */
    private static final class Profile {
        static final int WIDTH = 128, HEIGHT = (Terrain.MAX_Y+1-Terrain.MIN_Y)*4;
        final BufferedImage image = new BufferedImage(WIDTH,HEIGHT,BufferedImage.TYPE_INT_ARGB);
        final int[] skyline = new int[WIDTH];

        private static float y(float[] v,int i,int oz) {
            return (v[i+1]-Terrain.MIN_Y)*4 - (v[i+2]+oz)*1.5f;
        }

        void draw(MeshData mesh,int ox,int oz,boolean sides) {
            int[] indices = mesh.indices();
            float[] v = mesh.vertices();
            for (int i=0; i<indices.length; i+=3) {
                int a=indices[i]*9, b=indices[i+1]*9, c=indices[i+2]*9;
                if (v[a+4] <= 0 && !(sides && v[a+5] > 0)) continue;
                float x0=4*(ox+v[a]), y0=y(v,a,oz);
                float ux=4*(v[b]-v[a]), uy=y(v,b,oz)-y0;
                float vx=4*(v[c]-v[a]), vy=y(v,c,oz)-y0;
                float area=ux*vy-uy*vx;
                if (area==0) continue;
                int color=0xff000000;
                for (int k=0;k<3;k++) color |= Math.round(255*v[a+6+k]) << (16-8*k);
                int x1=(int)(x0+Math.max(0,Math.max(ux,vx)));
                int y1=(int)Math.ceil(y0+Math.max(0,Math.max(uy,vy)));
                for (int x=(int)(x0+Math.min(0,Math.min(ux,vx))); x<x1; x++)
                    for (int y=Math.max(0,(int)(y0+Math.min(0,Math.min(uy,vy)))); y<y1; y++) {
                        float dx=x+.5f-x0, dy=y+.5f-y0;
                        float u=(dx*vy-dy*vx)/area, w=(ux*dy-uy*dx)/area;
                        if (u < -1e-5 || w < -1e-5 || u+w > 1.00001) continue;
                        image.setRGB(x,HEIGHT-1-y,color);
                        skyline[x] = Math.max(skyline[x],y+1);
                    }
            }
        }

        void check() {
            for (int x=0;x<WIDTH;x++) {
                assertTrue(skyline[x]>0);
                for (int y=0;y<skyline[x];y++)
                    if (image.getRGB(x,HEIGHT-1-y)==0) fail("Uncovered profile at "+x+","+y);
            }
        }

        BufferedImage transition(Profile child,double fade) {
            var frame = new BufferedImage(WIDTH,HEIGHT,BufferedImage.TYPE_INT_ARGB);
            for (int x=0;x<WIDTH;x++) for (int y=0;y<HEIGHT;y++) {
                double d = Math.sin(x*12.9898+y*78.233)*43758.5453;
                var source = d-Math.floor(d)<fade ? child : this;
                int pixel = source.image.getRGB(x,HEIGHT-1-y);
                if (y<Math.min(skyline[x],child.skyline[x]) && pixel==0)
                    fail("Transition lost shared coverage");
                frame.setRGB(x,HEIGHT-1-y,pixel);
            }
            return frame;
        }
    }

    @Test void v6ObliqueProfilesAndTransitionFrames() throws Exception {
        var terrain = Terrain.detailed(748291,8,dev.jayms.net.AlpineSettings.Season.WINTER);
        var mesher = new DistantTerrainMesher(terrain,List.of());
        var tile = mesher.build(new DistantTerrainPlan.Tile(32,-480,32));
        var parent = new Profile();
        parent.draw(tile,0,0,true);
        parent.check();
        var children = new Profile();
        for (int i=0;i<32;i+=16) for (int j=0;j<32;j+=16) {
            var child = mesher.build(new DistantTerrainPlan.Tile(32+i,-480+j,16));
            children.draw(child,i,j,true);
        }
        children.check();
        double error=0;
        for (int x=0;x<Profile.WIDTH;x++)
            error+=Math.abs(parent.skyline[x]-children.skyline[x])/4.;
        assertTrue(error/Profile.WIDTH<3);
        Path output = Files.createDirectories(Path.of("target","terrain-qa"));
        for (int f=0;f<=4;f++)
            ImageIO.write(parent.transition(children,f*.25),"png",output.resolve("mixed-join-v6-fade-"+f+".png").toFile());
        var hole = new Profile();
        hole.draw(tile,0,0,false);
        assertThrows(AssertionError.class,hole::check);
        assertThrows(AssertionError.class,()->children.transition(hole,.5));
    }

    @Test void v6FractionalSurfacesAndEditsSurviveSimplification() {
        var terrain = Terrain.detailed(748291,8,dev.jayms.net.AlpineSettings.Season.WINTER);
        var mesher = new DistantTerrainMesher(terrain,List.of());
        var cap = TerrainPalette.coverage(terrain,56,-480,1);
        assertEquals(213.75f,cap.top());
        assertEquals(dev.jayms.net.Blocks.SNOW,cap.material());
        for (int step=1;step<=64;step*=2) {
            int size=16*step;
            var mesh=mesher.build(new DistantTerrainPlan.Tile(Math.floorDiv(56,size)*size,
                    Math.floorDiv(-480,size)*size,size));
            float[] v=mesh.vertices();
            for (int i=6;i<v.length;i+=9)
                if (v[i]==.6f && v[i+1]==.4f && v[i+2]==.7f) fail("Unresolved PARTIAL colour");
        }
        var cut = new dev.jayms.net.Protocol.Edit(56,213,-480,0,2,0,2,0);
        var data = new DistantTerrainMesher(terrain,List.of(cut))
                .build(new DistantTerrainPlan.Tile(48,-480,16));
        boolean lowered = false;
        float[] v=data.vertices();
        for (int i=0;i<v.length;i+=9)
            if (v[i]==8 && v[i+1]==213.5f && v[i+2]==0 && v[i+4]==1) lowered=true;
        assertTrue(lowered);
        assertTrue(DistantTerrainRenderer.fullDetail(false,32));
        assertTrue(DistantTerrainRenderer.fullDetail(true,39));
        assertFalse(DistantTerrainRenderer.fullDetail(true,41));
        assertFalse(DistantTerrainRenderer.fullDetail(false,39));
    }
}
