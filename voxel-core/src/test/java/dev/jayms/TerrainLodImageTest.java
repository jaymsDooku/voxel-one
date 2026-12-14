package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.net.Terrain;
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
}
