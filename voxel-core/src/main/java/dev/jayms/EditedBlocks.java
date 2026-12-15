package dev.jayms;

import dev.jayms.net.model.BrickVolume;
import dev.jayms.net.model.SparseVoxelOctree;
import java.util.BitSet;

/** One owner (live chunk or detached snapshot). Edits only mark blocks, never repack eagerly. */
final class EditedBlocks {
    static final int EDGE = 16;
    private final BitSet partial;
    private BrickVolume[][] cache;

    private BrickVolume.Pool pool;
    EditedBlocks(BrickVolume.Pool pool) { partial = new BitSet(); this.pool=pool; }

    void attach(BrickVolume.Pool next) {
        if (pool!=next) cache=null;
        pool=next;
    }

    private EditedBlocks(EditedBlocks source) {
        pool=source.pool;
        partial = (BitSet) source.partial.clone();
        if (source.cache == null) return;
        cache = source.cache.clone();
        for (int i = 0; i < cache.length; i++)
            if (cache[i] != null) cache[i] = cache[i].clone();
    }

    EditedBlocks snapshot() { return partial.isEmpty() ? null : new EditedBlocks(this); }

    void changed(int index, boolean fractional) {
        partial.set(index, fractional);
        if (cache != null && cache[index >>> 6] != null) cache[index >>> 6][index & 63] = null;
    }

    int read(SparseVoxelOctree root, int x, int y, int z) {
        int index = (x >>> 4) + (z & 240) + ((y & 240) << 4);
        if (!partial.get(index)) return root.get(x,y,z);
        if (cache == null) cache = new BrickVolume[64][];
        var row = cache[index >>> 6];
        if (row == null) row = cache[index >>> 6] = new BrickVolume[64];
        var packed = row[index & 63];
        if (packed == null) {
            var region = root.region(x & ~15, y & ~15, z & ~15, 16);
            packed = row[index & 63] = BrickVolume.build(16, EDGE, region::get,pool);
        }
        return packed.get(x & 15, y & 15, z & 15);
    }
}
