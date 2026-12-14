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

    private final AlpineSpill spill;
    private final int years;
    private final LongLruCache<Geography.Water> rawWater;

    AlpineDrainage(AlpineLandscape land) {
        this(land,-1);
    }

    AlpineDrainage(AlpineLandscape land, int years) {
        this.years = years;
        rawWater = years < 0 ? null : new LongLruCache<>(32768);
        spill = years < 0 ? null : new AlpineSpill(land);
        this.land = land;
    }

    void clear() {
        cells.clear();
        if (spill != null) {
            spill.clear();
            rawWater.clear();
        }
    }

    static final class Cell {
        final int x, z, tx, tz;
        final double height, drop;
        private int flow;
        private double sediment = -1;
        private Load[] history;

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

    static boolean protectedSite(int x, int z) {
        return Math.max(Math.abs(x - 8), Math.abs(z - 24)) <= 32;
    }

    private double potential(int x, int z) {
        return spill == null || protectedSite(x,z) ? land.relief(x,z) : spill.level(x,z);
    }

    Cell cell(int x, int z) {
        long key = ((long) x << 32) | (z & 0xffffffffL);
        Cell found = cells.get(key);
        if (found != null) return found;
        double h = potential(x,z), low = h;
        int tx = x, tz = z;
        if (h > SEA_LEVEL && !protectedSite(x,z)) {
            for (int i = 0; i < 4; i++) {
                int u = x + DX[i], v = z + DZ[i];
                double neighbor = potential(u,v);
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

    record Load(double cut, double fill, double carried, double incoming) {}

    // One reach per year. Material that exceeds the local storage limit
    // continues downstream or leaves the model at a terminal outlet.
    Load load(Cell c, int t) {
        if (t == 0 || flow(c) < THRESHOLD) return EMPTY;
        if (c.history == null) c.history = new Load[years+1];
        if (c.history[t] != null) return c.history[t];
        Load previous = load(c,t-1);
        double incoming = 0;
        for (int i = 0; i < 4; i++) {
            Cell donor = cell(c.x+DX[i],c.z+DZ[i]);
            if (donor.drainsTo(c.x,c.z)) incoming += load(donor,t-1).carried;
        }
        double capacity = Math.min(1.2, Math.sqrt(flow(c)*c.drop/STEP) * .17);
        double abrasion = Math.min(5-previous.cut, Math.max(0,capacity-incoming));
        double deposit = Math.min(2-previous.fill, Math.max(0,incoming-capacity));
        return c.history[t] = new Load(previous.cut+abrasion,previous.fill+deposit,
                incoming+abrasion-deposit,incoming);
    }

    private static final Load EMPTY = new Load(0,0,0,0);

    // V4 single transport step. The next cell deposits the excess over its carrying capacity.
    double incision(Cell c) {
        if (spill != null) return load(c,years).cut;
        return flow(c) < THRESHOLD ? 0 : Math.min(5, Math.sqrt(flow(c) * c.drop / STEP));
    }

    double deposit(Cell c) {
        if (spill != null) return load(c,years).fill;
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
        if (spill != null && (rx != 0 || rz != 0)) {
            int sideX = rx > STEP/2 ? rx-STEP : rx;
            int sideZ = rz > STEP/2 ? rz-STEP : rz;
            if (Math.abs(sideZ) <= 2 && rx != 0 &&
                    onBend(x-rx,z-sideZ,rx,sideZ)) return segment(x-rx,z-sideZ,STEP,0,rx);
            if (Math.abs(sideX) <= 2 && rz != 0 &&
                    onBend(x-sideX,z-rz,rz,sideX)) return segment(x-sideX,z-rz,0,STEP,rz);
            return null;
        }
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

    // Pin both ends and rasterize both sides at each elbow for edge connectivity.
    private boolean onBend(int x, int z, int along, int side) {
        int distance = Math.min(along,STEP-along);
        if (distance < 2) return side == 0;
        int bend = land.bend(x,z);
        if (side == 0) return distance == 2 || bend == 0;
        if (Integer.signum(bend) != Integer.signum(side)) return false;
        int shift = Math.abs(side);
        // At each elbow retain both offsets so the raster path is face connected.
        return shift == Math.min(distance-1, Math.abs(bend))
                || shift == Math.min(distance-2, Math.abs(bend));
    }

    private Channel segment(int x, int z, int dx, int dz, int offset) {
        Cell a = cell(x,z), b = cell(x+dx,z+dz);
        return a.drainsTo(b.x,b.z) ? reach(a,b,offset) : reach(b,a,STEP-offset);
    }

    static double transfer(double difference) {
        return Math.copySign(Math.max(0, Math.abs(difference) - 1.2) / 8, difference);
    }

    double thermal(int x, int z) {
        double h = land.relief(x,z);
        return transfer(land.relief(x-1,z)-h) + transfer(land.relief(x+1,z)-h)
                + transfer(land.relief(x,z-1)-h) + transfer(land.relief(x,z+1)-h);
    }

    private Geography.Water unbanked(int x, int z) {
        long key = ((long)x << 32) | (z & 0xffffffffL);
        Geography.Water found = rawWater.get(key);
        if (found != null) return found;
        Channel c = channel(x,z);
        double thermal = thermal(x,z);
        if (c != null) {
            found = new Geography.Water(c.bed,c.water,c.flow,thermal,c.incision,c.deposit,c.waterfall);
        } else {
            int u = Math.floorDiv(x+STEP/2,STEP)*STEP, v = Math.floorDiv(z+STEP/2,STEP)*STEP;
            int lake = (int)Math.floor(potential(u,v))-1;
            int bed = (int)Math.floor(land.relief(x,z)+thermal);
            int level = bed < SEA_LEVEL ? SEA_LEVEL : Terrain.MIN_Y;
            if (!protectedSite(x,z) && lake > bed && lake > land.relief(u,v) && lake >= SEA_LEVEL)
                level = lake;
            found = new Geography.Water(bed,level,0,thermal,0,0,false);
        }
        rawWater.put(key,found);
        return found;
    }

    private Geography.Water banks(int x, int z, double surface) {
        Geography.Water w = unbanked(x,z);
        boolean wet = w.level() > w.bed();
        int bed = wet ? w.bed() : Math.max(SEA_LEVEL,(int)Math.floor(surface+w.thermal()));
        for (int i = 0; i < 4; i++) {
            var neighbor = unbanked(x+DX[i]/STEP,z+DZ[i]/STEP);
            if (neighbor.level() <= neighbor.bed()) continue;
            bed = wet ? Math.min(bed,neighbor.level()-1) : Math.max(bed,neighbor.level());
        }
        return new Geography.Water(bed,w.level(),w.flow(),w.thermal(),w.incision(),w.deposit(),w.waterfall());
    }

    Geography.Water erode(int x, int z, double surface) {
        if (spill != null) return banks(x,z,surface);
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
