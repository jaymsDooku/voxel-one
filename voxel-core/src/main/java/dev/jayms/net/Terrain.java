package dev.jayms.net;

import java.util.*;

/** Seeded value noise and deterministic features, independent of chunk generation order. */
public final class Terrain {
    public static final long DEFAULT_SEED = 748291L;
    public static final int MIN_Y = -32, LEGACY_MAX_Y = 95, MAX_Y = 255, LIMIT = 1_000_000;

    public enum Biome {
        PLAINS,
        FOREST,
        DESERT,
        SNOWY_MOUNTAINS
    }

    public record Column(int height, Biome biome) {}

    public static final int LEGACY_VERSION = 1, GEOGRAPHY_VERSION = 2, CURRENT_VERSION = 3, ALPINE_VERSION = 4,
            EVOLUTION_VERSION = 5, DETAIL_VERSION = 6, MATURE_YEARS = 8;
    public final int version;
    public final long seed;
    public final AlpineSettings settings;
    public final int years;
    private final AlpineEvolution evolution;
    private final Geography geography;
    /** Terrain supplied by a game at selected world coordinates. */
    public interface SurfaceOverlay {
        boolean contains(int x, int z);
        int grade();
        int surface(int x, int z);
    }

    private volatile SurfaceOverlay stressGrid;
    public synchronized void stressGrid(SurfaceOverlay grid) { stressGrid=grid; columns.clear(); }
    public SurfaceOverlay stressGrid() { return stressGrid; }
    private final LongLruCache<Column> columns = new LongLruCache<>(32768);

    public Terrain(long seed) {
        this(seed, CURRENT_VERSION);
    }

    public Terrain(long seed, int version) {
        this(seed, version, settings(seed,version),
                tagged(version) ? (version % 100)/4 : evolvedVersion(version) ? MATURE_YEARS : 0);
    }

    private static boolean tagged(int version) {
        return version >= 500 && version < 568 || version >= 600 && version < 668;
    }

    public static boolean detailedVersion(int version) {
        return version == DETAIL_VERSION || version >= 600 && version < 668;
    }

    public static int detailVersion(int years, AlpineSettings.Season season) {
        return 100 + snapshotVersion(years, season);
    }

    public static Terrain detailed(long seed, int years, AlpineSettings.Season season) {
        return new Terrain(seed, detailVersion(years, season));
    }

    public static boolean evolvedVersion(int version) {
        return version == EVOLUTION_VERSION || version == DETAIL_VERSION || tagged(version);
    }

    public static int snapshotVersion(int years, AlpineSettings.Season season) {
        if (years < 0 || years > 16) throw new IllegalArgumentException("Simulation years must be 0–16");
        return 500 + 4 * years + Objects.requireNonNull(season).ordinal();
    }

    private static AlpineSettings settings(long seed, int version) {
        if (version < ALPINE_VERSION) return AlpineSettings.DEFAULT;
        if (!tagged(version)) return AlpineSettings.forSeed(seed);
        var d = AlpineSettings.DEFAULT;
        return new AlpineSettings(d.octaves(),d.persistence(),d.lacunarity(),d.warpStrength(),
                AlpineSettings.Season.values()[(version-500)%4]);
    }

    /** Custom settings are for standalone sampling. Saved worlds use their version defaults. */
    public Terrain(long seed, AlpineSettings settings) {
        this(seed, ALPINE_VERSION, Objects.requireNonNull(settings), 0);
    }

    /** Completed simulation years followed by the requested season of the next year. */
    public static Terrain evolved(long seed, int years, AlpineSettings.Season season) {
        return new Terrain(seed, snapshotVersion(years,season));
    }

    public int maxY() {
        return maxY(version);
    }

    public static int maxY(int version) {
        if (version < LEGACY_VERSION || version > DETAIL_VERSION && !tagged(version))
            throw new IllegalArgumentException("Unsupported terrain generator version: " + version);
        return version >= ALPINE_VERSION ? MAX_Y : LEGACY_MAX_Y;
    }

    private Terrain(long seed, int version, AlpineSettings settings, int years) {
        if (version < LEGACY_VERSION || version > DETAIL_VERSION && !tagged(version))
            throw new IllegalArgumentException("Unsupported terrain generator version: " + version);
        this.seed = seed;
        this.settings = settings;
        this.version = version;
        this.years = years;
        geography = version >= GEOGRAPHY_VERSION ? new Geography(seed, version >= 3,
                version >= ALPINE_VERSION ? settings : null, years, evolvedVersion(version)) : null;
        evolution = evolvedVersion(version) ? new AlpineEvolution(geography, years, settings.season(), detailedVersion(version)) : null;
    }

    private long hash(int x, int z, long salt) {
        return mix(seed ^ (x * 341873128712L) ^ (z * 132897987541L) ^ salt);
    }

    static long mix(long n) {
        n = (n ^ (n >>> 30)) * 0xbf58476d1ce4e5b9L;
        n = (n ^ (n >>> 27)) * 0x94d049bb133111ebL;
        return n ^ (n >>> 31);
    }

    private double value(int x, int z, long salt) {
        return (hash(x, z, salt) >>> 11) * 0x1.0p-53;
    }

    double noise(double x, double z, long salt) {
        int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
        double a = x - ix, b = z - iz;
        a = a * a * (3 - 2 * a);
        b = b * b * (3 - 2 * b);
        double lo = value(ix, iz, salt) * (1 - a) + value(ix + 1, iz, salt) * a,
                hi = value(ix, iz + 1, salt) * (1 - a) + value(ix + 1, iz + 1, salt) * a;
        return lo * (1 - b) + hi * b;
    }

    public Geography.Fields fields(int x, int z) {
        if (evolution != null) return evolution.fields(x,z);
        return geography == null ? null : geography.fields(x, z);
    }

    /** Ocean identity comes from the generator, never from placed water or river channels. */
    public boolean ocean(int x, int z) {
        return geography != null && geography.ocean(x, z);
    }

    public int surfaceHeight(int x, int z) {
        if (stressGrid != null && stressGrid.contains(x,z)) return stressGrid.grade();
        return Math.max(
                column(x, z).height(), geography == null ? MIN_Y : fields(x, z).waterLevel());
    }

    public synchronized void clearCaches(){columns.clear();if(evolution!=null)evolution.clear();if(geography!=null)geography.clearCache();}

    public synchronized Column column(int x, int z) {
        if (stressGrid != null && stressGrid.contains(x,z)) return new Column(stressGrid.grade(),Biome.PLAINS);
        long key = ((long) x << 32) ^ (z & 0xffffffffL);
        Column cached=columns.get(key);
        if(cached!=null)return cached;
        Column result=sampleColumn(x,z);columns.put(key,result);return result;
    }

    private Column sampleColumn(int x,int z) {
                    if (geography != null) {
                        var f = fields(x, z);
                        if (f.ecology() != null) {
                            Biome alpine = switch (f.ecology().zone()) {
                                case NIVAL -> Biome.SNOWY_MOUNTAINS;
                                case WOODLAND, SUBALPINE -> Biome.FOREST;
                                case LOWLAND -> f.moisture() < .28 ? Biome.DESERT : Biome.PLAINS;
                                default -> Biome.PLAINS;
                            };
                            return new Column(f.height(), alpine);
                        }
                        Biome biome =
                                f.temperature() < .28
                                        ? Biome.SNOWY_MOUNTAINS
                                        : f.moisture() < .28
                                                ? Biome.DESERT
                                                : f.moisture() > .53 && f.fertility() > .3
                                                        ? Biome.FOREST
                                                        : Biome.PLAINS;
                        return new Column(f.height(), biome);
                    }
                    double climate = noise(x / 180.0, z / 180.0, 91),
                            wet = noise(x / 150.0, z / 150.0, 173);
                    Biome biome =
                            climate < .30
                                    ? Biome.SNOWY_MOUNTAINS
                                    : climate > .66
                                            ? Biome.DESERT
                                            : wet > .51 ? Biome.FOREST : Biome.PLAINS;
                    double h =
                            13
                                    + noise(x / 95.0, z / 95.0, 31) * 18
                                    + noise(x / 32.0, z / 32.0, 7) * 6
                                    + noise(x / 12.0, z / 12.0, 11) * 2;
                    h += Math.max(0, (.36 - climate) / .36) * 32;
                    return new Column((int) Math.floor(h), biome);
    }

    /** Top of ground or water, excluding vegetation. surfaceHeight is the occupied block Y. */
    public int surfaceUnits(int x, int z) {
        int y = surfaceHeight(x,z);
        return y * 16 + cell(x,y,z).height();
    }

    public int surfaceUnits(int x, int z, int sx, int sz) {
        int y = surfaceHeight(x,z);
        return y * 16 + cell(x,y,z).height(sx,sz);
    }

    public TerrainCell cell(int x, int y, int z) {
        if (detailedVersion(version) && y >= MIN_Y && y <= MAX_Y
                && (stressGrid == null || !stressGrid.contains(x,z))) {
            var f = fields(x,z);
            if (y > f.snow().ground() && y <= f.height()) return f.snow().cap(y);
            int type = uniformBlock(x,y,z,f);
            if (type == Blocks.PINE_NEEDLES && value(x,z,3101+y) < .24)
                return AlpineSurface.crown(hash(x,z,3102+y));
            int depth = f.snow().ground()-y;
            if (depth == 0 || f.shape().cliff() && depth > 0 && depth <= 2) {
                if (f.stand().density() > 0 && forestBlock(x,y+1,z) == Blocks.WOOD)
                    return TerrainCell.full(type);
                return AlpineSurface.shape(geography,x,y,z,f,type);
            }
            return TerrainCell.full(type);
        }
        return TerrainCell.full(uniformBlock(x,y,z));
    }

    public int block(int x, int y, int z) {
        return detailedVersion(version) ? cell(x,y,z).type() : uniformBlock(x,y,z);
    }

    private int uniformBlock(int x, int y, int z) {
        return uniformBlock(x,y,z,null);
    }

    private int uniformBlock(int x, int y, int z, Geography.Fields detail) {
        if (y < MIN_Y || y > maxY()) return 0;
        if (stressGrid != null && stressGrid.contains(x,z)) {
            if (y > stressGrid.grade()) return Blocks.AIR;
            return y == stressGrid.grade() ? stressGrid.surface(x,z) : y > stressGrid.grade()-5 ? Blocks.DIRT : Blocks.STONE;
        }
        Column c = detail == null ? column(x,z) : null;
        int h = detail == null ? c.height : detail.snow().ground();
        if (detail == null && evolution != null) {
            var pack = fields(x,z).snow();
            if (y <= h && y > pack.ground()) return pack.block(y);
            h = pack.ground();
        }
        if (y <= h) {
            if (y < h - 5
                    && y > MIN_Y + 2
                    && noise(x / 18.0 + y * .19, z / 18.0 - y * .17, 401) > .82
                    && noise(x / 30.0, z / 30.0 + y * .11, 509) > .60) return 0;
            if (evolution != null && y >= h - 4) return alpineMaterial(x,y,z,detail == null ? fields(x,z) : detail);
            if (version == ALPINE_VERSION && y == h && fields(x,z).water().flow() > 0)
                return fields(x,z).water().deposit() >= .5 ? Blocks.SAND : Blocks.STONE;
            if (version == ALPINE_VERSION && y >= h - 2 && fields(x, z).shape().scree())
                return y == h && value(x, z, 932) < .35 ? Blocks.SAND : Blocks.STONE;
            if (geography != null && y >= h - 3 && fields(x, z).rockExposure()) return Blocks.STONE;
            if (geography != null
                    && y < h - 4
                    && y > MIN_Y + 2
                    && (detail == null ? fields(x,z) : detail).geology() > .58
                    && value(Math.floorDiv(x, 5), Math.floorDiv(z, 5), 719 + Math.floorDiv(y, 4))
                            > .78) return Blocks.MINERAL;
            if (evolution != null) return stratum(x,y,z,(detail == null ? fields(x,z) : detail).geology());
            if (y == h)
                return c.biome == Biome.DESERT
                        ? Blocks.SAND
                        : c.biome == Biome.SNOWY_MOUNTAINS ? Blocks.SNOW : Blocks.GRASS;
            if (y >= h - 3) return c.biome == Biome.DESERT ? Blocks.SAND : Blocks.DIRT;
            return Blocks.STONE;
        }
        if (geography != null && y <= (detail == null ? fields(x,z) : detail).waterLevel()) return Blocks.WATER;
        if (y > (detail == null ? c.height : detail.height()) + (evolution == null ? 9 : 14)) return 0;
        if (evolution != null) return forestBlock(x,y,z);
        int gx = Math.floorDiv(x, 12), gz = Math.floorDiv(z, 12);
        for (int a = gx - 1; a <= gx + 1; a++)
            for (int b = gz - 1; b <= gz + 1; b++) {
                int tx = treeX(a,b), tz = treeZ(a,b);
                if (Math.abs(tx - x) > 2 || Math.abs(tz - z) > 2) continue;
                TreeSite tree = treeSite(a,b,tx,tz);
                if (tree == null) continue;
                int type = tree.voxel(x,y,z);
                if (type != Blocks.AIR) return type;
            }
        return 0;
    }

    private int stratum(int x, int y, int z, double geology) {
        // Tilted, folded beds interrupted by intrusive granite bodies.
        double fold = 12 * (noise(x/82.,z/82.,1273)-.5);
        double datum = y + .08*x + .04*z + fold;
        // Every twelve-block quarry interval intersects an ordinary stone bed.
        if (Math.floorMod((int)Math.floor(datum),12) < 3) return Blocks.STONE;
        if (geology + .09 * (value(x,z,1233)-.5) > .66 || datum < -16 && y < -12)
            return Blocks.GRANITE;
        return Math.floorMod((int)Math.floor(datum),28) < 13 ? Blocks.SHALE : Blocks.LIMESTONE;
    }

    private int alpineMaterial(int x, int y, int z, Geography.Fields f) {
        int depth = f.snow().ground() - y;
        if (f.settlement()) return depth == 0 ? Blocks.GRASS : Blocks.DIRT;
        double grain = value(x,z,1311);
        if (depth == 0 && f.waterLevel() > y)
            return f.water().deposit() >= .5 || f.water().flow() == 0 ? Blocks.SAND : Blocks.GRAVEL;
        if (f.shape().scree() && depth < 2) return Blocks.GRAVEL;
        if (f.rockExposure()) return stratum(x,y,z,f.geology());
        double frost = Geography.curve((f.snow().ground()-f.ecology().treeline())/38.);
        double exposure = Geography.curve((f.shape().slope()-.35)/1.05);
        double rubble = Math.max(frost,exposure);
        if (depth >= 4 || grain < rubble*.72) return stratum(x,y,z,f.geology());
        if (depth == 0 && grain < rubble) return Blocks.GRAVEL;
        double dryness = Geography.curve((.37-f.moisture())/.18);
        if (grain > 1-dryness) return Blocks.SAND;
        return depth == 0 ? Blocks.GRASS : Blocks.DIRT;
    }

    /** Ground is the occupied block below the trunk. Legacy broadleaf sites have no stand. */
    public record TreeSite(int x, int z, int ground, int height, AlpineStand stand) {
        public int voxel(int bx, int by, int bz) {
            int dx = Math.abs(bx-x), dz = Math.abs(bz-z), dy = by-ground;
            if (stand != null) return stand.voxel(dx,dy,dz);
            if (dx == 0 && dz == 0 && dy >= 1 && dy < height-1) return Blocks.WOOD;
            if (dy >= height-3 && dy <= height && dx <= 2 && dz <= 2
                    && dx + dz + (dy == height ? 1 : 0) <= 3) return Blocks.LEAVES;
            return Blocks.AIR;
        }

        public int foliage() {
            return stand == null || stand.species() == AlpineStand.Species.BIRCH
                    ? Blocks.LEAVES : Blocks.PINE_NEEDLES;
        }
    }

    public int treeSpacing() { return evolution == null ? 12 : 6; }

    private int treeX(int a, int b) {
        return evolution == null ? a*12 + 2 + (int)(value(a,b,211)*8)
                : a*6 + 1 + (int)(value(a,b,211)*4);
    }

    private int treeZ(int a, int b) {
        return evolution == null ? b*12 + 2 + (int)(value(a,b,277)*8)
                : b*6 + 1 + (int)(value(a,b,277)*4);
    }

    public record TreeCandidate(int x, int z) {}

    /** Hash-only check for edit invalidation, without sampling geography on the render thread. */
    public TreeCandidate treeCandidate(int a, int b) {
        return new TreeCandidate(treeX(a,b),treeZ(a,b));
    }

    /** Query the same lattice as block generation. Null means no generated trunk. */
    public TreeSite treeSite(int a, int b) {
        return treeSite(a,b,treeX(a,b),treeZ(a,b));
    }

    private TreeSite treeSite(int a, int b, int x, int z) {
        if (evolution != null) {
            if (stressGrid != null && stressGrid.contains(x,z)) return null;
            var f = fields(x,z);
            var stand = f.stand();
            double density = stand.density() * (detailedVersion(version) ? 1.18 : 1);
            if (value(a,b,307) >= density) return null;
            return new TreeSite(x,z,f.height(),stand.height(),stand);
        }
        Column tree = column(x,z);
        if (geography != null && (fields(x,z).waterLevel() >= tree.height
                || fields(x,z).settlement() || fields(x,z).rockExposure())) return null;
        if (tree.biome != Biome.FOREST) return null;
        double chance = version == ALPINE_VERSION ? fields(x,z).ecology().treeChance() : .78;
        if (value(a,b,307) > chance) return null;
        return new TreeSite(x,z,tree.height,6 + (int)(value(a,b,331)*2),null);
    }

    private int forestBlock(int x, int y, int z) {
        int gx = Math.floorDiv(x, 6), gz = Math.floorDiv(z, 6);
        int result = Blocks.AIR;
        for (int a = gx-1; a <= gx+1; a++)
            for (int b = gz-1; b <= gz+1; b++) {
                int u = treeX(a,b), v = treeZ(a,b);
                if (Math.abs(u-x)+Math.abs(v-z) > 3) continue;
                TreeSite tree = treeSite(a,b,u,v);
                if (tree == null) continue;
                int type = tree.voxel(x,y,z);
                if (type == Blocks.WOOD) return type;
                if (type != Blocks.AIR) result = type;
            }
        return result;
    }
}
