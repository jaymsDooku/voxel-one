package dev.jayms.physics;

import java.util.Arrays;
import org.joml.Vector3f;

/** Water flows along +Z. One surveyed section crosses the middle of the panel. */
final class CrossingWater implements ShallowWater.Gate {
    static final int X = 5, WIDTH = 6, LENGTH = 16, SECTION = 7;
    final ShallowWater river = new ShallowWater(WIDTH, LENGTH);
    final FluidGrid rooms = new FluidGrid(3, 2, 6);
    final RainDrainage drainage = new RainDrainage(RainDrainage.Network.NONE);
    final WaterCoupler bank;
    final double initial;
    private final boolean obstruct;
    private final float[] coverage = new float[WIDTH];
    private final float[] immersed = new float[WIDTH];
    private double bottom;
    double blocked, through, exported, sedimentKg, peak, peakBlocked, peakError;

    CrossingWater(boolean obstruct) {
        this.obstruct = obstruct;
        Arrays.fill(river.depth, .3f);
        // Upstream room stands one metre higher, separated by a sealed wall.
        for (int x=0; x<3; x++) for (int z=0; z<3; z++) {
            rooms.solid[rooms.index(x,0,z)] = true;
            rooms.solid[rooms.index(x,1,z)] = z==2;
        }
        bank = new WaterCoupler(rooms, new WaterCoupler.Origin(2,1,0), river,
                new WaterCoupler.Origin(X,0,0), chunk -> true);
        bank.open = true;
        for (int z=0; z<6; z++) if (z!=2) bank.outlet(z<2 ? 2 : 1, z);
        initial = bank.totals().volume();
    }

    // Guided one-layer deck. Use physical cubes, including the small collision skin.
    private void survey(RigidBody slab) {
        Arrays.fill(coverage, 0);
        if (slab==null || !obstruct) return;
        for (var child : slab.children) {
            Vector3f center = slab.anchor(new Vector3f(child.x(),child.y(),child.z()));
            float h = child.halfSide();
            if (center.z-h > SECTION || center.z+h <= SECTION) continue;
            bottom = center.y-h;
            for (int x=0; x<WIDTH; x++)
                coverage[x] += Math.max(0, Math.min(center.x+h,X+x+1) - Math.max(center.x-h,X+x));
        }
    }

    @Override public float open(int a, float depth) {
        if (a/WIDTH != SECTION-1) return 1;
        if (depth<=0) {
            immersed[a%WIDTH] = 0;
            return 1;
        }
        double wet = Math.max(0, Math.min(depth,bottom+1) - Math.max(0,bottom));
        float area = (float)(wet * Math.min(1,coverage[a%WIDTH]));
        immersed[a%WIDTH] = area;
        return Math.max(0, 1-area/depth);
    }

    @Override public void transferred(int a, float volume) {
        if (a/WIDTH == SECTION-1) through += volume;
    }

    void step(float dt, float rain, RigidBody slab) {
        drainage.step(dt, rain*(double)dt);
        double supply = drainage.overflow(dt)/WIDTH;
        for (int x=0; x<WIDTH; x++) sedimentKg += drainage.release(bank.supply(x,supply));
        blocked = 0;
        survey(slab);
        river.step(dt,this);
        for (float area : immersed) blocked += area;
        peakBlocked = Math.max(peakBlocked,blocked);
        // Drain downstream through a weir at 0.2 m. Conserve specific momentum.
        for (int i=WIDTH*(LENGTH-1); i<river.depth.length; i++) {
            float before = river.depth[i];
            if (before<=.2f) continue;
            exported += bank.discharge(i,(before-.2f)*dt*4);
        }
        rooms.step(dt);
        bank.exchange(dt);
        peak = Math.max(peak,upstream());
        peakError = Math.max(peakError, Math.abs(error()));
    }

    double upstream() {
        double sum = 0;
        for (int i=0; i<WIDTH*SECTION; i++) sum += river.depth[i];
        return sum/(WIDTH*SECTION);
    }

    double inside(boolean high) {
        double sum = 0;
        for (int i=0; i<rooms.water.length; i++)
            if ((i/rooms.nx%rooms.nz < 2) == high) sum += rooms.water[i];
        return sum;
    }

    double error() {
        return bank.totals().volume() + drainage.stored() + exported - initial - drainage.rain();
    }
}
