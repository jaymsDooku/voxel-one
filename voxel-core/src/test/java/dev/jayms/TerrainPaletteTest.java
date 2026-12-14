package dev.jayms;

import static dev.jayms.net.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.net.Terrain;
import dev.jayms.net.model.ModelLibrary;
import java.util.*;
import org.junit.jupiter.api.Test;

class TerrainPaletteTest {
    private static Terrain fixture() {
        Terrain terrain = new Terrain(42,5);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x, int z) { return true; }
            public int grade() { return 12; }
            public int surface(int x, int z) {
                if (x >= 16) return SAND;
                return x == 2 && z == 2 ? GRANITE : GRASS;
            }
        });
        return terrain;
    }

    @Test void centralOutcropDoesNotReplaceSurroundingMeadow() {
        var terrain = fixture();
        var samples = TerrainPalette.samples(terrain, 0, 0, 4);
        assertEquals(GRANITE, samples[4]);
        assertEquals(GRASS, TerrainPalette.majority(samples));
        var mesh = new DistantTerrainMesher(terrain,List.of()).build(new DistantTerrainPlan.Tile(0,0,64));
        float[] v = mesh.vertices();
        assertArrayEquals(color(GRANITE), Arrays.copyOfRange(v,6,9));
        for (int j = 1; j < 4; j++)
            assertArrayEquals(color(GRASS), Arrays.copyOfRange(v,9*j+6,9*j+9), .0001f);
        assertTrue(hasTransition(mesh,16));
    }

    private boolean hasTransition(MeshData mesh, int boundary) {
        var v = mesh.vertices();
        for (int i=0; i<v.length; i+=9)
            if (v[i+4] == 1 && v[i] == boundary && v[i+1] == 13
                    && Math.abs(v[i+6] - (.8f*color(GRASS)[0]+.2f*color(SAND)[0])) < .0001f)
                return true;
        return false;
    }

    @Test void nearWorkerSnapshotBlendsAcrossSealedChunkBoundary() throws Exception {
        try (var world = new World(42,new ModelLibrary(),5)) {
            var terrain = fixture();
            world.terrain().stressGrid(terrain.stressGrid());
            var p = new ChunkPos(0,0,0);
            var chunk = ChunkGenerator.generate(p,terrain);
            world.addChunk(p,chunk);
            var east = new ChunkPos(1,0,0);
            world.addChunk(east,ChunkGenerator.generate(east,terrain));
            var near = MeshDataGenerator.generate(new ChunkSnapshot(world,p,chunk,true));
            assertTrue(hasTransition(near,16));
            boolean middle = false;
            var v = near.vertices();
            for (int i=0; i<v.length; i+=9) {
                if (v[i+4] != 1 || v[i+1] != 13 || v[i+2] != 8) continue;
                if (v[i] == 15) assertEquals(color(GRASS)[0],v[i+6],.0001f);
                if (v[i] == 16 && v[i+6] > color(GRASS)[0]) middle = true;
            }
            assertTrue(middle);
            assertEquals(GRASS,chunk.getBlock(15,12,0));
        }
    }

    @Test void taggedLateSuccessionRendersTallConifers() {
        var terrain = Terrain.evolved(748291,16,dev.jayms.net.AlpineSettings.Season.AUTUMN);
        for (int x=-160; x<160; x++) for (int z=-100; z<24; z++) {
            int h = terrain.surfaceHeight(x,z);
            if (terrain.block(x,h+11,z) != PINE_NEEDLES) continue;
            int tx = Math.floorDiv(x,16)*16, tz = Math.floorDiv(z,16)*16;
            var v = new DistantTerrainMesher(terrain,List.of())
                    .build(new DistantTerrainPlan.Tile(tx,tz,16)).vertices();
            for (int i=0; i<v.length; i+=36)
                if (v[i+4] == 1 && v[i] == x-tx && v[i+2] == z-tz+1 && v[i+1] == h+12
                        && Arrays.equals(color(PINE_NEEDLES),Arrays.copyOfRange(v,i+6,i+9))) return;
        }
        fail("No tall evergreen crown reached the fine mesh");
    }

    @Test void dedicatedMaterialsReachDetailedMeshWithDistinctColours() {
        Set<String> colors = new HashSet<>();
        for (int id=FIRN; id<=GRAVEL; id++) {
            Chunk chunk = new Chunk();
            chunk.setBlock(1,2,3,id);
            var mesh = MeshDataGenerator.generate(chunk);
            float[] rgb = Arrays.copyOfRange(mesh.vertices(),6,9);
            assertArrayEquals(color(id),rgb);
            assertTrue(colors.add(Arrays.toString(rgb)));
            assertTrue(mesh.surface()[2] >= 0);
        }
    }
}
