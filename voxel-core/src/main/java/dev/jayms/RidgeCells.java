package dev.jayms;

import dev.jayms.DistantTerrainMesher.Builder;
import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.Blocks;
import java.util.*;

/** Half-step V6 terrain in the interior of a coarse tile. The perimeter stays
 * identical to the halo that adjacent workers can compute independently. */
final class RidgeCells {
    static final int LIMIT = 16;
    private static final Face[] SIDES = {Face.LEFT,Face.RIGHT,Face.FRONT,Face.BACK};
    private final float[][] heights;
    private final float[][] split = new float[256][];
    private final int step;

    private RidgeCells(float[][] heights, int step) {
        this.heights = heights;
        this.step = step;
    }

    static RidgeCells select(Tile tile, TerrainPalette.Coverage[][] coverage, float[][] heights,
                             DistantStructures structures, DistantVolume volume) {
        if (coverage==null || tile.step()<8) return null;
        record Candidate(int index, float score) {}
        var candidates = new ArrayList<Candidate>();
        int step = tile.step();
        for (int a=1;a<15;a++) for (int b=1;b<15;b++) {
            var cell = coverage[a][b];
            if (cell.quadrants()==null || cell.top()<96 || cell.error()<4 || cell.top()!=heights[a+1][b+1]) continue;
            int x=a*step, z=b*step;
            if (volume.owns(x,z) || structures.touched(tile.x()+x,tile.z()+z,step)) continue;
            // Prefer prominent high points over equally steep valley floors.
            float high = Float.NEGATIVE_INFINITY;
            for (float y : cell.quadrants()) high = Math.max(high,y);
            if (high<=cell.top()) continue;
            candidates.add(new Candidate(a*16+b,high+(high-cell.top())));
        }
        if (candidates.isEmpty()) return null;
        candidates.sort(Comparator.comparingDouble(Candidate::score).reversed());
        var result = new RidgeCells(heights,step);
        for (int i=0;i<Math.min(LIMIT,candidates.size());i++) {
            int index=candidates.get(i).index();
            result.split[index]=coverage[index/16][index%16].quadrants();
        }
        return result;
    }

    boolean refined(int a,int b) {
        return a>=0 && b>=0 && a<16 && b<16 && split[a*16+b]!=null;
    }

    float height(int x,int z) {
        int a=Math.floorDiv(x,step), b=Math.floorDiv(z,step);
        if (!refined(a,b)) return heights[a+1][b+1];
        int half = step/2;
        float sample = split[a*16+b][2*((x%step)/half)+(z%step)/half];
        // One probe represents a whole quadrant. Temper narrow spikes while
        // retaining the sampled depth of saddles between them.
        return sample - Math.max(0,sample-heights[a+1][b+1])/16;
    }

    // When either side is split both owners compare the same two half-edges.
    // As on the ordinary grid, only the higher side emits a wall.
    void walls(Builder mesh,int a,int b,int type,boolean skirts) {
        int width=refined(a,b) ? step/2 : step;
        int side=type==Blocks.GRASS ? Blocks.DIRT : type;
        for (int x=a*step;x<(a+1)*step;x+=width)
            for (int z=b*step;z<(b+1)*step;z+=width)
                for (Face face:SIDES) {
                    int dx=face.dx(), dz=face.dz();
                    int ex=x+Math.max(0,dx)*width, ez=z+Math.max(0,dz)*width;
                    int edge=dx==0 ? ez : ex;
                    if (skirts && (edge==0 || edge==16*step || edge%16!=0)) continue;
                    int size=refined(a+dx,b+dz) ? step/2 : width;
                    for (int i=0;i<width;i+=size) {
                        int u=ex+(dx==0 ? i : 0), v=ez+(dz==0 ? i : 0);
                        int nx=u+Math.min(0,dx), nz=v+Math.min(0,dz);
                        float h=height(nx-dx,nz-dz), other=height(nx,nz);
                        if (skirts) mesh.skirt(face,u,v,size,Math.min(h,other),side);
                        else if (h>other) mesh.face(face,u,other,v,dx==0 ? size : 0,h-other,dz==0 ? size : 0,side);
                    }
                }
    }
}
