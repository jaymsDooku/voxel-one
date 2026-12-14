package dev.jayms.net;

/** Stand development at a potential tree site. Tree height includes the crown. */
public record AlpineStand(Species species, int age, double cover, double density, int height) {
    public enum Species { NONE, BIRCH, PINE, FIR }
    static final AlpineStand EMPTY = new AlpineStand(Species.NONE,0,0,0,0);

    static AlpineStand develop(Geography g, int x, int z, Geography.Fields b, int years) {
        if (b.ecology().treeChance() <= 0 || b.waterLevel() >= b.height()
                || b.shape().scree() || b.rockExposure() || b.settlement()) return EMPTY;
        double patch = Geography.curve((g.noise(x/38.,z/38.,1103)-.24)/.55);
        double cover = .06;
        int age = 0;
        Species species = Species.BIRCH;
        for (int t = 0; t < years; t++) {
            // Pioneers improve soil cover. Late species establish once the canopy closes.
            double growth = (.16 + .2*b.fertility()) * (.45 + .55*patch);
            cover += growth * (1-cover);
            age++;
            if (species == Species.BIRCH && age >= 3 && cover > .5) {
                if (b.height() > b.ecology().treeline()-35 || b.moisture() < .52)
                    species = Species.PINE;
                else if (b.moisture() > .6 && b.ecology().sunlight() < .88)
                    species = Species.FIR;
                if (species != Species.BIRCH) age = 0;
            }
        }
        double density = b.ecology().treeChance() * cover * (.07 + .93*patch);
        int height = Math.min(species == Species.BIRCH ? 7 : 11,3 + age);
        return new AlpineStand(species, age, cover, density, height);
    }

    int voxel(int dx, int dy, int dz) {
        if (dy < 1 || dy > height || species == Species.NONE) return Blocks.AIR;
        if (dx == 0 && dz == 0 && dy < height) return Blocks.WOOD;
        int above = height-dy, radius = Math.abs(dx)+Math.abs(dz);
        if (species == Species.BIRCH)
            return above <= 2 && radius <= (above == 0 ? 1 : 2) ? Blocks.LEAVES : Blocks.AIR;
        if (dy < 2) return Blocks.AIR;
        int spread = Math.min(3,(above+1)/2);
        if (species == Species.PINE && above % 3 == 0) spread = Math.max(0,spread-1);
        return radius <= spread ? Blocks.PINE_NEEDLES : Blocks.AIR;
    }
}
