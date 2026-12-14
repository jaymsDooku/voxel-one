import dev.jayms.net.Geography;
import dev.jayms.net.Terrain;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

/** Offline experiment only. Read V3's noise without changing the game's public API. */
public final class RidgeLab {
    private static final int Z = -728;
    private static final int START = -800;
    private static final int END = 800;

    static double fold(double n) {
        return 1 - Math.abs(2 * n - 1);
    }

    static double mask(double n) {
        double t = Math.max(0, Math.min(1, (fold(n) - .52) / .48));
        return t * t * (3 - 2 * t);
    }

    // n[0] is the original V3 band. Start with its already generated ground height.
    static int height(int ground, double[] n, int layers, double persistence) {
        double detail = 0;
        for (int i = 1; i <= layers; i++) {
            detail += Math.pow(persistence, i - 1) * (2 * fold(n[i]) - 1);
        }
        return (int) Math.round(ground + 8 * mask(n[0]) * detail);
    }

    public static void main(String[] args) throws Exception {
        Method noise = Geography.class.getDeclaredMethod("noise", double.class, double.class, long.class);
        noise.setAccessible(true);
        StringBuilder data = new StringBuilder("{");
        for (long seed : new long[]{748291, 748292}) {
            var terrain = new Terrain(seed, 3);
            var geography = new Geography(seed, true);
            if (data.length() > 1) data.append(',');
            data.append('"').append(seed).append("\":[");
            for (int x = START; x <= END; x++) {
                if (x != START) data.append(',');
                int ground = terrain.column(x, Z).height();
                data.append("\n[").append(ground);
                double[] n = new double[5];
                for (int i = 0; i < n.length; i++) {
                    double scale = 290.0 / (1 << i);
                    n[i] = (double) noise.invoke(geography, x / scale, Z / scale, 43L + i);
                    if (!(n[i] >= 0 && n[i] <= 1)) throw new AssertionError("Noise outside unit range");
                    data.append(',').append(n[i]);
                }
                if (height(ground, n, 0, .5) != ground) throw new AssertionError("Baseline changed");
                data.append(',').append(height(ground, n, 3, .5)).append(']');
            }
            data.append(']');
        }
        String template = Files.readString(Path.of("ridges.html"));
        String marker = "/*RIDGE_DATA*/ null";
        if (!template.contains(marker)) throw new IllegalStateException("Missing data marker");
        Files.writeString(Path.of(args[0]), template.replace(marker, data.append('}').toString()));
    }
}
