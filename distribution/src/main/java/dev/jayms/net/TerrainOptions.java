package dev.jayms.net;

import java.util.Locale;

/** Shared creation flags. A saved or remote generator always overrides this request. */
public final class TerrainOptions {
    private Integer year;
    private AlpineSettings.Season season;
    private int version = Terrain.CURRENT_VERSION;

    public void read(String[] args, int index) {
        if (index + 1 >= args.length || args[index + 1].startsWith("--"))
            throw new IllegalArgumentException("Missing value for " + args[index]);
        String value = args[index + 1];
        switch (args[index]) {
            case "--terrain-version" -> {
                version = Integer.parseInt(value);
                if (version < 1 || version > Terrain.EVOLUTION_VERSION)
                    throw new IllegalArgumentException("Expected terrain version 1–5");
            }
            case "--alpine-year" -> year = Integer.parseInt(value);
            case "--alpine-season" -> season = AlpineSettings.Season.valueOf(value.toUpperCase(Locale.ROOT));
            default -> throw new IllegalArgumentException("Unknown terrain option");
        }
    }

    public int generator(long seed) {
        if (year == null && season == null) return version;
        if (version != Terrain.EVOLUTION_VERSION)
            throw new IllegalArgumentException("Alpine year and season require --terrain-version 5");
        return Terrain.snapshotVersion(year == null ? Terrain.MATURE_YEARS : year,
                season == null ? AlpineSettings.forSeed(seed).season() : season);
    }
}
