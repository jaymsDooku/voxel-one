package dev.jayms.net;

import static dev.jayms.net.Geography.*;

/** V4 samples are independent of the pilot watershed used by V2 and V3. */
final class AlpineLandscape {
    private final Geography g;
    private final AlpineSettings settings;

    AlpineLandscape(Geography g, AlpineSettings settings) {
        this.g = g;
        this.settings = settings;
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

    Shape shape(int x, int z, double geology) {
        Gradient near = gradient(x,z,2), far = gradient(x,z,10);
        double slope = near.slope(), regional = far.slope();
        double curvature = near.curvature * .55 + far.curvature * .45;
        Landform form = curvature < -.08 ? Landform.RIDGE :
                curvature > .08 ? Landform.HOLLOW : Landform.SLOPE;
        boolean cliff = slope > 1.65 - geology && regional > .52 && geology > .42;
        boolean scree = !cliff && regional > .6 && slope > .36 && form == Landform.HOLLOW;
        return new Shape(near.dx, near.dz, slope, regional, curvature, form, cliff, scree);
    }

    // Resistant beds form ledges, with steeper transitions at the bed boundaries.
    static double scarp(double h, double geology) {
        double phase = h / 8 - Math.floor(h / 8);
        return h + (curve((phase - .3) / .4) - phase) * 8 * geology;
    }

    Fields sample(int x, int z) {
        double geology = g.noise(x / 110., z / 110., 509);
        Shape shape = shape(x,z,geology);
        double raw = relief(x,z);
        int h = (int) Math.floor(shape.cliff() ? scarp(raw, geology) : raw);
        boolean settlement = Math.max(Math.abs(x - 8), Math.abs(z - 24)) <= 24;
        return new Fields(h, h < SEA_LEVEL ? SEA_LEVEL : Terrain.MIN_Y,
                .6, .48, .85, geology, shape.cliff(), settlement, shape);
    }
}
