package dev.jayms.net;

import static dev.jayms.net.Geography.SEA_LEVEL;

/**
 * A cardinal drainage lattice. Each edge descends strictly, so upstream walks
 * never cycle. The runoff horizon is at least the channel threshold: even when
 * a distant source ages out, the intervening cells keep a stream connected.
 * Access is serialized by Geography.fields.
 */
final class AlpineDrainage {
    static final int STEP = 8, THRESHOLD = 23;
    private static final int[] DX = {STEP, 0, -STEP, 0}, DZ = {0, STEP, 0, -STEP};
    private final AlpineLandscape land;
    private final LongLruCache<Cell> cells = new LongLruCache<>(16384);

    AlpineDrainage(AlpineLandscape land) {
        this.land = land;
    }

    void clear() { cells.clear(); }

    static final class Cell {
        final int x, z, tx, tz;
        final double height, drop;
        private int flow;
        private double sediment = -1;

        Cell(int x, int z, int tx, int tz, double height, double drop) {
            this.x = x;
            this.z = z;
            this.tx = tx;
            this.tz = tz;
            this.height = height;
            this.drop = drop;
        }

        boolean drainsTo(int u, int v) {
            return drop > 0 && tx == u && tz == v;
        }

        int level() {
            return Math.max(SEA_LEVEL, (int) Math.floor(height) - 1);
        }
    }

    private static boolean protectedSite(int x, int z) {
        return Math.max(Math.abs(x - 8), Math.abs(z - 24)) <= 32;
    }

    Cell cell(int x, int z) {
        long key = ((long) x << 32) | (z & 0xffffffffL);
        Cell found = cells.get(key);
        if (found != null) return found;
        double h = land.relief(x,z), low = h;
        int tx = x, tz = z;
        if (h > SEA_LEVEL && !protectedSite(x,z)) {
            for (int i = 0; i < 4; i++) {
                int u = x + DX[i], v = z + DZ[i];
                double neighbor = land.relief(u,v);
                if (neighbor < low && !protectedSite(u,v)) {
                    low = neighbor;
                    tx = u;
                    tz = v;
                }
            }
        }
        Cell result = new Cell(x,z,tx,tz,h,h-low);
        cells.put(key,result);
        return result;
    }

    int flow(Cell c) {
        if (c.flow == 0) c.flow = upstream(c, THRESHOLD);
        return c.flow;
    }

    private int upstream(Cell c, int remaining) {
        int sum = 1;
        if (remaining > 0) {
            for (int i = 0; i < 4; i++) {
                Cell source = cell(c.x + DX[i], c.z + DZ[i]);
                if (source.drainsTo(c.x,c.z)) sum += upstream(source,remaining-1);
            }
        }
        return sum;
    }

    // Single transport step. The next cell deposits the excess over its carrying capacity.
    double incision(Cell c) {
        return flow(c) < THRESHOLD ? 0 : Math.min(5, Math.sqrt(flow(c) * c.drop / STEP));
    }

    double deposit(Cell c) {
        if (c.sediment >= 0) return c.sediment;
        double incoming = 0;
        for (int i = 0; i < 4; i++) {
            Cell source = cell(c.x + DX[i], c.z + DZ[i]);
            if (source.drainsTo(c.x,c.z)) incoming += incision(source);
        }
        return c.sediment = Math.min(2, Math.max(0, incoming - incision(c)));
    }

    record Channel(int water, int toe, int bed, int flow, double incision, double deposit, boolean waterfall) {}

    private Channel reach(Cell a, Cell b, int offset) {
        if (!a.drainsTo(b.x,b.z) || flow(a) < THRESHOLD) return null;
        int drop = a.level() - b.level();
        // Place the lip within the reach. Leave a level run at both ends so all
        // incoming and outgoing branches agree at the shared cell, even at a sink.
        int distance = STEP - 2;
        int progress = Math.max(0, Math.min(distance, offset - 1));
        int descent = drop >= 5 ? (progress >= distance/2 ? drop : 0) : drop * progress / distance;
        int prior = drop >= 5 ? (progress > distance/2 ? drop : 0) :
                drop * Math.max(0,progress-1) / distance;
        int water = a.level() - prior;
        double cut = incision(a), fill = deposit(a);
        int bed = a.level() - descent - 3 - (int) Math.round(cut - fill);
        return new Channel(water, a.level() - descent, bed, flow(a), cut, fill, descent - prior >= 5);
    }

    // Higher discharge overtops one or both shoulders. A shallow margin
    // follows the nearest reach. At bends use the lower of two water levels.
    Channel channel(int x, int z) {
        Channel center = axis(x,z);
        if (center != null) return center;
        Channel margin = null;
        for (int i = 0; i < 4; i++) {
            Channel nearby = axis(x + DX[i]/STEP, z + DZ[i]/STEP);
            if (nearby == null || nearby.flow < (i < 2 ? 36 : 54)) continue;
            if (margin == null || nearby.water < margin.water) margin = nearby;
        }
        if (margin == null) return null;
        // Halve the depth of the pool, keeping the full falling sheet above it.
        return new Channel(margin.water, margin.toe, margin.bed + (margin.toe - margin.bed) / 2,
                margin.flow, margin.incision / 2, margin.deposit / 2, false);
    }

    private Channel axis(int x, int z) {
        int rx = Math.floorMod(x, STEP), rz = Math.floorMod(z, STEP);
        if (rx != 0 && rz != 0) return null;
        Cell a = cell(x-rx, z-rz);
        if (rx == 0 && rz == 0) {
            if (flow(a) < THRESHOLD) return null;
            double cut = incision(a), fill = deposit(a);
            return new Channel(a.level(), a.level(), a.level() - 3 - (int) Math.round(cut-fill),
                    flow(a), cut, fill, false);
        }
        Cell b = cell(a.x + (rx == 0 ? 0 : STEP), a.z + (rz == 0 ? 0 : STEP));
        return a.drainsTo(b.x,b.z) ? reach(a,b,rx+rz) : reach(b,a,STEP-rx-rz);
    }

    static double transfer(double difference) {
        return Math.copySign(Math.max(0, Math.abs(difference) - 1.2) / 8, difference);
    }

    double thermal(int x, int z) {
        double h = land.relief(x,z);
        return transfer(land.relief(x-1,z)-h) + transfer(land.relief(x+1,z)-h)
                + transfer(land.relief(x,z-1)-h) + transfer(land.relief(x,z+1)-h);
    }

    Geography.Water erode(int x, int z, double surface) {
        double thermal = thermal(x,z);
        Channel stream = channel(x,z);
        if (stream != null)
            return new Geography.Water(stream.bed, stream.water, stream.flow, thermal,
                    stream.incision, stream.deposit, stream.waterfall);
        int h = (int) Math.floor(surface + thermal);
        // Raise dry lip and side banks to contain hanging water at steep steps.
        for (int i = 0; i < 4; i++) {
            Channel neighbor = channel(x + DX[i]/STEP,z + DZ[i]/STEP);
            if (neighbor != null && neighbor.water > SEA_LEVEL) h = Math.max(h,neighbor.water);
        }
        return new Geography.Water(h, h < SEA_LEVEL ? SEA_LEVEL : Terrain.MIN_Y,
                0, thermal, 0, 0, false);
    }
}
