package dev.jayms;

import dev.jayms.DistantTerrainMesher.Builder;
import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;
import java.util.*;

/** Half-step V6 terrain in the interior of a coarse tile. The perimeter stays
 * identical to the halo that adjacent workers can compute independently. */
final class RidgeCells {
    private static final int PEAKS = 16;
    // X-major quadrant offsets. Flipping the corresponding bit pairs samples.
    private static final int X = 2, Z = 1;
    private static final Face[] SIDES = {Face.LEFT,Face.RIGHT,Face.FRONT,Face.BACK};
    private final float[][] heights;
    private final float[][] split = new float[256][];
    private final int step;

    private RidgeCells(float[][] heights, int step) {
        this.heights = heights;
        this.step = step;
    }

    private record Candidate(int index, float score, float peak, int axis) {}

    static RidgeCells select(Tile tile, TerrainPalette.Coverage[][] coverage, float[][] heights,
                             DistantStructures structures, DistantVolume volume) {
        if (coverage==null || tile.step()==1) return null;
        var candidates = new ArrayList<Candidate>();
        int step = tile.step();
        for (int a=1;a<15;a++) for (int b=1;b<15;b++) {
            var cell = coverage[a][b];
            if (cell.quadrants()==null || !TerrainPalette.ground(cell.material())
                    || cell.top()!=heights[a+1][b+1] || cell.error()<.5f) continue;
            int x=a*step, z=b*step;
            if (volume.owns(x,z) || structures.touched(tile.x()+x,tile.z()+z,step)) continue;
            var candidate = candidate(a*16+b,cell,step);
            if (candidate!=null) candidates.add(candidate);
        }
        if (candidates.isEmpty()) return null;
        var result = new RidgeCells(heights,step);
        if (step>=8) result.keepPeaks(candidates,coverage);
        result.allocate(candidates,coverage);
        if (step==4 || step==8)
            for (Candidate c:candidates) result.recentre(c,coverage);
        return result;
    }

    // Retain the high points selected by the original skyline pass.
    private void keepPeaks(List<Candidate> candidates,TerrainPalette.Coverage[][] coverage) {
        candidates.sort(Comparator.comparingDouble(Candidate::peak).reversed());
        for (int i=0;i<Math.min(PEAKS,candidates.size());i++) {
            Candidate c=candidates.get(i);
            if (c.peak<=0) break;
            split[c.index]=coverage[c.index/16][c.index%16].quadrants();
        }
    }

    // Count extra top quads. A two-band split spends one, a saddle spends three.
    private void allocate(List<Candidate> candidates,TerrainPalette.Coverage[][] coverage) {
        int budget=switch(step) {
            case 2 -> 32;
            case 4 -> 56;
            case 8 -> 48;
            default -> 24;
        };
        candidates.sort(Comparator.comparingDouble(Candidate::score).reversed());
        for (Candidate c:candidates) {
            int cost=c.axis==0 ? 3 : 1;
            if (split[c.index]!=null || cost>budget) continue;
            float[] q=coverage[c.index/16][c.index%16].quadrants();
            split[c.index]=c.axis==0 ? q : bands(q,c.axis);
            budget-=cost;
            if (budget==0) break;
        }
    }

    // Each probe samples a block centred half a block beyond its quadrant
    // centre on both axes. Estimate that bias from the diagonal rise over
    // half a step. The untouched perimeter still agrees with the outer halo.
    private void recentre(Candidate c,TerrainPalette.Coverage[][] coverage) {
        int a=c.index/16,b=c.index%16;
        var cell=coverage[a][b];
        float[] q=cell.quadrants();
        float shift=(q[3]-q[0])/step;
        if (split[c.index]==null) {
            float average=(q[0]+q[1]+q[2]+q[3])*.25f;
            float grade=Math.round((average-shift)*16)/16f;
            heights[a+1][b+1]=grade;
            coverage[a][b]=cell.withGrade(grade);
        } else if (c.peak==0 && shift!=0) {
            float[] local=split[c.index];
            if (local==q) split[c.index]=local=q.clone();
            for (int i=0;i<4;i++)
                local[i]=Math.max(Terrain.MIN_Y,Math.min(Terrain.MAX_Y+1,local[i]-shift));
        }
    }

    private static Candidate candidate(int index,TerrainPalette.Coverage cell,int step) {
        float[] q=cell.quadrants();
        float error=0, high=Float.NEGATIVE_INFINITY, low=Float.POSITIVE_INFINITY;
        for (float h:q) {
            error+=Math.abs(h-cell.top());
            high=Math.max(high,h);
            low=Math.min(low,h);
        }
        float peak=step>=8 && cell.top()>=96 && cell.error()>=4 && high>cell.top()
                ? high+(high-cell.top()) : 0;
        if (peak==0 && high-low<.5f) return null;
        // A straight shoulder needs two tops. Choose the axis that loses
        // least height variation, reserving four tops for uneven saddles.
        float x=Math.abs(q[0]-q[1])+Math.abs(q[2]-q[3]);
        float z=Math.abs(q[0]-q[2])+Math.abs(q[1]-q[3]);
        float residual=Math.min(x,z);
        if (step<=8 && residual<=error*.60f)
            return new Candidate(index,error-residual,peak,x<z ? Z : X);
        return new Candidate(index,error/2,peak,0);
    }

    private static float[] bands(float[] q,int axis) {
        float[] result=new float[4];
        for (int i=0;i<4;i++) result[i]=(q[i]+q[i^axis])*.5f;
        return result;
    }

    int width(int a,int b) { return extent(a,b,X); }
    int depth(int a,int b) { return extent(a,b,Z); }

    int topVertices(int a,int b) {
        return 4*(step/width(a,b))*(step/depth(a,b));
    }

    private int extent(int a,int b,int axis) {
        if (!refined(a,b)) return step;
        float[] q=split[a*16+b];
        if (step<=8 && q[0]==q[axis] && q[3]==q[3^axis]) return step;
        return step/2;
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
        return step==2 ? sample : sample - Math.max(0,sample-heights[a+1][b+1])/16;
    }

    // When either side is split both owners compare the same two half-edges.
    // As on the ordinary grid, only the higher side emits a wall.
    void walls(Builder mesh,int a,int b,int type,boolean skirts) {
        int w=width(a,b), d=depth(a,b);
        int side=type==Blocks.GRASS ? Blocks.DIRT : type;
        for (int x=a*step;x<(a+1)*step;x+=w)
            for (int z=b*step;z<(b+1)*step;z+=d)
                for (Face face:SIDES) {
                    int dx=face.dx(), dz=face.dz();
                    int ex=x+Math.max(0,dx)*w, ez=z+Math.max(0,dz)*d;
                    int edge=dx==0 ? ez : ex;
                    if (skirts && (edge==0 || edge==16*step || edge%16!=0)) continue;
                    int width=dx==0 ? w : d;
                    // An internal edge already spans its entire matching band.
                    int size=edge%step==0 ? Math.min(width,extent(a+dx,b+dz,dx==0 ? X : Z)) : width;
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
