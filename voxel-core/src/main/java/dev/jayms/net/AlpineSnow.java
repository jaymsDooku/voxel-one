package dev.jayms.net;

/** Cumulative water-equivalent budget in blocks, with separate visible layer counts. */
public record AlpineSnow(int ground, double snowfall, double windIn, double windOut, double melt,
                         double iceIn, double iceOut, double creepIn, double creepOut, double snow, double firn, double ice,
                         int freshLayers, int firnLayers, int iceLayers) {
    public int depth() { return freshLayers + firnLayers + iceLayers; }

    public int block(int y) {
        if (y <= ground || y > ground + depth()) throw new IllegalArgumentException("Outside pack");
        if (y <= ground + iceLayers) return Blocks.ICE;
        return y <= ground + iceLayers + firnLayers ? Blocks.FIRN : Blocks.SNOW;
    }
}
