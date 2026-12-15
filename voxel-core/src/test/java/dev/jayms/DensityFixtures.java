package dev.jayms;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import java.util.Random;

final class DensityFixtures {
    static final int SEED = 748291;
    private static final int[] MATERIALS = {
        Blocks.STONE, Blocks.DIRT, Blocks.SAND, Blocks.SNOW, Blocks.WOOD, Blocks.BRICKS
    };

    record Scene(String name, Chunk chunk, long occupied) {}

    static Scene solid(int version) {
        Chunk chunk = new Chunk();
        chunk.terrainVersion = version;
        for (int x = 0; x < 16; x++)
            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    apply(chunk, new Protocol.Edit(x, y, z, Blocks.STONE));
        long occupied = 0;
        for (int x = 0; x < 256; x++)
            for (int y = 0; y < 256; y++)
                for (int z = 0; z < 256; z++) {
                    if (chunk.material(x, y, z) != Blocks.STONE) throw new AssertionError("Solid gap");
                    occupied++;
                }
        return new Scene("solid_chunk", chunk, occupied);
    }

    static Scene checker(int version, int blocks) {
        return fine(version, blocks, false);
    }

    static Scene rich(int version) {
        return fine(version, 8, true);
    }

    private static Scene fine(int version, int blocks, boolean rich) {
        Chunk chunk = new Chunk();
        chunk.terrainVersion = version;
        Random random = new Random(SEED);
        int[] expected = new int[blocks * 4096];
        for (int i = 0; i < expected.length; i++) {
            int block = i / 4096, a = i >> 8 & 15, b = i >> 4 & 15, d = i & 15;
            if (!rich && (a + b + d) % 2 != 0) continue;
            expected[i] = rich ? MATERIALS[random.nextInt(MATERIALS.length)] : Blocks.STONE;
            apply(chunk, new Protocol.Edit(block % 4, block / 4 % 3, block / 12,
                    Blocks.piece(expected[i], 4), 4, a, b, d));
        }
        long occupied = 0;
        for (int i = 0; i < expected.length; i++) {
            int block = i / 4096;
            int actual = chunk.material(block % 4 * 16 + (i >> 8 & 15),
                    block / 4 % 3 * 16 + (i >> 4 & 15), block / 12 * 16 + (i & 15));
            if (actual != expected[i]) throw new AssertionError("Mismatch at fine cell " + i);
            if (actual != Blocks.AIR) occupied++;
        }
        return new Scene((rich ? "material_" : "checker_") + blocks + "_blocks", chunk, occupied);
    }

    private static void apply(Chunk chunk, Protocol.Edit edit) {
        if (!edit.validFor(chunk.terrainVersion)) throw new AssertionError(edit);
        chunk.apply(edit);
    }
}
