package dev.jayms.net;

import java.util.PriorityQueue;
import static dev.jayms.net.AlpineDrainage.STEP;

/**
 * Priority-flood each fixed catchment from its open rim. Opposite sides of a
 * rim still route by height in the global graph. Raising a flat by one ULP per
 * hop supplies a strictly descending potential without changing voxel levels.
 */
final class AlpineSpill {
    static final int SIZE = 12;
    private static final int SPAN = SIZE * STEP;
    private final LongLruCache<double[]> tiles = new LongLruCache<>(256);
    private final AlpineLandscape land;

    AlpineSpill(AlpineLandscape land) { this.land = land; }

    void clear() { tiles.clear(); }

    double level(int x, int z) {
        int tx = Math.floorDiv(x,SPAN), tz = Math.floorDiv(z,SPAN);
        long key = ((long)tx << 32) | (tz & 0xffffffffL);
        double[] tile = tiles.get(key);
        if (tile == null) {
            tile = new double[SIZE*SIZE];
            for (int i = 0; i < tile.length; i++) {
                int u = tx*SPAN + (i%SIZE)*STEP, v = tz*SPAN + (i/SIZE)*STEP;
                tile[i] = AlpineDrainage.protectedSite(u,v) ? Double.POSITIVE_INFINITY : land.relief(u,v);
            }
            fill(tile);
            tiles.put(key,tile);
        }
        return tile[(z-tz*SPAN)/STEP*SIZE + (x-tx*SPAN)/STEP];
    }

    static void fill(double[] levels) {
        var rim = new PriorityQueue<Integer>((a,b) -> {
            int order = Double.compare(levels[a],levels[b]);
            return order != 0 ? order : Integer.compare(a,b);
        });
        boolean[] visited = new boolean[levels.length];
        for (int i = 0; i < levels.length; i++)
            if (i%SIZE == 0 || i%SIZE == SIZE-1 || i/SIZE == 0 || i/SIZE == SIZE-1) {
                rim.add(i);
                visited[i] = true;
            }
        while (!rim.isEmpty()) {
            int i = rim.remove();
            if (!Double.isFinite(levels[i])) break;
            if (i%SIZE > 0) visit(levels,visited,rim,i,i-1);
            if (i%SIZE < SIZE-1) visit(levels,visited,rim,i,i+1);
            if (i >= SIZE) visit(levels,visited,rim,i,i-SIZE);
            if (i+SIZE < levels.length) visit(levels,visited,rim,i,i+SIZE);
        }
    }

    private static void visit(double[] levels, boolean[] seen, PriorityQueue<Integer> rim, int i, int j) {
        if (seen[j]) return;
        seen[j] = true;
        levels[j] = Math.max(levels[j],Math.nextUp(levels[i]));
        rim.add(j);
    }
}
