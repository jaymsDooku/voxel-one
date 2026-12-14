package dev.jayms.net;

public final class Blocks {
    public static final int AIR = 0,
            GRASS = 1,
            DIRT = 2,
            STONE = 3,
            SAND = 4,
            SNOW = 5,
            WOOD = 6,
            LEAVES = 7,
            FLOWER_POT = 8,
            PLANKS = 165,
            BRICKS = 166,
            GLASS = 167,
            LED = 180,
            WATER = 185,
            MINERAL = 186,
            ASPHALT = 187,
            ROAD_LINE_X = 188,
            ROAD_LINE_Z = 189,
            FIRN = 199, ICE = 200, PINE_NEEDLES = 201,
            GRANITE = 202, SHALE = 203, LIMESTONE = 204, GRAVEL = 205,
            PARTIAL = 255;
    // Four byte IDs per material. Only V6 can harvest or place these pieces.
    private static final int DETAIL_PIECES = 208;
    public static boolean detailPiece(int type) {
        return type >= DETAIL_PIECES && type < DETAIL_PIECES + 4*(GRAVEL-FIRN+1);
    }

    private static final String[] NAMES = {
        "Empty", "Grass", "Dirt", "Stone", "Sand", "Snow", "Wood", "Leaves", "Flower pot"
    };
    private static final float[][] COLORS = {
        {0, 0, 0},
        {.30f, .65f, .21f},
        {.48f, .30f, .17f},
        {.55f, .58f, .62f},
        {.88f, .77f, .48f},
        {.91f, .96f, 1},
        {.45f, .28f, .12f},
        {.16f, .45f, .18f},
        {.74f, .35f, .22f}
    };

    public static boolean valid(int type) {
        return type >= 0 && type < 190 || type >= FIRN && type <= GRAVEL || detailPiece(type);
    }

    public static String name(int type) {
        if (isPiece(type)) return name(material(type)) + " 1/" + (1 << depth(type)) + " cube";
        if (type == FIRN) return "Firn";
        if (type == ICE) return "Glacier ice";
        if (type == PINE_NEEDLES) return "Pine needles";
        if (type == GRANITE) return "Granite";
        if (type == SHALE) return "Shale";
        if (type == LIMESTONE) return "Limestone";
        if (type == GRAVEL) return "Gravel";
        if (type == ASPHALT) return "Asphalt";
        if (type == ROAD_LINE_X || type == ROAD_LINE_Z) return "Road divider";
        if (type == WATER) return "Water";
        if (type == MINERAL) return "Mineral ore";
        if (type == PLANKS) return "Planks";
        if (type == BRICKS) return "Bricks";
        if (type == GLASS) return "Glass";
        if (type == LED) return "LED light";
        return type < NAMES.length ? NAMES[type] : "Model " + type;
    }

    public static float[] color(int type) {
        type = material(type);
        if (type == FIRN) return new float[] {.78f,.88f,.96f};
        if (type == ICE) return new float[] {.39f,.71f,.86f};
        if (type == PINE_NEEDLES) return new float[] {.07f,.29f,.2f};
        if (type == GRANITE) return new float[] {.55f,.49f,.48f};
        if (type == SHALE) return new float[] {.29f,.32f,.39f};
        if (type == LIMESTONE) return new float[] {.76f,.72f,.62f};
        if (type == GRAVEL) return new float[] {.5f,.45f,.38f};
        if (type >= ASPHALT && type <= ROAD_LINE_Z) return new float[] {.8f, .8f, .8f};
        if (type == WATER) return new float[] {.15f, .43f, .68f};
        if (type == MINERAL) return new float[] {.53f, .39f, .25f};
        if (type == PLANKS) return new float[] {.72f, .51f, .29f};
        if (type == BRICKS) return new float[] {.61f, .27f, .21f};
        if (type == GLASS) return new float[] {.66f, .87f, .91f};
        if (type == LED) return new float[] {1, 1, 1};
        return type < COLORS.length ? COLORS[type].clone() : new float[] {.6f, .4f, .7f};
    }

    public static boolean isModel(int type) {
        return type >= FLOWER_POT && type < 137;
    }

    public static boolean isPiece(int type) {
        return detailPiece(type) || type >= 137 && type <= 164
                || type >= 168 && type <= 179
                || type >= 181 && type <= 184;
    }

    public static int depth(int type) {
        return !isPiece(type)
                ? 0
                : (detailPiece(type) ? type - DETAIL_PIECES : type >= 181 ? type - 181 : type >= 168 ? type - 168 : type - 137) % 4 + 1;
    }

    public static int material(int type) {
        return !isPiece(type)
                ? type
                : detailPiece(type) ? FIRN + (type-DETAIL_PIECES)/4
                : type >= 181 ? LED : type >= 168 ? 165 + (type - 168) / 4 : 1 + (type - 137) / 4;
    }

    public static boolean subdividable(int type) {
        int base = material(type);
        return base >= FIRN && base <= GRAVEL || base >= GRASS && base <= LEAVES || base >= PLANKS && base <= GLASS || base == LED;
    }

    public static boolean subdividable(int type, int version) {
        return subdividable(type) && (material(type) < FIRN || Terrain.detailedVersion(version));
    }

    public static int piece(int material, int depth) {
        if (depth == 0) return material;
        if (depth < 1 || depth > 4) throw new IllegalArgumentException("Invalid piece depth");
        if (material >= FIRN && material <= GRAVEL) return DETAIL_PIECES + 4*(material-FIRN) + depth-1;
        if (material == LED) return 181 + depth - 1;
        if (material >= 1 && material <= 7) return 137 + (material - 1) * 4 + depth - 1;
        if (material >= 165 && material <= 167) return 168 + (material - 165) * 4 + depth - 1;
        throw new IllegalArgumentException("Only building materials can be subdivided");
    }

    private Blocks() {}
}
