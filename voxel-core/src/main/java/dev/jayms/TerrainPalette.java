package dev.jayms;

import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;

/** Surface colours only. Underlying materials, drops and collisions remain discrete. */
final class TerrainPalette {
    private static final float[][] COLORS = new float[Blocks.PARTIAL][];
    static {
        for (int id = 0; id < COLORS.length; id++)
            if (Blocks.valid(id)) COLORS[id] = Blocks.color(id);
    }

    static boolean ground(int type) {
        return type >= Blocks.GRASS && type <= Blocks.SNOW
                || type == Blocks.FIRN || type == Blocks.ICE || geology(type);
    }

    static boolean geology(int type) {
        return type >= Blocks.GRANITE && type <= Blocks.GRAVEL;
    }

    /** Keep the central material dominant and feather each corner toward its two neighbours. */
    static void blend(float[] vertices, int offset, int type, int a, int b) {
        if (!ground(type)) return;
        var own = COLORS[type];
        var first = ground(a) ? COLORS[a] : own;
        var second = ground(b) ? COLORS[b] : own;
        for (int j = 0; j < 3; j++)
            vertices[offset+j] = .6f * own[j] + .2f * (first[j] + second[j]);
    }

    /** Four quadrants plus the centre. At step two the four samples exhaust the footprint. */
    static int[] samples(Terrain terrain, int x, int z, int step) {
        int[] result = new int[step == 2 ? 4 : 5];
        for (int i = 0; i < result.length; i++) {
            float[] corners = Face.TOP.vertices();
            int a = x + (i == 4 ? step / 2 : step / 4 + (int)corners[i*3] * (step / 2));
            int b = z + (i == 4 ? step / 2 : step / 4 + (int)corners[i*3+2] * (step / 2));
            result[i] = terrain.cell(a, terrain.surfaceHeight(a, b), b).topMaterial();
        }
        return result;
    }

    /** Plurality with ties favouring the centre, then a stable corner. */
    static int majority(int[] samples) {
        int best = 0, count = 0;
        for (int i = samples.length-1; i >= 0; i--) {
            int n = 0;
            for (int type : samples) if (type == samples[i]) n++;
            if (n > count) { best = samples[i]; count = n; }
        }
        return best;
    }

    static void accent(float[] vertices, int base, int type, int[] samples) {
        if (!ground(type)) return;
        for (int i = 0; i < samples.length; i++) {
            if (samples[i] == type || !geology(samples[i])) continue;
            // Place the inclusion in its sampled quadrant. Central outcrops use one corner.
            System.arraycopy(COLORS[samples[i]], 0, vertices, base + (i % 4) * 9 + 6, 3);
        }
    }

    private TerrainPalette() {}
}
