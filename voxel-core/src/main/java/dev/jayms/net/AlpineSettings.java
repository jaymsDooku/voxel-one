package dev.jayms.net;

/** V4 relief controls. Warp strength is measured in blocks. */
public record AlpineSettings(int octaves, double persistence, double lacunarity, double warpStrength,
                             Season season) {
    public enum Season { WINTER, SPRING, SUMMER, AUTUMN }

    public AlpineSettings(int octaves, double persistence, double lacunarity, double warpStrength) {
        this(octaves, persistence, lacunarity, warpStrength, Season.SUMMER);
    }

    /** Fixed for the lifetime of a saved world, including remote clients and unloaded chunks. */
    public static AlpineSettings forSeed(long seed) {
        Season season = Season.values()[Math.floorMod(seed, 4)];
        return new AlpineSettings(DEFAULT.octaves, DEFAULT.persistence, DEFAULT.lacunarity,
                DEFAULT.warpStrength, season);
    }

    public static final AlpineSettings DEFAULT = new AlpineSettings(6, .52, 2.03, 92);

    public AlpineSettings {
        if (season == null || octaves < 1 || octaves > 8
                || !(persistence >= 0 && persistence <= 1)
                || !(lacunarity >= 1 && lacunarity <= 3)
                || !(warpStrength >= 0 && warpStrength <= 256))
            throw new IllegalArgumentException("Invalid alpine settings");
    }
}
