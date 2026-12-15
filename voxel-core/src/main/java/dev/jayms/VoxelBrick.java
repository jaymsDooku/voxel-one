package dev.jayms;

import java.util.Arrays;
import java.util.BitSet;

/** Immutable summary of one aligned 8³ region. Local XYZ coordinates, X fastest. */
final class VoxelBrick {
    static final int ROOT = 584;
    private static final int[] FIRST = {0,512,576,ROOT};
    private static final int[] STRIDE = {1,8,64};

    // Each unordered pair of face ordinals a < b occupies bit 6*a+b.
    record Node(int occupied, int material, int votes, int mask, boolean pinned,
                int faces, int largestDirection, long connections, boolean passage) {
        float confidence() { return occupied==0 ? 1 : (float)votes/occupied; }
        float variation() { return faces==0 ? 0 : 1-(float)largestDirection/faces; }
        boolean connected(Face first, Face second) {
            int a=first.ordinal(), b=second.ordinal();
            return (connections & (1L << (6*Math.min(a,b)+Math.max(a,b))))!=0;
        }

        boolean refine(int side,int step) {
            boolean full=occupied==side*side*side;
            if (full && votes==occupied) return false;
            return side>step || pinned || passage || confidence()<.75f || variation()>.25f;
        }
    }

    private final int[] material;
    private final byte[] locks; // bit zero authored/underground, bits 1..3 protected axis spans
    private final Node[] parents;
    final int changedLeaves, rebuilt;
    Node root() { return parents[ROOT-512]; }
    static int index(int x,int y,int z) { return x+8*y+64*z; }

    static final class Input {
        final int[] material;
        final byte[] locks;
        Input(VoxelBrick previous) {
            material=previous==null ? new int[512] : previous.material.clone();
            locks=previous==null ? new byte[512] : previous.locks.clone();
        }
        void set(int i,int type,boolean pinned) {
            material[i]=type;
            locks[i]=(byte)((locks[i]&~1)|(pinned?1:0));
        }
    }

    // Copy-on-write parent references. A changed span can affect cells along
    // its three scanlines, even when their own material hasn't changed.
    VoxelBrick(Input input,VoxelBrick previous) {
        material=input.material.clone();
        locks=input.locks.clone();
        parents=previous==null ? new Node[73] : previous.parents.clone();
        for (int axis=0;axis<3;axis++) {
            int stride=STRIDE[axis];
            for (int i=0;i<512;i++) {
                if (previous!=null && (material[i]==0)==(previous.material[i]==0)) continue;
                int start=i & ~(7*stride);
                if (previous==null && i!=start) continue;
                int changes=0;
                for(int j=start+stride;j<start+8*stride;j+=stride)
                    if ((material[j]==0)!=(material[j-stride]==0)) changes++;
                int bit=2<<axis;
                for(int j=start;j<start+8*stride;j+=stride)
                    locks[j]=(byte)(changes>=2 ? locks[j]|bit : locks[j]&~bit);
            }
        }
        var dirty=new BitSet(73);
        int changed=0;
        for (int i=0;i<512;i++) {
            if (previous!=null && material[i]==previous.material[i] && locks[i]==previous.locks[i]) continue;
            changed++;
            for (int level=1;level<=3;level++)
                dirty.set(parent(level,(i&7)>>level,(i>>3&7)>>level,(i>>6)>>level));
        }
        changedLeaves=changed;
        rebuilt=dirty.cardinality();
        var scratch=new Reduction();
        for (int level=1;level<=3;level++) {
            int n=8>>level;
            for(int z=0;z<n;z++) for(int y=0;y<n;y++) for(int x=0;x<n;x++){
                int p=parent(level,x,y,z);
                if (dirty.get(p)) parents[p]=scratch.reduce(index(x<<level,y<<level,z<<level),1<<level);
            }
        }
    }

    private static int parent(int level,int x,int y,int z) {
        int n=8>>level;
        return FIRST[level]-512 + x+n*(y+n*z);
    }

    /** Reduce from exact descendant samples. Child winners alone can lose a material
     * majority, and combining face pairs alone can join unrelated air pockets. */
    private final class Reduction {
        final int[] votes=new int[256], normals=new int[6], queue=new int[512];
        final BitSet seen=new BitSet(512);

        Node reduce(int start,int side) {
            Arrays.fill(votes,0);
            Arrays.fill(normals,0);
            seen.clear();
            int occupied=0, winner=0, mask=0;
            boolean pinned=false, passage=false;
            long connections=0;
            for(int z=0;z<side;z++) for(int y=0;y<side;y++) for(int x=0;x<side;x++) {
                int i=start+index(x,y,z), type=material[i];
                pinned |= locks[i]!=0;
                if (type!=0) {
                    occupied++;
                    if (++votes[type]>votes[winner]) winner=type;
                    mask|=1<<((x*2/side)+2*(y*2/side)+4*(z*2/side));
                    continue;
                }
                if (seen.get(i)) continue;
                // Six-connected air. Count only internal solid/air interfaces so
                // a smooth plane has zero variation, regardless of brick edges.
                int head=0,tail=0,ports=0,walls=0;
                queue[tail++]=i;
                seen.set(i);
                while(head<tail) {
                    int cell=queue[head++];
                    for(int face=0;face<6;face++) {
                        int stride=STRIDE[face/2], u=((cell-start)/stride)&7;
                        boolean positive=(face&1)==0;
                        if (u==(positive?side-1:0)) {
                            ports|=1<<face;
                            continue;
                        }
                        int neighbor=cell+(positive?stride:-stride);
                        if (material[neighbor]!=0) {
                            normals[face^1]++;
                            walls|=1<<face;
                        } else if (!seen.get(neighbor)) {
                            seen.set(neighbor);
                            queue[tail++]=neighbor;
                        }
                    }
                }
                for (int a=0;a<6;a++) if ((ports&(1<<a))!=0)
                    for (int b=a+1;b<6;b++) if ((ports&(1<<b))!=0) connections|=1L<<(6*a+b);
                // Air over an open hillside is not a tunnel. A connected component
                // bounded on opposing sides and reaching two faces is a passage.
                if (Integer.bitCount(ports)>=2 && (walls & (walls>>1) & 0x15)!=0) passage=true;
            }
            int total=0,largest=0;
            for(int n:normals){total+=n;largest=Math.max(largest,n);}
            return new Node(occupied,winner,votes[winner],mask,pinned,total,largest,connections,passage);
        }
    }

    static final class Cut {
        private final int[] cells=new int[512], counts=new int[5];
        int get(int x,int y,int z) { return cells[index(x,y,z)]; }
        void count(int[] totals) { for(int i=0;i<5;i++) totals[i]+=counts[i]; }
    }

    Cut select(int step) {
        var result=new Cut();
        visit(result,3,0,0,0,step);
        return result;
    }

    private void visit(Cut out,int level,int x,int y,int z,int step) {
        if(level==0){
            int i=index(x,y,z);
            out.cells[i]=material[i];
            out.counts[0]++;
            return;
        }
        Node node=parents[parent(level,x,y,z)];
        int side=1<<level;
        if(node.occupied==0)return;
        if(node.refine(side,step)){
            out.counts[4]++;
            for(int k=0;k<8;k++)if((node.mask & (1<<k))!=0)
                visit(out,level-1,2*x+(k&1),2*y+((k>>1)&1),2*z+(k>>2),step);
            return;
        }
        if(2*node.occupied<side*side*side)return;
        out.counts[level]++;
        for(int b=y*side;b<(y+1)*side;b++)for(int c=z*side;c<(z+1)*side;c++){
            int start=index(x*side,b,c);
            Arrays.fill(out.cells,start,start+side,node.material);
        }
    }
}
