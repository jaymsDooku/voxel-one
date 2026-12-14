package dev.jayms.net;

/** V4 relief controls. Warp strength is measured in blocks. */
public record AlpineSettings(int octaves, double persistence, double lacunarity, double warpStrength) {
    public static final AlpineSettings DEFAULT = new AlpineSettings(6, .52, 2.03, 92);

    public AlpineSettings {
        if (octaves < 1 || octaves > 8
                || !(persistence >= 0 && persistence <= 1)
                || !(lacunarity >= 1 && lacunarity <= 3)
                || !(warpStrength >= 0 && warpStrength <= 256))
            throw new IllegalArgumentException("Invalid alpine settings");
    }
}
