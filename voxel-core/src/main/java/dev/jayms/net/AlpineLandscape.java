package dev.jayms.net;

import static dev.jayms.net.Geography.*;

/** V4 samples are independent of the pilot watershed used by V2 and V3. */
final class AlpineLandscape {
    final AlpineDrainage drainage;
    private final Geography g;
    private final AlpineSettings settings;

    AlpineLandscape(Geography g, AlpineSettings settings) {
        this(g,settings,-1);
    }

    AlpineLandscape(Geography g, AlpineSettings settings, int years) {
        drainage = new AlpineDrainage(this,years);
        this.g = g;
        this.settings = settings;
    }

    int bend(int x, int z) {
        return (int)Math.round(5 * (g.noise(x/27.,z/27.,952)-.5));
    }

    record Point(double x, double z) {}

    Point warp(double x, double z, int bands) {
        double scale = 340, weight = settings.warpStrength() * .75;
        for (int i = 0; i < bands; i++) {
            double u = x / scale, v = z / scale;
            x += (2 * g.noise(u, v, 743 + i) - 1) * weight;
            z += (2 * g.noise(u, v, 853 + i) - 1) * weight;
            scale /= 3;
            weight *= .25;
        }
        return new Point(x, z);
    }

    private final LongLruCache<Double> heights = new LongLruCache<>(32768);

    void clear() {
        heights.clear();
        drainage.clear();
    }

    double relief(int x, int z) {
        long key = ((long) x << 32) | (z & 0xffffffffL);
        Double height = heights.get(key);
        if (height == null) {
            height = raw(x, z);
            heights.put(key, height);
        }
        return height;
    }

    private double raw(int x, int z) {
        double terrace = curve((Math.max(Math.abs(x - 8), Math.abs(z - 24)) - 24) / 84.0);
        Point p = warp(x, z, 3);
        double range = curve((g.noise(p.x / 460, p.z / 720, 31) - .35) / .42);
        double scale = 156, amplitude = 1, sum = 0, total = 0;
        for (int i = 0; i < settings.octaves(); i++) {
            double ridge = 1 - Math.abs(2 * g.noise(p.x / scale, p.z / scale, 43 + i) - 1);
            sum += amplitude * ridge * ridge;
            total += amplitude;
            amplitude *= settings.persistence();
            scale /= settings.lacunarity();
        }
        double foothills = 19 + 15 * g.noise(x / 130., z / 130., 71);
        // Small divides collect sheet runoff into distinct catchments on gentle ground.
        foothills += 3 * (1 - range) * (g.noise(x / 22., z / 22., 731) - .5);
        double land = mix(26, foothills + 206 * range * sum / total, terrace);
        double marine = curve((z - g.shore(x) + 96) / 128);
        return mix(land, -6 + g.noise(x / 100., z / 100., 829) * 7, marine);
    }

    record Gradient(double dx, double dz, double curvature) {
        double slope() { return Math.hypot(dx, dz); }
    }

    static Gradient gradient(double h, double west, double east, double north, double south, int r) {
        return new Gradient((east - west) / (2 * r), (south - north) / (2 * r),
                (east + west + south + north - 4 * h) / (r * r));
    }

    private Gradient gradient(int x, int z, int r) {
        return gradient(relief(x,z), relief(x-r,z), relief(x+r,z),
                relief(x,z-r), relief(x,z+r), r);
    }

    private static boolean cliff(double slope, double regional, double geology) {
        return slope > 1.65 - geology && regional > .52 && geology > .42;
    }

    boolean rockSource(int x, int z, double dx, double dz) {
        double slope = Math.hypot(dx,dz);
        for (int step = 4; step <= 12; step += 4) {
            int u = x + (int) Math.round(step * dx / slope);
            int v = z + (int) Math.round(step * dz / slope);
            if (relief(u,v) > relief(x,z) + 3 && cliff(gradient(u,v,2).slope(),
                    gradient(u,v,10).slope(), g.noise(u / 110., v / 110., 509))) return true;
        }
        return false;
    }

    Shape shape(int x, int z, double geology) {
        Gradient near = gradient(x,z,2), far = gradient(x,z,10);
        double slope = near.slope(), regional = far.slope();
        double curvature = near.curvature * .55 + far.curvature * .45;
        Landform form = curvature < -.08 ? Landform.RIDGE :
                curvature > .08 ? Landform.HOLLOW : Landform.SLOPE;
        boolean cliff = cliff(slope, regional, geology);
        boolean scree = !cliff && regional > .6 && slope > .36 && form == Landform.HOLLOW
                && rockSource(x,z,near.dx,near.dz);
        return new Shape(near.dx, near.dz, slope, regional, curvature, form, cliff, scree);
    }

    // Resistant beds form ledges, with steeper transitions at the bed boundaries.
    static double scarp(double h, double geology) {
        double phase = h / 8 - Math.floor(h / 8);
        return h + (curve((phase - .3) / .4) - phase) * 8 * geology;
    }

    // +Z faces the sun. Approximate midday insolation by a normalized dot product.
    static double sunlight(double dx, double dz) {
        return Math.max(0, (.8 - .6 * dz) / Math.sqrt(1 + dx*dx + dz*dz));
    }

    double shadow(int x, int z, double height) {
        double barrier = 0;
        for (int d = 24; d <= 192; d *= 2)
            barrier = Math.max(barrier, relief(x-d,z) - height - .15 * d);
        return curve(barrier / 60);
    }

    Fields sample(int x, int z) {
        double geology = g.noise(x / 110., z / 110., 509);
        Shape shape = shape(x,z,geology);
        double raw = relief(x,z);
        Water water = drainage.erode(x,z,shape.cliff() ? scarp(raw, geology) : raw);
        int h = water.bed();
        boolean settlement = Math.max(Math.abs(x - 8), Math.abs(z - 24)) <= 24;
        double sun = sunlight(shape.dx(), shape.dz());
        double shadow = shadow(x,z,h);
        double climate = g.noise(x / 420., z / 420., 91);
        double warmth = .48 + .4 * climate + .18 * (sun - .8);
        double temperature = clamp(warmth - Math.max(0, h - 40) / 150.);
        double moisture = clamp(.22 + .7 * g.noise(x / 270., z / 270., 173) - shadow * .45);
        if (water.level() > h) moisture = Math.max(.65, moisture);
        if (settlement) moisture = .48;
        double fertility = settlement ? .85 : clamp(.32 + moisture - shape.slope() * .35);
        double season = switch (settings.season()) {
            case WINTER -> -24;
            case SPRING -> -6;
            case SUMMER -> 24;
            case AUTUMN -> 8;
        };
        double snowline = 84 + warmth * 65 - moisture * 12 + season;
        double treeline = Math.min(snowline - 8, 46 + warmth * 65 + moisture * 10
                + 14 * (g.noise(x / 28., z / 28., 190) - .5) - shape.regionalSlope() * 8);
        double chance = .84 * curve((treeline - h) / 22) * curve((moisture - .29) / .28)
                * curve((1.2 - shape.slope()) / .8);
        boolean bare = shape.cliff() || shape.scree();
        if (settlement || bare || water.level() > h) chance = 0;
        Zone zone = water.level() > h ? Zone.LOWLAND : bare ? Zone.BARREN : h >= snowline ? Zone.NIVAL :
                h >= treeline ? Zone.MEADOW : chance > 0 ?
                (h > treeline - 22 ? Zone.SUBALPINE : Zone.WOODLAND) : Zone.LOWLAND;
        Ecology ecology = new Ecology(zone, sun, shadow, snowline, treeline, chance);
        return new Fields(h, water.level(),
                temperature, moisture, fertility, geology, shape.cliff(), settlement, shape, ecology, water, null, null);
    }
}
