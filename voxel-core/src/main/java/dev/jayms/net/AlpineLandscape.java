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

    double relief(int x, int z) {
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

    Fields sample(int x, int z) {
        int h = (int) Math.floor(relief(x, z));
        boolean settlement = Math.max(Math.abs(x - 8), Math.abs(z - 24)) <= 24;
        return new Fields(h, h < SEA_LEVEL ? SEA_LEVEL : Terrain.MIN_Y,
                .6, .48, .85, g.noise(x / 110., z / 110., 509), false, settlement);
    }
}
