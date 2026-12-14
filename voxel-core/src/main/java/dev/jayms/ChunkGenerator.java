package dev.jayms;

import dev.jayms.net.Terrain;

public final class ChunkGenerator {
    public static final int AIR = 0, STONE = 3;

    public static Chunk generate(ChunkPos p) {
        return generate(p, new Terrain(Terrain.DEFAULT_SEED));
    }

    public static Chunk generate(ChunkPos p, Terrain terrain) {
        Chunk c = new Chunk();
        for (int x = 0; x < 16; x++) {
            if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
            for (int z = 0; z < 16; z++) {
                int wx = p.chunkX() * 16 + x, wz = p.chunkZ() * 16 + z;
                int base = p.chunkY() * 16;
                int top = base + 15;
                if (terrain.version >= Terrain.ALPINE_VERSION && terrain.stressGrid() == null) {
                    // Terrain.block permits tree overhangs above local ground.
                    var f = terrain.fields(wx,wz);
                    top = Math.min(top, Math.max(f.height() + (Terrain.evolvedVersion(terrain.version) ? 14 : 9), f.waterLevel()));
                }
                for (int y = 0; y <= top - base; y++) {
                    int type = terrain.block(wx, base + y, wz);
                    if (type != 0) c.setBlock(x, y, z, type);
                }
            }
        }
        c.terrainPosition = p;
        c.terrainSeed = terrain.seed;
        c.terrainVersion = terrain.version;
        c.terrainGrid = terrain.stressGrid();
        c.terrainSettings = terrain.settings;
        c.terrainEquivalent = true;
        return c;
    }

    private ChunkGenerator() {}
}
