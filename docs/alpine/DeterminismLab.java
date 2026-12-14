import dev.jayms.net.*;
import java.nio.file.*;
import java.util.*;

public class DeterminismLab {
    static final int N = 32 * 32;
    static Terrain world() { return new Terrain(748291L, Terrain.ALPINE_VERSION); }
    static int x(int i) { return 32 + i % 32; }
    static int z(int i) { return -496 + i / 32; }

    record Site(Geography.Fields fields, int ground) {
        int height() { return fields.height(); }
    }
    static Site sample(Terrain t, int x, int z) {
        var f = t.fields(x, z);
        return new Site(f, t.block(x, f.height(), z));
    }
    static void check(Site expected, Site actual, int x, int z) {
        if (!expected.equals(actual))
            throw new AssertionError(x + "," + z + " expected " + expected + " got " + actual);
    }

    // Return heights in coordinate order, even when visiting in a different order.
    static int[] pass(List<Integer> order, Site[] reference) {
        Terrain t = world();
        int[] heights = new int[N];
        for (int i : order) {
            Site s = sample(t, x(i), z(i));
            if (reference[i] == null) reference[i] = s;
            check(reference[i], s, x(i), z(i));
            heights[i] = s.height();
        }
        return heights;
    }

    // Approach the same strip from each chunk. The first sampler extends
    // one column past its own edge. The second starts at local zero.
    static String seam(boolean east, Site[] reference) {
        Terrain a = world(), b = world();
        StringJoiner rows = new StringJoiner(",", "[", "]");
        for (int i = 0; i < 32; i++) {
            int u = east ? 2 : -31;
            int v = east ? 3 : -30;
            int along = (east ? -496 : 32) + i;
            int end = 16 * u + 15, start = 16 * v;
            Site left = east ? sample(a, end, along) : sample(a, along, end);
            Site halo = east ? sample(a, end + 1, along) : sample(a, along, end + 1);
            Site right = east ? sample(b, start, along) : sample(b, along, start);
            int j = east ? i * 32 + 16 : 16 * 32 + i;
            check(reference[j - (east ? 1 : 32)], left, east ? end : along, east ? along : end);
            check(reference[j], halo, x(j), z(j));
            check(halo, right, x(j), z(j));
            rows.add(Arrays.toString(new int[]{left.height(), halo.height(), right.height()}));
        }
        return rows.toString();
    }

    static long time(Terrain t, int[] expected) {
        int[] result = new int[N];
        long begin = System.nanoTime();
        for (int i = 0; i < N; i++) result[i] = t.column(x(i), z(i)).height();
        long elapsed = System.nanoTime() - begin;
        if (!Arrays.equals(result, expected)) throw new AssertionError("Column heights changed");
        return elapsed;
    }
    public static void main(String[] args) throws Exception {
        var order = new ArrayList<Integer>();
        for (int i = 0; i < N; i++) order.add(i);
        Site[] reference = new Site[N];
        int[] forward = pass(order, reference);
        Collections.reverse(order);
        int[] reverse = pass(order, reference);
        Collections.shuffle(order, new Random(42));
        int[] shuffled = pass(order, reference);
        String east = seam(true, reference), south = seam(false, reference);

        Terrain t = world();
        long[] cold = new long[7], warm = new long[7];
        for (int i = -3; i < cold.length; i++) {
            t.clearCaches();
            long first = time(t, forward), repeat = time(t, forward);
            if (i >= 0) {
                cold[i] = first;
                warm[i] = repeat;
            }
        }
        String data = Arrays.deepToString(new Object[]{forward, reverse, shuffled,
            new String[]{east, south}, cold, warm});
        System.out.println("1024 sites, 3 orders, 64 seam checks passed");
        System.out.println("Nanoseconds per pass, cleared then cached");
        System.out.println(Arrays.toString(cold));
        System.out.println(Arrays.toString(warm));
        Files.writeString(Path.of(args[0]), Files.readString(Path.of("determinism.html"))
            .replace("/*DATA*/", data));
    }
}
