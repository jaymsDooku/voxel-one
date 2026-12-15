package dev.jayms;

import java.util.ArrayList;
import java.util.List;

/** One complete, render-thread-owned detail replacement. */
record DetailMesh(List<Mesh> pages, long quads, long bytes, float waterHeight, boolean coarse, BrickTexture bricks, boolean opaque, boolean generated)
        implements AutoCloseable {
    static final DetailMesh EMPTY = new DetailMesh(List.of(), 0, 0, Float.NaN, false, null, false, false);

    @Override public void close() {
        pages.forEach(Mesh::close);
        if (bricks != null) bricks.close();
    }

    /** Pages stay private until all uploads have succeeded. */
    static final class Stage implements AutoCloseable {
        private final List<Mesh> pages = new ArrayList<>();
        private long quads, bytes;
        BrickTexture bricks;
        boolean generated = true;
        private boolean opaque = true;
        private float water = Float.NaN;

        void check(MeshData data) {
            if (bytes + DetailedMeshScheduler.bytes(data) > MeshDataGenerator.MAX_STAGED_BYTES)
                throw new MeshDataGenerator.BudgetExceeded(MeshDataGenerator.Limit.PAYLOAD);
        }

        void add(Mesh mesh, MeshData data) {
            if (mesh != null) pages.add(mesh);
            if (data == null) return;
            bytes += DetailedMeshScheduler.bytes(data);
            quads += data.indices().length / 6;
            if (data.surface() == null) opaque = false;
            if (data.surface() != null) for (int i = 0; i < data.vertices().length; i += 9) {
                // Surface channels from MeshDataGenerator: water has layer -2,
                // glass and ice have roughness .12. Only ordinary opaque faces qualify.
                if (data.surface()[i/3+2] == -2 || data.surface()[i/3+1] != .85f) opaque = false;
                if (data.surface()[i / 3 + 2] == -2 && data.vertices()[i + 4] > .5f) {
                    float height = data.vertices()[i + 1];
                    water = Float.isNaN(water) ? height : Math.max(water, height);
                }
            }
        }

        DetailMesh take(boolean coarse) {
            var result = new DetailMesh(List.copyOf(pages), quads, bytes, water, coarse, bricks, opaque, generated);
            bricks = null;
            pages.clear();
            return result;
        }

        @Override public void close() {
            if (bricks != null) bricks.close();
            pages.forEach(Mesh::close);
            pages.clear();
        }
    }
}
