package dev.jayms.net;

import dev.jayms.net.model.SparseVoxelOctree;

/**
 * Immutable generated block. A stack is four material bytes, bottom first.
 * Flat cells share a stack across the footprint, mixed faces use one per subcolumn.
 * Coordinates inside the block are sixteenths, with half-open intervals.
 */
public final class TerrainCell {
    private static final TerrainCell[] FULL = new TerrainCell[Blocks.PARTIAL];
    static {
        for (int i = 0; i < FULL.length; i++) FULL[i] = new TerrainCell(i, i * 0x01010101, null);
    }

    private final int type, stack;
    private final int[] columns;

    private TerrainCell(int type, int stack, int[] columns) {
        this.type = type;
        this.stack = stack;
        this.columns = columns;
    }

    public static TerrainCell full(int type) { return FULL[type]; }

    /** Takes ownership of sixteen packed quarter stacks. */
    static TerrainCell columns(int[] stacks) {
        for (int s : stacks)
            if (s != stacks[0]) return new TerrainCell(Blocks.PARTIAL,0,stacks);
        return stack(stacks[0]);
    }

    static TerrainCell stack(int stack) {
        int bottom = stack & 255;
        return stack == bottom * 0x01010101 ? full(bottom) : new TerrainCell(Blocks.PARTIAL, stack, null);
    }

    /** Uniform material or Blocks.PARTIAL. */
    public int type() { return type; }
    public boolean flat() { return columns == null; }

    private int stackAt(int sx, int sz) {
        if ((sx | sz) < 0 || sx >= 16 || sz >= 16) throw new IndexOutOfBoundsException();
        return flat() ? stack : columns[sx / 4 + 4 * (sz / 4)];
    }

    public int material(int sx, int sy, int sz) {
        if (sy < 0 || sy >= 16) throw new IndexOutOfBoundsException();
        return stackAt(sx, sz) >>> (8 * (sy / 4)) & 255;
    }

    /** Local top plane, zero for an empty subcolumn. */
    public int height(int sx, int sz) {
        return 16 - 4 * (Integer.numberOfLeadingZeros(stackAt(sx, sz)) / 8);
    }

    /** Representative visible material for simplified surfaces, never the PARTIAL marker. */
    public int topMaterial() {
        if (type != Blocks.PARTIAL) return type;
        int h = height(8,8);
        return h == 0 ? Blocks.AIR : material(8,h-1,8);
    }

    public int height() {
        if (flat()) return height(0,0);
        int highest = 0;
        for (int x = 0; x < 16; x += 4)
            for (int z = 0; z < 16; z += 4)
                highest = Math.max(highest, height(x,z));
        return highest;
    }

    /** Fill a previously empty block of an octree, coalescing runs of the same material. */
    public void fill(SparseVoxelOctree tree, int x, int y, int z) {
        int width = flat() ? 16 : 4;
        for (int u = 0; u < 16; u += width)
            for (int v = 0; v < 16; v += width) {
                for (int bottom = 0; bottom < 16;) {
                    int material = material(u, bottom, v), top = bottom + 4;
                    while (top < 16 && material(u, top, v) == material) top += 4;
                    if (material != Blocks.AIR)
                        tree.fill(x+u,y+bottom,z+v,x+u+width,y+top,z+v+width,WorldVoxels.encode(material));
                    bottom = top;
                }
            }
    }
}
