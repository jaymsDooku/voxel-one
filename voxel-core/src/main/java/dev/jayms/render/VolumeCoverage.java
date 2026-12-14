package dev.jayms.render;

/** Horizontal camera coverage and 3D bounds used when deciding whether to reuse a light volume. */
final class VolumeCoverage {
    private static final int RADIUS = 24;

    private VolumeCoverage() {}

    static boolean contains(LightVolume field, float x, float z) {
        return field != null
                && x >= field.x
                && x < field.x + field.width
                && z >= field.z
                && z < field.z + field.length;
    }

    static boolean coversNeighborhood(LightVolume field, float x, float z) {
        // Opposite corners are sufficient for an axis-aligned volume.
        return contains(field, x - RADIUS, z - RADIUS) && contains(field, x + RADIUS, z + RADIUS);
    }

    static int coveredSamples(LightVolume field, float x, float z) {
        int covered = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (contains(field, x + dx * RADIUS, z + dz * RADIUS)) covered++;
            }
        }
        return covered;
    }

    static boolean sameBounds(LightVolume current, LightVolume next) {
        return current != null
                && current.x == next.x
                && current.y == next.y
                && current.z == next.z
                && current.width == next.width
                && current.height == next.height
                && current.length == next.length;
    }
}
