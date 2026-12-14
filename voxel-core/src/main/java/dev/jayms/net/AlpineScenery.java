package dev.jayms.net;

import java.util.List;

/** Visual candidates only. Seed, cell and quadrant fix the anchor before any density filtering. */
public final class AlpineScenery {
    public enum Species { TUFT, GRASS, SHRUB, TWIG, GRAVEL, STONE }
    public enum Density {
        SPARSE(28), NORMAL(68), DENSE(100);
        final int percent;
        Density(int percent) { this.percent = percent; }
    }

    public record Instance(long id, Species species, int x, int y, int z, int sx, int sy, int sz) {
        public boolean visible(Density density, float distanceSquared) {
            if (distanceSquared >= 48*48) return false;
            int percent = density.percent;
            if (distanceSquared > 24*24) percent = percent * (species == Species.SHRUB ? 3 : 1) / 4;
            return Long.remainderUnsigned(id,100) < percent;
        }
    }

    /** A bijective mix keeps mirrored signed coordinates distinct for a fixed seed. */
    static long id(long seed, int x, int z) {
        long packed = ((long)x << 32) | (z & 0xffffffffL);
        return Terrain.mix(packed ^ seed ^ 3002);
    }

    public static void scatter(List<Instance> batch, Terrain terrain, int x, int y, int z, TerrainCell cell) {
        var f = terrain.fields(x,z);
        if (f.settlement() || f.waterLevel() >= y || f.water().flow() > 0 || f.snow().quarters() > 0
                || f.shape().cliff() || terrain.stressGrid() != null && terrain.stressGrid().contains(x,z))
            return;
        double patch = Geography.curve((terrain.noise(x/4.,z/4.,3001)-.2)/.58);
        if (patch == 0) return;
        boolean meadow = f.ecology().zone() == Geography.Zone.MEADOW;
        for (int i = 0; i < 4; i++) {
            // Fixed quadrants leave at least a quarter block between centres.
            long id = id(terrain.seed,2*x+(i&1),2*z+(i>>1));
            int sx = 2+8*(i&1)+(int)(id>>>62&1)*4;
            int sz = 2+8*(i>>1)+(int)(id>>>61&1)*4;
            int sy = cell.height(sx,sz);
            if (sy == 0) continue;
            int type = cell.material(sx,sy-1,sz);
            double pick = (id>>>12 & 0xffff)/65536.;
            Species species;
            if (type == Blocks.GRASS) {
                if (pick > patch*(meadow ? .9 : .65)) continue;
                double group = (id>>>30 & 0xffff)/65536.;
                species = group < .09 && f.moisture() > .45 ? Species.SHRUB
                        : group < .25 && f.stand().cover() > .4 ? Species.TWIG
                        : meadow || group < .55 ? Species.TUFT : Species.GRASS;
            } else if (type == Blocks.GRAVEL || type == Blocks.SAND || type == Blocks.STONE
                    || type >= Blocks.GRANITE && type <= Blocks.LIMESTONE) {
                if (pick > patch*(type == Blocks.GRAVEL ? .65 : .23)) continue;
                species = (id & 0x100) == 0 ? Species.GRAVEL : Species.STONE;
            } else continue;
            batch.add(new Instance(id,species,x,y,z,sx,sy,sz));
        }
    }

    private AlpineScenery() {}
}
