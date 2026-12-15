package dev.jayms.net.model;

import java.io.IOException;
import java.util.Arrays;

/** Greedily merge coplanar, same-color surface faces. Interior voxels emit no triangles. */
public final class ModelMesher {
    public record Geometry(float[] vertices, int[] indices, int quads) {}

    public static final int MAX_QUADS = 8192;
    // An even-length scanline has at most size occupied/air transitions
    // including both ends. Greedy merging can only reduce the total.
    public static final int MAX_MODEL_QUADS = 3 * 32 * 32 * 32;
    private static final int[] ORDER = {0, 1, 2, 2, 3, 0};

    public record Cost(int quads, int pages, long bytes) {}

    @FunctionalInterface
    public interface PageSink {
        void accept(Geometry page) throws IOException;
    }

    /** Validate a model without allocating geometry arrays. */
    public static Cost preflight(SparseVoxelOctree tree) throws IOException {
        int n = tree.size();
        if (n < 8 || n > 32) throw new IOException("Models require 8, 16 or 32 voxels per axis");
        int count = traverse(n, tree::get, MAX_MODEL_QUADS, null);
        long floats = count * 36L, indices = count * 6L;
        return new Cost(count, (count + MAX_QUADS - 1) / MAX_QUADS, (floats + indices) * 4L);
    }

    /** Empty drafts produce zero pages. Each sink call receives independently owned arrays. */
    public static void pages(SparseVoxelOctree tree, PageSink sink) throws IOException {
        var cost = preflight(tree);
        if (cost.quads() == 0) return;
        var writer = new Writer(MAX_QUADS, sink);
        int actual = traverse(tree.size(), tree::get, cost.quads(), writer);
        if (actual != cost.quads()) throw new IOException("Model changed during meshing");
        if (writer.count != 0) sink.accept(writer.geometry());
    }

    public static Geometry mesh(SparseVoxelOctree tree) throws IOException {
        return mesh(tree.size(), tree::get);
    }

    @FunctionalInterface
    public interface VoxelSampler {
        int get(int x, int y, int z);
    }

    public static Geometry mesh(int size, VoxelSampler sampler) throws IOException {
        return mesh(size, sampler, MAX_QUADS);
    }

    public static Geometry mesh(int size, VoxelSampler sampler, int maximumQuads)
            throws IOException {
        var writer = new Writer(maximumQuads, null);
        traverse(size, sampler, maximumQuads, writer);
        return writer.geometry();
    }

    public static int count(int size, VoxelSampler sampler, int maximumQuads) throws IOException {
        return traverse(size, sampler, maximumQuads, null);
    }

    private static int traverse(int size, VoxelSampler sampler, int maximumQuads, Writer writer)
            throws IOException {
        int quads = 0;
        long[] mask = new long[size * size];
        for (int axis = 0; axis < 3; axis++) {
            int u = (axis + 1) % 3, v = (axis + 2) % 3;
            int[] cell = new int[3];
            for (int slice = -1; slice < size; slice++) {
                for (int j = 0; j < size; j++)
                    for (int i = 0; i < size; i++) {
                        cell[axis] = slice;
                        cell[u] = i;
                        cell[v] = j;
                        int a = sampler.get(cell[0], cell[1], cell[2]);
                        cell[axis]++;
                        int b = sampler.get(cell[0], cell[1], cell[2]);
                        mask[i + j * size] =
                                a != 0 && b == 0 && slice >= 0
                                        ? ((a & 0xffffffffL) << 1) | 1
                                        : a == 0 && b != 0 && slice + 1 < size
                                                ? (b & 0xffffffffL) << 1
                                                : 0;
                    }
                for (int j = 0; j < size; j++)
                    for (int i = 0; i < size; ) {
                        long key = mask[i + j * size];
                        if (key == 0) {
                            i++;
                            continue;
                        }
                        int width = 1;
                        while (i + width < size && mask[i + width + j * size] == key) width++;
                        int height = 1;
                        outer:
                        while (j + height < size) {
                            for (int k = 0; k < width; k++)
                                if (mask[i + k + (j + height) * size] != key) break outer;
                            height++;
                        }
                        if (quads >= maximumQuads)
                            throw new IOException(
                                    "Surface exceeds "
                                            + maximumQuads
                                            + " merged faces; simplify the design");
                        if (writer != null)
                            writer.append(axis, u, v, size, slice, i, j, width, height, key);
                        quads++;
                        for (int y = 0; y < height; y++)
                            Arrays.fill(mask, (j + y) * size + i, (j + y) * size + i + width, 0);
                        i += width;
                    }
            }
        }
        return quads;
    }

    private static final class Writer {
        private final int capacity;
        private final PageSink sink;
        private int count;
        private float[] vertices = new float[36 * 128];
        private int[] indices = new int[6 * 128];

        Writer(int capacity, PageSink sink) {
            this.capacity = capacity;
            this.sink = sink;
        }

        void append(int axis, int u, int v, int size, int slice, int i, int j,
                    int width, int height, long key) throws IOException {
            if ((count + 1L) * 36 > vertices.length) {
                vertices = Arrays.copyOf(vertices, vertices.length * 2);
                indices = Arrays.copyOf(indices, indices.length * 2);
            }
            boolean positive = (key & 1) == 1;
            int color = (int) (key >>> 1);
            for (int corner = 0; corner < 4; corner++) {
                int c = positive ? corner : (4 - corner) % 4;
                int offset = count * 36 + corner * 9;
                vertices[offset + axis] = (slice + 1f) / size;
                vertices[offset + u] = (float) i / size + (c == 1 || c == 2 ? (float) width / size : 0);
                vertices[offset + v] = (float) j / size + (c >= 2 ? (float) height / size : 0);
                vertices[offset + 3] = vertices[offset + 4] = vertices[offset + 5] = 0;
                vertices[offset + 3 + axis] = positive ? 1 : -1;
                vertices[offset + 6] = ((color >>> 16) & 255) / 255f;
                vertices[offset + 7] = ((color >>> 8) & 255) / 255f;
                vertices[offset + 8] = (color & 255) / 255f;
            }
            for (int k = 0; k < 6; k++) indices[count * 6 + k] = count * 4 + ORDER[k];
            count++;
            if (sink != null && count == capacity) {
                sink.accept(geometry());
                count = 0;
            }
        }

        Geometry geometry() {
            return new Geometry(Arrays.copyOf(vertices, count * 36), Arrays.copyOf(indices, count * 6), count);
        }
    }

    private ModelMesher() {}
}
