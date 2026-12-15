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
                if (version < 1 || version > Terrain.DETAIL_VERSION)
                    throw new IllegalArgumentException("Expected terrain version 1–6");
            }
            case "--alpine-year" -> year = Integer.parseInt(value);
            case "--alpine-season" -> season = AlpineSettings.Season.valueOf(value.toUpperCase(Locale.ROOT));
            default -> throw new IllegalArgumentException("Unknown terrain option");
        }
    }

    public int generator(long seed) {
        if (year == null && season == null) return version;
        if (!Terrain.evolvedVersion(version))
            throw new IllegalArgumentException("Alpine year and season require --terrain-version 5 or 6");
        int years = year == null ? Terrain.MATURE_YEARS : year;
        var climate = season == null ? AlpineSettings.forSeed(seed).season() : season;
        return version == Terrain.DETAIL_VERSION
                ? Terrain.detailVersion(years, climate)
                : Terrain.snapshotVersion(years, climate);
    }
}
