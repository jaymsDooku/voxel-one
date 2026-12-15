package dev.jayms.net;

import static dev.jayms.net.Geography.*;

/** Read-only detail pass over the already eroded V5 profile. */
final class AlpineSurface {
    private static final int[] DX = {-1,1,0,0}, DZ = {0,0,-1,1};

    private static boolean edge(int direction, int x, int z) {
        return switch (direction) {
            case 0 -> x == 0;
            case 1 -> x == 3;
            case 2 -> z == 0;
            default -> z == 3;
        };
    }

    static TerrainCell shape(Geography g, int x, int y, int z, Fields f, int type) {
        Shape shape = f.shape();
        if (f.settlement() || f.waterLevel() >= y || f.water().flow() > 0
                || f.snow().snow()+f.snow().firn()+f.snow().ice() > 0) return TerrainCell.full(type);
        boolean lip = shape.cliff();
        boolean stone = type == Blocks.GRAVEL || type == Blocks.STONE
                || type >= Blocks.GRANITE && type <= Blocks.LIMESTONE;
        boolean top = y == f.snow().ground();
        if (!top && !lip) return TerrainCell.full(type);

        int wet = 0, seal = 0, wall = 0;
        for (int d = 0; d < 4; d++) {
            Fields n = g.fields(x+DX[d],z+DZ[d]);
            if (n.waterLevel() > n.height()) {
                wet |= 1<<d;
                if (n.waterLevel() >= y) seal |= 1<<d;
            } else if (lip && n.height() < y) wall |= 1<<d;
        }
        if (!top && wall == 0 || top && wet == 0 && !lip && !shape.scree()
                && !(stone && shape.slope() >= .35)) return TerrainCell.full(type);

        // A partly buried boulder retains solid rock and is picked like the surrounding ledge.
        boolean boulder = top && wet == 0 && shape.scree() && g.noise(x*1.7,z*1.7,2404) > .84;
        int[] columns = new int[16];
        // Interpolate the same world-space relief lattice on either side of a block edge.
        // Anchor displacement to its centre so erosion, terraces and cliff lips survive.
        double center = g.relief(x,z);
        for (int v = 0; v < 4; v++) for (int u = 0; u < 4; u++) {
            double a = x + (u-1.5)/4, b = z + (v-1.5)/4;
            int ix = (int)Math.floor(a), iz = (int)Math.floor(b);
            double field = mix(mix(g.relief(ix,iz),g.relief(ix+1,iz),a-ix),
                    mix(g.relief(ix,iz+1),g.relief(ix+1,iz+1),a-ix),b-iz);
            double grit = (g.noise(a*2.7,b*2.7,2401)-.5)*.45;
            double offset = Math.max(-.25,Math.min(.25,field-center)) + grit;
            int height = top ? (int)Math.round(4 + 4*(offset-.1)) : 4;
            height = Math.min(4,Math.max(lip ? 3 : 2,height));
            int bottom = 0;
            for (int d = 0; d < 4; d++) if (edge(d,u,v)) {
                if ((seal & 1<<d) != 0) height = 4;
                // Undercut the lower part of a dry exposed face. The upper shelf
                // remains attached to a solid inner 2x2 core, including at corners.
                if (wet == 0 && (wall & 1<<d) != 0 && g.noise(a+y*.31,b-y*.25,2403) > .53)
                    bottom = 1;
            }
            if (boulder) {
                boolean core = u > 0 && u < 3 && v > 0 && v < 3;
                height = core ? 4 : (u == 0 || u == 3) && (v == 0 || v == 3) ? 2 : 3;
                int gravel = type | type << 8;
                columns[u+4*v] = gravel | (height > 2 ? Blocks.GRANITE << 16 : 0)
                        | (core ? Blocks.GRANITE << 24 : 0);
                continue;
            }
            int stack = 0;
            for (int q = bottom; q < height; q++) stack |= type << (q*8);
            columns[u+4*v] = stack;
        }
        return TerrainCell.columns(columns);
    }

    static TerrainCell crown(long seed) {
        int[] stacks = new int[16];
        for (int i = 0; i < 16; i++) {
            int u = i%4, v = i/4;
            boolean rim = u == 0 || v == 0 || u == 3 || v == 3;
            int cut = rim ? (int)(seed >>> (i*3)) & 3 : 0;
            int full = Blocks.PINE_NEEDLES * 0x01010101;
            stacks[i] = cut == 3 ? full << 8 : full >>> (8*cut);
        }
        return TerrainCell.columns(stacks);
    }

    private AlpineSurface() {}
}
