package dev.jayms;

import dev.jayms.net.Blocks;
import dev.jayms.net.WorldVoxels;
import dev.jayms.render.MaterialTextures;
import java.util.concurrent.CancellationException;

/** Immutable GL 3.3 R32UI payload. Directory and fine arrays both use XYZ, X fastest. */
final class BrickData {
    static final int DIRECTORY = 4096, FIRST = DIRECTORY + 256, MAX_MIXED = 59;
    private final int[] words;
    private BrickData(int[] words) { this.words = words; }

    static boolean enabled() { return Boolean.getBoolean("voxel.brickTraversal"); }

    private static boolean supported(int type) {
        return Blocks.valid(type) && !Blocks.isModel(type) && !Blocks.isPiece(type)
                && type != Blocks.WATER && type != Blocks.GLASS && type != Blocks.ICE && type != Blocks.LED;
    }

    /** Null means the whole chunk must use the normal mesh fallback policy. */
    static BrickData pack(ChunkSnapshot source) {
        int mixed = 0;
        for (int i = 0; i < DIRECTORY; i++) {
            int type = source.getBlock(i&15, i>>4&15, i>>8);
            if (type == Blocks.PARTIAL) {
                if (++mixed > MAX_MIXED) return null;
            } else if (!supported(type)) return null;
        }
        int[] words = new int[FIRST + mixed * 1024];
        for (int type=1; type<256; type++) if (supported(type))
            words[DIRECTORY+type] = (WorldVoxels.color(type) & 0xffffff)
                    | (MaterialTextures.layer(type)+1) << 24;
        int next = FIRST;
        for (int i = 0; i < DIRECTORY; i++) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            int x=i&15, y=i>>4&15, z=i>>8;
            int type = source.getBlock(x,y,z);
            if (type != Blocks.PARTIAL) { words[i] = type; continue; }
            words[i] = next;
            for (int j=0; j<4096; j++) {
                int value = source.material(16*x+(j&15),16*y+(j>>4&15),16*z+(j>>8));
                if (!supported(value)) return null;
                words[next+(j>>2)] |= value << ((j&3)*8);
            }
            next += 1024;
        }
        return new BrickData(words);
    }

    int bytes() { return words.length * Integer.BYTES; }
    int[] slice(int first, int count) { return java.util.Arrays.copyOfRange(words, first, first+count); }
}
