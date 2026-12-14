package dev.jayms.net;

/** Cumulative water-equivalent budget in blocks, with separate visible layer counts. */
public record AlpineSnow(int ground, double snowfall, double windIn, double windOut, double melt,
                         double iceIn, double iceOut, double creepIn, double creepOut, double snow, double firn, double ice,
                         int freshLayers, int firnLayers, int iceLayers) {
    public int depth() { return freshLayers + firnLayers + iceLayers; }

    /** Cumulative quarter boundaries. Do not separately round each mass. */
    private int ticks(double thickness) {
        return (int)Math.max(0, Math.min(4L * (Terrain.MAX_Y-ground), Math.round(4 * thickness)));
    }

    public int quarters() { return ticks(ice/.92 + firn/.60 + snow/.25); }

    TerrainCell cap(int y) {
        int base = (y-ground-1)*4;
        int i = ticks(ice/.92), f = ticks(ice/.92 + firn/.60), n = quarters();
        int stack = 0;
        for (int q = 0; q < 4 && base+q < n; q++) {
            int type = base+q < i ? Blocks.ICE : base+q < f ? Blocks.FIRN : Blocks.SNOW;
            stack |= type << (q*8);
        }
        return TerrainCell.stack(stack);
    }

    public int block(int y) {
        if (y <= ground || y > ground + depth()) throw new IllegalArgumentException("Outside pack");
        if (y <= ground + iceLayers) return Blocks.ICE;
        return y <= ground + iceLayers + firnLayers ? Blocks.FIRN : Blocks.SNOW;
    }
}
