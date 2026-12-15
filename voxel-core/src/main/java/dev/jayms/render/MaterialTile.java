package dev.jayms.render;

import dev.jayms.net.Blocks;

import java.nio.ByteBuffer;

/** Declaration order determines both the texture array index and the noise seed. */
enum MaterialTile {
    DIRT,
    GRASS,
    STONE,
    SAND,
    SNOW,
    WOOD,
    LEAVES,
    PLANKS,
    BRICKS,
    GLASS,
    LED,
    ASPHALT;

    private static final MaterialTile[] LAYERS = values();
    static final int SIZE = 32;
    static final int COUNT = LAYERS.length;
    static final int RGBA_BYTES = SIZE * SIZE * COUNT * 4;

    static int layer(int type) {
        return switch (type) {
            case Blocks.DIRT -> DIRT.ordinal();
            case Blocks.GRASS -> GRASS.ordinal();
            case Blocks.STONE, Blocks.GRANITE, Blocks.SHALE, Blocks.LIMESTONE -> STONE.ordinal();
            case Blocks.SAND, Blocks.GRAVEL -> SAND.ordinal();
            case Blocks.SNOW, Blocks.FIRN -> SNOW.ordinal();
            case Blocks.WOOD -> WOOD.ordinal();
            case Blocks.LEAVES, Blocks.PINE_NEEDLES -> LEAVES.ordinal();
            case Blocks.PLANKS -> PLANKS.ordinal();
            case Blocks.BRICKS -> BRICKS.ordinal();
            case Blocks.GLASS, Blocks.ICE -> GLASS.ordinal();
            case Blocks.LED -> LED.ordinal();
            // Road markings are separate geometry over the asphalt surface.
            case Blocks.ASPHALT, Blocks.ROAD_LINE_X, Blocks.ROAD_LINE_Z -> ASPHALT.ordinal();
            default -> -1;
        };
    }

    private static final float[] MEANS = new float[COUNT];
    static {
        for (MaterialTile tile : LAYERS) {
            int sum = 0;
            for (int y = 0; y < SIZE; y++)
                for (int x = 0; x < SIZE; x++) sum += tile.shade(x, y);
            MEANS[tile.ordinal()] = sum / (255f * SIZE * SIZE);
        }
    }

    static float mean(int layer) {
        return MEANS[layer];
    }

    static void writePixels(ByteBuffer pixels) {
        for (MaterialTile tile : LAYERS) {
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    byte shade = (byte) tile.shade(x, y);
                    pixels.put(shade).put(shade).put(shade).put((byte) 255);
                }
            }
        }
    }

    private int shade(int x, int y) {
        return switch (this) {
            case WOOD -> grain(x, y);
            case PLANKS -> seam(x, y) ? 155 : grain(x, y);
            case BRICKS -> seam(x, y) ? 145 : 210 + (noise(x, y) & 31);
            case GLASS -> 245;
            case LED -> x % 8 == 0 || y % 8 == 0 ? 190 : 255;
            case ASPHALT -> 50 + (noise(x, y) & 15);
            default -> 210 + (noise(x, y) & 31);
        };
    }

    private static boolean seam(int x, int y) {
        int rowOffset = (y / 8 % 2) * 8;
        return y % 8 == 0 || x % 16 == rowOffset;
    }

    private static int grain(int x, int y) {
        return (int) (222 + 12 * Math.sin(x * .8 + y * .15));
    }

    private int noise(int x, int y) {
        int hash = x * 374761393 + y * 668265263 + ordinal() * 1274126177;
        return ((hash ^ (hash >>> 13)) * 1274126177) >>> 24;
    }
}
