import dev.jayms.net.Geography;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

/** Offline domain-warp experiment. Only the ridge term of Geography.broad is sampled. */
public final class WarpLab {
    static final int X = -300, Z = -728, RADIUS = 512, STEP = 4, MAX_SHIFT = 160;
    static final int[] SCALES = {96, 192, 384};
    final Geography geography;
    final Method noise;

    WarpLab(long seed) throws Exception {
        geography = new Geography(seed, true);
        noise = Geography.class.getDeclaredMethod("noise", double.class, double.class, long.class);
        noise.setAccessible(true);
    }

    double sample(double x, double z, int scale, long salt) throws Exception {
        return (double) noise.invoke(geography, x / scale, z / scale, salt);
    }

    double ridge(int x, int z, int strength, int spacing) throws Exception {
        double u = x + strength * (2 * sample(x, z, spacing, 101) - 1);
        double v = z + strength * (2 * sample(x, z, spacing, 103) - 1);
        double folded = 1 - Math.abs(2 * sample(u, v, 290, 43) - 1);
        double t = Math.max(0, Math.min(1, (folded - .52) / .48));
        return 38 * t * t * (3 - 2 * t);
    }

    // Store exact lattice values, including a margin for lookups beyond the picture.
    void grid(StringBuilder out, int scale, long salt) throws Exception {
        int pad = RADIUS + MAX_SHIFT;
        int left = Math.floorDiv(X - pad, scale), top = Math.floorDiv(Z - pad, scale);
        int right = Math.floorDiv(X + pad, scale) + 1, bottom = Math.floorDiv(Z + pad, scale) + 1;
        out.append('"').append(scale).append('-').append(salt).append("\":[")
            .append(left).append(',').append(top).append(',').append(right - left + 1);
        for (int j = top; j <= bottom; j++)
            for (int i = left; i <= right; i++)
                out.append(',').append(sample(i * scale, j * scale, scale, salt));
        out.append(']');
    }

    void write(StringBuilder out) throws Exception {
        out.append('{');
        grid(out, 290, 43);
        for (int spacing : SCALES) {
            out.append(',');
            grid(out, spacing, 101);
            out.append(',');
            grid(out, spacing, 103);
        }
        out.append(",\"checks\":[");
        for (int strength : new int[]{0, 96}) {
            int hash = 0;
            for (int z = Z - RADIUS; z <= Z + RADIUS; z += STEP) {
                for (int x = X - RADIUS; x <= X + RADIUS; x += STEP) {
                    double y = ridge(x, z, strength, 192);
                    hash = 31 * hash + (int) Math.round(y * 1000);
                }
            }
            if (strength != 0) out.append(',');
            out.append(hash);
        }
        out.append("]}");
    }

    public static void main(String[] args) throws Exception {
        StringBuilder data = new StringBuilder("{");
        for (long seed : new long[]{748291, 748292}) {
            if (data.length() > 1) data.append(',');
            data.append('"').append(seed).append("\":");
            new WarpLab(seed).write(data);
        }
        String template = Files.readString(Path.of("warp.html"));
        String marker = "/*WARP_DATA*/ null";
        if (!template.contains(marker)) throw new IllegalStateException("Missing marker");
        Files.writeString(Path.of(args[0]), template.replace(marker, data.append('}').toString()));
    }
}
