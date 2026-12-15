package dev.jayms;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.Terrain;
import java.util.*;

/** Single terrain worker. Entries retain local samples only, never an edit snapshot or GL object. */
final class BrickHierarchy {
    static final int LIMIT=512;
    private record Key(int x,int y,int z,boolean ground) {}
    record Stats(long cold,long reused,long leaves,long parents,long cuts,long meshes,long seams) {}
    private long cold,reused,leaves,parents,cuts,meshes,seams;
    Stats stats() { return new Stats(cold,reused,leaves,parents,cuts,meshes,seams); }

    private final Map<Key,Entry> entries=new LinkedHashMap<>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Key,Entry> eldest) { return size()>LIMIT; }
    };
    private Terrain terrain;
    private Terrain.SurfaceOverlay overlay;

    static final class Surface {
        final VoxelBrick.Cut cut;
        Surface(VoxelBrick.Cut cut) { this.cut=cut; }
    }

    // Share a total allowance instead of starving porous foliage with a small per-brick limit.
    private record Geometry(long[] neighbors,List<DistantVolume.Quad> faces) {}
    private final Map<Surface,Geometry> geometry=new LinkedHashMap<>(64,.75f,true);
    private int retainedQuads;

    // Conservative payload charge (8-byte references, excludes VM object headers).
    // Per summary: materials/locks, 73 reductions, 512 edits and four step cuts.
    // Geometry may retain a cut after eviction of the corresponding summary.
    static final long BYTE_LIMIT=LIMIT*(20480L+2560L)+32768L*40;
    private volatile long charged,peak;
    long chargedBytes() { return charged; }
    long peakBytes() { return peak; }
    private void account() {
        charged=entries.size()*20480L+geometry.size()*2560L+retainedQuads*40L;
        peak=Math.max(peak,charged);
    }

    void store(Surface surface,long[] mask,List<DistantVolume.Quad> result) {
        var old=geometry.put(surface,new Geometry(mask,List.copyOf(result)));
        retainedQuads+=result.size()-(old==null?0:old.faces.size());
        var oldest=geometry.values().iterator();
        while (retainedQuads>32768 || geometry.size()>LIMIT) {
            retainedQuads-=oldest.next().faces.size();
            oldest.remove();
        }
        account();
    }

    List<DistantVolume.Quad> lookup(Surface surface,long[] mask) {
        var prior=geometry.get(surface);
        if (prior!=null && Arrays.equals(prior.neighbors,mask)) return prior.faces;
        if (prior!=null) seams++;
        meshes++;
        return null;
    }

    static final class Entry {
        final VoxelBrick tree;
        final Edit[] edits;
        final long gaps, incoming;
        private final Surface[] levels;
        private final Object token;
        Entry(VoxelBrick tree,Edit[] edits,long gaps,long incoming,Object token,Surface[] levels) {
            this.tree=tree;
            this.edits=edits;
            this.gaps=gaps;
            this.incoming=incoming;
            this.token=token;
            this.levels=levels;
        }
    }

    Surface select(Entry entry,int step) {
        int level=Integer.numberOfTrailingZeros(step);
        if (entry.levels[level]==null) {
            entry.levels[level]=new Surface(entry.tree.select(step));
            cuts++;
        }
        return entry.levels[level];
    }

    // Recover final overrides from the current immutable mesher, including removals.
    // Comparing only this brick avoids depending on cancellation order across revisions.
    Entry sample(DistantTerrainMesher source,Terrain terrain,int x,int y,int z,int[] ground,long gapsBelow) {
        if (this.terrain!=terrain || overlay!=terrain.stressGrid()) {
            entries.clear();
            geometry.clear();
            retainedQuads=0;
            this.terrain=terrain;
            overlay=terrain.stressGrid();
        }
        // Above every local column the same authored-only brick can be used
        // independently of excavations lower in the footprint.
        if (ground!=null) {
            long roofs=0;
            boolean buried=false;
            for(int i=0;i<64;i++) if(ground[i]>=y) {
                buried=true;
                if(ground[i]<y+8) roofs|=1L<<i;
            }
            gapsBelow&=roofs;
            if(!buried)ground=null;
        }
        var key=new Key(x,y,z,ground!=null);
        Entry old=entries.get(key);
        if (old!=null && old.token==source.token && old.incoming==gapsBelow) {
            reused++;
            return old;
        }
        Edit[] edits=old!=null && old.token==source.token ? old.edits : source.overrides(x,y,z);
        var changed=new BitSet(512);
        long columns=0;
        for(int i=0;i<512;i++) {
            if (old!=null && Objects.equals(old.edits[i],edits[i])) continue;
            changed.set(i);
            columns|=1L<<((i&7)+8*(i>>6));
        }
        long gaps=old==null ? 0 : old.gaps;
        if (ground!=null) {
            if (old!=null) columns|=old.incoming^gapsBelow;
            // The roof lock can change without an edit in its own layer.
            for(int col=0;col<64;col++) if ((columns&(1L<<col))!=0) {
                int roof=ground[col]-y;
                if (roof>=0 && roof<8) changed.set(VoxelBrick.index(col&7,roof,col>>3));
            }
        }
        VoxelBrick tree=old==null?null:old.tree;
        if (!changed.isEmpty()) {
            var input=new VoxelBrick.Input(tree);
            for(int i=changed.nextSetBit(0);i>=0;i=changed.nextSetBit(i+1)) {
                Edit edit=edits[i];
                int wx=x+(i&7),wy=y+(i>>3&7),wz=z+(i>>6);
                boolean buried=ground!=null && wy<=ground[(i&7)+8*(i>>6)];
                int type=edit==null ? (buried ? terrain.cell(wx,wy,wz).topMaterial() : 0)
                        : edit.depth()==0 && edit.type()!=Blocks.LED ? edit.type() : 0;
                if (type==Blocks.WATER) return null;
                if (Blocks.isModel(type)) type=0;
                input.set(i,type,edit!=null || buried && type==0);
            }
            if (ground!=null) for(int col=0;col<64;col++) if ((columns&(1L<<col))!=0) {
                long bit=1L<<col;
                gaps&=~bit;
                for(int dy=0;dy<8 && y+dy<=ground[col];dy++) {
                    int i=VoxelBrick.index(col&7,dy,col>>3);
                    if (y+dy==ground[col] && ((gaps|gapsBelow)&bit)!=0)
                        input.set(i,input.material[i],true);
                    if (input.material[i]==0) gaps|=bit;
                }
            }
            var next=new VoxelBrick(input,tree);
            if (next.changedLeaves!=0) {
                tree=next;
                leaves+=next.changedLeaves;
                parents+=next.rebuilt;
            }
        }
        boolean same=old!=null && tree==old.tree;
        if (same) reused++;
        if (old==null) cold++;
        var entry=new Entry(tree,edits,gaps,gapsBelow,source.token,same ? old.levels : new Surface[4]);
        entries.put(key,entry);
        account();
        return entry;
    }
}
