package dev.jayms.render;

/** Camera-local sky coverage, including one chunk of lookahead along each moving axis. */
final class SkyCoverage {
    private static final int RADIUS = 24;
    private static final int LOOKAHEAD = 16;

    private enum Change {
        LOSS,
        SAME,
        GAIN
    }

    private SkyCoverage() {}

    static float ahead(float position, float motion) {
        if (motion > 0) return position + LOOKAHEAD;
        if (motion < 0) return position - LOOKAHEAD;
        return position;
    }

    static boolean needsUpdate(WorldSkyVisibility sky, float x, float z, float dx, float dz) {
        if (!covers(sky, x, z)) return true;
        return (dx != 0 || dz != 0) && !covers(sky, ahead(x, dx), ahead(z, dz));
    }

    static boolean covers(WorldSkyVisibility sky, float x, float z) {
        if (sky == null) return false;
        int minZ = lower(z);
        int width = upper(z) - minZ + 1;
        long full = width == 64 ? -1L : (1L << width) - 1;
        int maxX = upper(x);
        for (long column = lower(x); column <= maxX; column++) {
            if (sky.knownColumnMask((int) column, minZ, width) != full) return false;
        }
        return true;
    }

    static boolean shouldRetarget(
            WorldSkyVisibility pending,
            WorldSkyVisibility latest,
            float x,
            float z,
            float dx,
            float dz,
            boolean retargeted) {
        if (retargeted || pending == null || latest == null || pending == latest) return false;
        // The current view takes priority. Only break ties with the view ahead.
        var current = compare(pending, latest, x, z);
        if (current != Change.SAME) return current == Change.GAIN;
        return (dx != 0 || dz != 0)
                && compare(pending, latest, ahead(x, dx), ahead(z, dz)) == Change.GAIN;
    }

    static boolean losesCoverage(
            WorldSkyVisibility current, WorldSkyVisibility next, float x, float z) {
        return current != null && compare(current, next, x, z) == Change.LOSS;
    }

    private static Change compare(
            WorldSkyVisibility current, WorldSkyVisibility next, float x, float z) {
        int minZ = lower(z);
        int width = upper(z) - minZ + 1;
        int maxX = upper(x);
        Change change = Change.SAME;
        for (long column = lower(x); column <= maxX; column++) {
            long before = current.knownColumnMask((int) column, minZ, width);
            long after = next == null ? 0 : next.knownColumnMask((int) column, minZ, width);
            // A gain in one column cannot compensate for losing another.
            if ((before & ~after) != 0) return Change.LOSS;
            if (before != after) change = Change.GAIN;
        }
        return change;
    }

    private static int lower(float position) {
        return (int) Math.floor(position - RADIUS);
    }

    private static int upper(float position) {
        return (int) Math.floor(position + RADIUS);
    }
}
