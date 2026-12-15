package dev.jayms;

import java.util.Arrays;

/** Worker scratch. Arrays are indexed in X,Y,Z order within each level, X fastest. */
final class VoxelBrick {
    static final int ROOT = 584;
    private static final int[] FIRST = {0,512,576,ROOT};
    final int[] material = new int[ROOT+1];
    final byte[] mask = new byte[ROOT+1];
    final boolean[] protectedShape = new boolean[ROOT+1];
    final int[] cut = new int[512];
    private final short[] occupied = new short[ROOT+1];
    private final boolean[] uniform = new boolean[ROOT+1];

    static int index(int x, int y, int z) {
        return x + 8*y + 64*z;
    }

    private static int node(int level, int x, int y, int z) {
        int n = 8 >> level;
        return FIRST[level] + x + n*(y+n*z);
    }

    // A second transition along an axis is a gap or isolated span. Freeze
    // the line, including any air on either side of a thin projection.
    private void protectSpans(int start,int stride) {
        int transitions = 0;
        for (int j=1;j<8;j++) {
            int i = start+j*stride;
            if ((material[i]==0)!=(material[i-stride]==0) && ++transitions==2) {
                for (int k=0;k<8;k++) protectedShape[start+k*stride] = true;
                return;
            }
        }
    }

    void select(int step, int[] counts) {
        for (int a=0;a<8;a++) for (int b=0;b<8;b++) {
            protectSpans(index(0,a,b),1);
            protectSpans(index(a,0,b),8);
            protectSpans(index(a,b,0),64);
        }
        for (int i=0;i<512;i++) {
            occupied[i] = (short)(material[i] == 0 ? 0 : 1);
            uniform[i] = true;
        }
        int[] children = new int[8];
        for (int level=1;level<=3;level++) {
            int n = 8 >> level;
            for (int z=0;z<n;z++) for (int y=0;y<n;y++) for (int x=0;x<n;x++) {
                int p = node(level,x,y,z);
                int best = 0;
                uniform[p] = true;
                for (int k=0;k<8;k++) {
                    int c = node(level-1,2*x+(k&1),2*y+((k>>1)&1),2*z+(k>>2));
                    children[k] = c;
                    uniform[p] &= uniform[c] && material[c] == material[children[0]];
                    protectedShape[p] |= protectedShape[c];
                    if (occupied[c] == 0) continue;
                    mask[p] |= (byte)(1<<k);
                    occupied[p] += occupied[c];
                    // Weighted child vote, with the first material to reach the final weight winning ties.
                    int weight = 0;
                    for (int j=0;j<=k;j++)
                        if (material[children[j]] == material[c]) weight += occupied[children[j]];
                    if (weight > best) {
                        best = weight;
                        material[p] = material[c];
                    }
                }
            }
        }
        visit(3,0,0,0,step,counts);
    }

    private void visit(int level,int x,int y,int z,int step,int[] counts) {
        int i = node(level,x,y,z), side = 1<<level;
        if (occupied[i] == 0) return;
        // Homogeneous mass can always collapse. Keep authored silhouettes and
        // every underground air sample exact, even if a portal spans two bricks.
        if (!uniform[i] && (side > step || protectedShape[i])) {
            counts[4]++;
            for (int k=0;k<8;k++) if ((mask[i] & (1<<k))!=0)
                visit(level-1,2*x+(k&1),2*y+((k>>1)&1),2*z+(k>>2),step,counts);
            return;
        }
        if (2*occupied[i] < side*side*side) return;
        counts[level]++;
        for (int b=y*side;b<(y+1)*side;b++) for (int c=z*side;c<(z+1)*side;c++) {
            int start = index(x*side,b,c);
            Arrays.fill(cut,start,start+side,material[i]);
        }
    }
}
