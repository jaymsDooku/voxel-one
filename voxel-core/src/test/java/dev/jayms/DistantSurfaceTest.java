package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;
import dev.jayms.render.MaterialTextures;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class DistantSurfaceTest {
    private static MeshData flat(int version, int type, int step) {
        var terrain = new Terrain(1234, version);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x, int z) { return true; }
            public int grade() { return 12; }
            public int surface(int x, int z) { return type; }
        });
        return new DistantTerrainMesher(terrain, List.of())
                .build(new DistantTerrainPlan.Tile(-16 * step, 0, 16 * step));
    }

    @Test
    void texturedTiersCarryRealLayersAndAccountForTwelveExtraBytesPerVertex() {
        for (int version : new int[]{3, 6}) {
            for (int step : new int[]{1, 2, 4}) {
                MeshData mesh = flat(version, Blocks.GRASS, step);
                int vertices = mesh.vertices().length / 9;
                assertEquals(vertices * 3, mesh.surface().length);
                long baseBytes = 4L * (mesh.vertices().length + mesh.indices().length);
                assertEquals(baseBytes + 12L * vertices, DetailedMeshScheduler.bytes(mesh));
                int tops = 0;
                for (int i = 0; i < vertices; i++) {
                    boolean top = mesh.vertices()[i * 9 + 4] == 1;
                    if (top) tops++;
                    int layer = MaterialTextures.layer(top ? Blocks.GRASS : Blocks.DIRT);
                    assertEquals(layer, mesh.surface()[i * 3 + 2]);
                }
                assertEquals(256 * 4, tops);
                assertTrue(vertices > tops);
            }
            MeshData coarse = flat(version, Blocks.GRASS, 8);
            assertNull(coarse.surface());
            float mean = MaterialTextures.mean(MaterialTextures.layer(Blocks.GRASS));
            assertEquals(Blocks.color(Blocks.GRASS)[0] * mean, coarse.vertices()[6], .0001f);
        }
    }

    @Test
    void waterAndLightsKeepOriginalColoursAndSkipMaterialSampling() {
        for (int version : new int[]{3, 6}) for (int type : new int[]{Blocks.WATER, Blocks.LED}) {
            for (int step : new int[]{1, 4, 8}) {
                MeshData mesh = flat(version, type, step);
                for (int i = 0; i < mesh.vertices().length; i += 9) {
                    assertArrayEquals(Blocks.color(type), Arrays.copyOfRange(mesh.vertices(), i+6, i+9), .0001f);
                    if (step <= 4) assertEquals(-1, mesh.surface()[i/3+2]);
                }
            }
        }
    }

    @Test
    void neighbouringTilesShareFractionalCornerOcclusion() {
        float[][] left = new float[18][18], right = new float[18][18];
        for (float[] row : left) Arrays.fill(row, 10);
        for (float[] row : right) Arrays.fill(row, 10);
        assertEquals(1, DistantTerrainMesher.cornerShade(left,16,4,10,1));
        left[17][5] = right[1][5] = 10.25f;
        float shade = DistantTerrainMesher.cornerShade(left,16,4,10,1);
        assertEquals(.96f, shade, .00001f);
        assertEquals(shade, DistantTerrainMesher.cornerShade(right,0,4,10,1));
        right[1][5] = 200;
        assertEquals(.84f, DistantTerrainMesher.cornerShade(right,0,4,10,1), .00001f);
    }
}
