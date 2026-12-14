package dev.jayms.render;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import dev.jayms.render.ClusteredLights.Light;

import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/** Reusable CPU staging data for the clustered-light lookup in voxel.frag. */
final class LightGrid {
    static final int WIDTH = 12, HEIGHT = 16, DEPTH = 12;
    static final int CELL_COUNT = WIDTH * HEIGHT * DEPTH;
    static final int MAX_LIGHTS = 256;
    static final int FLOATS_PER_LIGHT = 8;
    private static final int CELL_SIZE = 8;
    private static final int HALF_CELL = CELL_SIZE / 2;
    private static final int LIGHTS_PER_CELL = 32;
    private static final int RADIUS = 12;
    static final int MIN_Y = -32;
    static final int HALF_WIDTH = WIDTH * CELL_SIZE / 2;
    // Capture lights just beyond the grid when their spheres can reach an edge cell.
    static final int CAPTURE_RADIUS = HALF_WIDTH + RADIUS;
    static final int CAPTURE_MIN_Y = MIN_Y - RADIUS;
    static final int CAPTURE_MAX_Y = MIN_Y + HEIGHT * CELL_SIZE + RADIUS;

    // Each pair in the RG32I texture points to a contiguous run of indices.
    final int[] ranges = new int[CELL_COUNT * 2];
    final int[] indices = new int[CELL_COUNT * LIGHTS_PER_CELL];
    final float[] lightData = new float[MAX_LIGHTS * FLOATS_PER_LIGHT];
    private final ArrayList<Light> lights = new ArrayList<>(MAX_LIGHTS);
    private int centerX, centerZ, indexCount;
    private int baseY = MIN_Y;

    void reset(int centerX, int centerZ) {
        reset(centerX, centerZ, MIN_Y);
    }

    void reset(int centerX, int centerZ, int baseY) {
        this.baseY = baseY;
        this.centerX = centerX;
        this.centerZ = centerZ;
        lights.clear();
        indexCount = 0;
    }

    boolean full() {
        return lights.size() == MAX_LIGHTS;
    }

    boolean empty() {
        return lights.isEmpty();
    }

    int indexCount() {
        return indexCount;
    }

    List<Light> snapshot() {
        return List.copyOf(lights);
    }

    void capture(Protocol.Edit edit) {
        if (Blocks.material(edit.type()) != Blocks.LED || full()) return;
        float side = edit.size();
        float x = edit.x() + (edit.ix() + .5f) * side;
        float y = edit.y() + (edit.iy() + .5f) * side;
        float z = edit.z() + (edit.iz() + .5f) * side;
        if (x < centerX - CAPTURE_RADIUS
                || x > centerX + CAPTURE_RADIUS
                || y < baseY - RADIUS
                || y > baseY + HEIGHT * CELL_SIZE + RADIUS
                || z < centerZ - CAPTURE_RADIUS
                || z > centerZ + CAPTURE_RADIUS) return;
        int rgb = edit.color();
        Vector3f color =
                new Vector3f((rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f);
        // Two RGBA32F texels per light: position and radius, then color and padding.
        int offset = lights.size() * FLOATS_PER_LIGHT;
        lightData[offset] = x;
        lightData[offset + 1] = y;
        lightData[offset + 2] = z;
        lightData[offset + 3] = RADIUS;
        lightData[offset + 4] = color.x;
        lightData[offset + 5] = color.y;
        lightData[offset + 6] = color.z;
        lightData[offset + 7] = 0;
        lights.add(new Light(new Vector3f(x, y, z), color, RADIUS));
    }

    /** Append one cell in texture order, keeping the first 32 overlapping lights. */
    void buildCell(int cell) {
        int x = centerX - HALF_WIDTH + (cell % WIDTH) * CELL_SIZE + HALF_CELL;
        int y = baseY + (cell / WIDTH % HEIGHT) * CELL_SIZE + HALF_CELL;
        int z = centerZ - HALF_WIDTH + (cell / (WIDTH * HEIGHT)) * CELL_SIZE + HALF_CELL;
        int start = indexCount;
        for (int id = 0; id < lights.size() && indexCount - start < LIGHTS_PER_CELL; id++) {
            Light light = lights.get(id);
            Vector3f p = light.position();
            float dx = distanceToCell(p.x, x);
            float dy = distanceToCell(p.y, y);
            float dz = distanceToCell(p.z, z);
            if (dx * dx + dy * dy + dz * dz < light.radius() * light.radius())
                indices[indexCount++] = id;
        }
        ranges[cell * 2] = start;
        ranges[cell * 2 + 1] = indexCount - start;
    }

    private static float distanceToCell(float position, int center) {
        return Math.max(0, Math.abs(position - center) - HALF_CELL);
    }

    int uploadFloats() {
        // Keep a nonzero upload even when the grid references no lights.
        return Math.max(1, lights.size()) * FLOATS_PER_LIGHT;
    }
}
