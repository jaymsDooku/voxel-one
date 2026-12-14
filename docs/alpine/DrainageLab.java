import dev.jayms.net.Terrain;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;

/** A bounded rainfall experiment on the Lesson 04 terrain. No game data is written. */
public final class DrainageLab {
    static final int N = 193, CELLS = N * N;
    final int[] height = new int[CELLS], water = new int[CELLS];

    DrainageLab() {
        Terrain terrain = new Terrain(748291, 3);
        for (int i = 0; i < CELLS; i++) {
            var f = terrain.fields(120 + i % N, 8 + i / N);
            height[i] = f.height();
            water[i] = f.waterLevel();
        }
    }

    boolean wet(int i) { return water[i] > height[i]; }
    boolean edge(int i) {
        return i % N == 0 || i % N == N-1 || i < N || i >= CELLS-N;
    }

    int[] route(boolean crossFlats) {
        int[] next = new int[CELLS];
        Arrays.fill(next, -1);
        var outlets = new ArrayDeque<Integer>();
        for (int i = 0; i < CELLS; i++) {
            if (!wet(i) && !edge(i)) {
                double best = 0;
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dz == 0) continue;
                        int j = i + dz * N + dx;
                        double grade = (height[i] - Math.max(water[j], height[j])) / Math.hypot(dx, dz);
                        if (grade > best) {
                            best = grade;
                            next[i] = j;
                        }
                    }
                }
            }
            if (wet(i) || edge(i) || next[i] >= 0) outlets.add(i);
        }
        // Expand backwards across level ground. Each new link points to an earlier visit.
        if (crossFlats) {
            while (!outlets.isEmpty()) {
                int i = outlets.remove();
                for (int z = Math.max(0, i/N-1); z <= Math.min(N-1, i/N+1); z++) {
                    for (int x = Math.max(0, i%N-1); x <= Math.min(N-1, i%N+1); x++) {
                        int j = z*N+x;
                        if (!wet(j) && !edge(j) && next[j] == -1
                                && height[j] == Math.max(water[i], height[i])) {
                            next[j] = i;
                            outlets.add(j);
                        }
                    }
                }
            }
        }
        return next;
    }

    int[] accumulate(int[] next) {
        int[] pending = new int[CELLS], flow = new int[CELLS];
        var ready = new ArrayDeque<Integer>();
        for (int j : next) if (j >= 0) pending[j]++;
        for (int i = 0; i < CELLS; i++) {
            if (pending[i] == 0) ready.add(i);
            flow[i] = wet(i) ? 0 : 1;
        }
        int seen = 0, rain = 0, total = 0;
        while (!ready.isEmpty()) {
            int i = ready.remove(), j = next[i];
            seen++;
            if (!wet(i)) rain++;
            if (j == -1) {
                total += flow[i];
            } else {
                if (wet(i) || edge(i) || Math.max(water[j], height[j]) > height[i]
                        || Math.abs(i%N-j%N) > 1 || Math.abs(i/N-j/N) > 1)
                    throw new AssertionError("Invalid runoff link at " + i);
                flow[j] += flow[i];
                if (--pending[j] == 0) ready.add(j);
            }
        }
        if (seen != CELLS || rain != total) throw new AssertionError("Cycle or lost runoff");
        return flow;
    }

    public static void main(String[] args) throws Exception {
        var lab = new DrainageLab();
        int[] strict = lab.route(false), flats = lab.route(true);
        String data = "[" + Arrays.toString(lab.height) + "," + Arrays.toString(lab.water)
                + "," + Arrays.toString(strict) + "," + Arrays.toString(lab.accumulate(strict))
                + "," + Arrays.toString(flats) + "," + Arrays.toString(lab.accumulate(flats)) + "]";
        String html = Files.readString(Path.of("drainage.html"));
        if (!html.contains("/*RUNOFF*/ null")) throw new IllegalStateException("Missing samples");
        Files.writeString(Path.of(args[0]), html.replace("/*RUNOFF*/ null", data));
    }
}
