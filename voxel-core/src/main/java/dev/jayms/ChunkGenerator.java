package dev.jayms;

import dev.jayms.net.Terrain;
import dev.jayms.net.AlpineScenery;
import dev.jayms.net.TerrainCell;

public final class ChunkGenerator {
    public static final int AIR = 0, STONE = 3;

    public static Chunk generate(ChunkPos p) {
        return generate(p, new Terrain(Terrain.DEFAULT_SEED));
    }

    public static Chunk generate(ChunkPos p, Terrain terrain) {
        Chunk c = new Chunk();
        TerrainCell[] cells = Terrain.detailedVersion(terrain.version) ? new TerrainCell[4096] : null;
        var scenery = new java.util.ArrayList<AlpineScenery.Instance>();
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
                    if (cells != null) cells[c.index(x,y,z)] = terrain.cell(wx,base+y,wz);
                    else {
                        int type = terrain.block(wx,base+y,wz);
                        if (type != AIR) c.setBlock(x,y,z,type);
                    }
                }
                if (cells != null) {
                    int ground = terrain.surfaceHeight(wx,wz);
                    if (ground >= base && ground <= top && terrain.block(wx,ground+1,wz) == AIR)
                        AlpineScenery.scatter(scenery,terrain,wx,ground,wz,cells[c.index(x,ground-base,z)]);
                }
            }
        }
        if (cells != null) {
            c.generate(cells);
            c.scenery = java.util.List.copyOf(scenery);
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
