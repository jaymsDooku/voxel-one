package dev.jayms.render;

import org.lwjgl.system.MemoryUtil;

import java.nio.IntBuffer;

/** Packs root planes followed by contiguous sky data into the integer lighting texture. */
final class LightingAtlas {
    private LightingAtlas() {}

    /** A transfer covers part of one plane or a run of complete planes. */
    static void pack(
            IntBuffer target,
            LightVolume volume,
            int[] sky,
            int width,
            int height,
            int y,
            int z,
            int rows,
            int planes) {
        int count = width * rows * planes;
        target.clear().limit(count);
        // Pooled textures can have wider rows, taller planes or a partially filled final sky plane.
        MemoryUtil.memSet(MemoryUtil.memAddress(target), 0, (long) count * Integer.BYTES);

        int depth = volume == null ? 0 : volume.length;
        int rootPlanes = Math.min(planes, Math.max(0, depth - z));
        if (rootPlanes > 0) {
            if (width == volume.width && height == volume.height) {
                target.put(volume.roots, (z * height + y) * width, rootPlanes * rows * width);
            } else {
                copyPaddedRoots(target, volume, width, y, z, rows, rootPlanes);
            }
        }
        if (rootPlanes < planes) {
            int destination = rootPlanes * rows * width;
            int firstSkyPlane = z + rootPlanes - depth;
            int source = (firstSkyPlane * height + y) * width;
            int length = Math.min(count - destination, sky.length - source);
            if (length > 0) target.position(destination).put(sky, source, length);
        }
        target.rewind();
    }

    private static void copyPaddedRoots(
            IntBuffer target, LightVolume volume, int width, int y, int z, int rows, int planes) {
        int populatedRows = Math.min(rows, volume.height - y);
        for (int plane = 0; plane < planes; plane++) {
            for (int row = 0; row < populatedRows; row++) {
                int source = ((z + plane) * volume.height + y + row) * volume.width;
                target.position((plane * rows + row) * width);
                target.put(volume.roots, source, volume.width);
            }
        }
    }
}
