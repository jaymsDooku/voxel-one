package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.model.ModelLibrary;
import dev.jayms.physics.VoxelQueries;
import dev.jayms.render.WorldSkyVisibility;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class QuarterSnowTest {
    private static final long SEED = 748291;
    private static final int VERSION = Terrain.detailVersion(8, AlpineSettings.Season.WINTER);

    @Test void snowAndIceAcrossChunkPlane() throws Exception {
        try (var world = new World(SEED,new ModelLibrary(),VERSION)) {
            Terrain t = world.terrain();
            var pos = ChunkPos.fromBlock(56,208,-480);
            var chunk = ChunkGenerator.generate(pos,t);
            world.addChunk(pos,chunk);
            assertEquals(213,t.surfaceHeight(56,-480));
            assertEquals(213*16+12,t.surfaceUnits(56,-480));
            assertEquals(Blocks.ICE,world.sample(56,207,-480));
            assertEquals(Blocks.PARTIAL,world.sample(56,208,-480));
            var hit = BlockRaycaster.cast(world,new Vector3f(56.1f,214.75f,-479.9f),new Vector3f(0,-1,0),2);
            assertNotNull(hit);
            assertEquals(1f,hit.distance());
            assertEquals(2,hit.depth());
            var sky = WorldSkyVisibility.build(world);
            assertEquals(1f,sky.sample(56.1f,213.75f,-479.9f));
            assertEquals(0f,sky.sample(56.1f,213.74f,-479.9f));
            assertFalse(VoxelQueries.collides(world,new VoxelQueries.Box(56,213.75f,-480,57,215,-479)));
            assertTrue(VoxelQueries.collides(world,new VoxelQueries.Box(56,213.74f,-480,57,215,-479)));

            var edit = new Protocol.Edit(56,208,-480,0,1,0,0,0);
            var snapshot = new ChunkSnapshot(world,pos,chunk);
            assertNotNull(snapshot.generatedAt(8,0,0));
            assertEquals(Blocks.piece(Blocks.ICE,1),world.region(edit));
            world.apply(edit);
            assertEquals(0,world.region(edit));
            assertNull(chunk.generatedAt(8,0,0));
            assertNotNull(snapshot.generatedAt(8,0,0));
            world.unloadChunk(pos);
            assertEquals(0,world.region(edit));
            assertEquals(Blocks.FIRN,world.material(56*16,208*16+8,-480*16));
            assertEquals(1,world.editsSnapshot().size());
        }
    }

    @Test void pieceIdsRoundTripOnlyForV6() {
        for (int type=Blocks.FIRN;type<=Blocks.GRAVEL;type++) {
            for (int depth=1;depth<=4;depth++) {
                int id = Blocks.piece(type,depth);
                assertTrue(Items.placeable(id));
                assertEquals(depth,Blocks.depth(id));
                assertEquals(type,Blocks.material(id));
                var edit = new Protocol.Edit(8,200,0,id,depth,0,0,0);
                assertTrue(edit.validFor(VERSION));
                assertFalse(edit.validFor(Terrain.snapshotVersion(8,AlpineSettings.Season.WINTER)));
            }
        }
        var legacy = new WorldVoxels(new Terrain(SEED,Terrain.snapshotVersion(8,AlpineSettings.Season.WINTER)));
        legacy.apply(new Protocol.Edit(56,208,-480,Blocks.FIRN));
        assertEquals(Blocks.PARTIAL,legacy.region(new Protocol.Edit(56,208,-480,0,1,0,0,0)));
    }

    @Test void flatCapMergesAndClipsAtFullBlock() {
        var t = new Terrain(SEED,VERSION);
        var c = new Chunk();
        c.terrainVersion = VERSION;
        var cells = new TerrainCell[4096];
        cells[0] = t.cell(56,213,-480);
        c.generate(cells);
        assertEquals(6,MeshDataGenerator.generate(c).indices().length/6);
        c.setBlock(1,0,0,Blocks.STONE);
        var mesh = MeshDataGenerator.generate(c);
        float[] v = mesh.vertices();
        int sides = 0;
        for (int i=0;i<v.length;i+=36) {
            if (v[i+3] != 0 && v[i] == 1) {
                sides++;
                assertEquals(-1f,v[i+3]);
                assertEquals(.75f,v[i+1]);
                assertEquals(1f,v[i+10]);
            }
        }
        assertEquals(1,sides);
    }
}
