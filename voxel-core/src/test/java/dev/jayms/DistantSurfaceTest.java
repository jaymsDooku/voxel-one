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
            int vertices = coarse.vertices().length/9;
            assertEquals(vertices,coarse.coarseLayers().length);
            assertEquals(vertices + 4L*(coarse.vertices().length+coarse.indices().length),
                    DetailedMeshScheduler.bytes(coarse));
            for (int i=0;i<vertices;i++) {
                int type=coarse.vertices()[i*9+4]==1 ? Blocks.GRASS : Blocks.DIRT;
                assertEquals(-2-MaterialTextures.layer(type),coarse.coarseLayers()[i]);
            }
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

    @Test void groundLayersAreExplicitAndExcludeNonTerrainColours() {
        for (int type:new int[]{Blocks.WATER,Blocks.LED,Blocks.ICE,Blocks.GLASS,Blocks.ASPHALT,
                Blocks.ROAD_LINE_X,Blocks.LEAVES,Blocks.PINE_NEEDLES,Blocks.WOOD,Blocks.BRICKS}) {
            var mesh=flat(6,type,8);
            for (byte code:mesh.coarseLayers()) assertEquals(-1,code);
        }
        for (int type:new int[]{Blocks.DIRT,Blocks.STONE,Blocks.SAND,Blocks.SNOW,Blocks.FIRN,
                Blocks.SHALE,Blocks.GRAVEL}) {
            var mesh=flat(6,type,64);
            for (byte code:mesh.coarseLayers()) assertEquals(-2-MaterialTextures.layer(type),code);
        }
    }

    @Test void authoredStoneDoesNotInheritTheGroundLayer() {
        var terrain = new Terrain(1234,6);
        terrain.stressGrid(new Terrain.SurfaceOverlay() {
            public boolean contains(int x,int z) { return true; }
            public int grade() { return 12; }
            public int surface(int x,int z) { return Blocks.STONE; }
        });
        var edit=new dev.jayms.net.Protocol.Edit(-2,40,3,Blocks.STONE);
        var prepared=new DistantTerrainMesher(terrain,List.of(edit))
                .prepare(new DistantTerrainPlan.Tile(-256,0,256));
        var mesh=prepared.data();
        int authored=0;
        for (int i=0;i<prepared.ranges().casters();i++) {
            int j=mesh.indices()[i];
            if (mesh.vertices()[9*j+1]>=40) {
                assertEquals(-1,mesh.coarseLayers()[j]);
                authored++;
            } else assertEquals(-2-MaterialTextures.layer(Blocks.STONE),mesh.coarseLayers()[j]);
        }
        assertEquals(36,authored);
    }

    @Test void flatSummerRockStaysBareAndUnlitBySlopeHints() {
        for (int step:new int[]{2,4,8,16,32,64}) {
            var data=flat(634,Blocks.GRANITE,step);
            float[] rgb=Blocks.color(Blocks.GRANITE);
            int layer=MaterialTextures.layer(Blocks.GRANITE);
            for (int i=0;i<data.vertices().length;i+=9) {
                for (int k=0;k<3;k++)
                    assertEquals(rgb[k]*(step<=4 ? 1 : MaterialTextures.mean(layer)),data.vertices()[i+6+k],1e-5);
                if (step<=4) assertEquals(.85f,data.surface()[i/3+1]);
                else assertEquals(-2-layer,data.coarseLayers()[i/9]);
            }
        }
    }

    @Test void naturalRisersShareSlopeHintsButSkirtsAndAuthoredWallsStayAxial() {
        var terrain=new Terrain(748291,632);
        var edit=new dev.jayms.net.Protocol.Edit(56,233,-480,Blocks.STONE);
        for (int step:new int[]{2,4,8,16}) {
            int size=step*16;
            var tile=new DistantTerrainPlan.Tile(0,-512,size);
            var full=new DistantTerrainMesher(terrain,List.of(edit)).prepare(tile);
            var data=full.data();
            int tops=0, sides=0;
            for (int i=0;i<data.indices().length;i+=6) {
                int vertex=data.indices()[i];
                int hint=step<=4 ? (int)Math.max(0,-data.surface()[vertex*3+1])
                        : (-2-data.coarseLayers()[vertex])/5;
                assertTrue(hint>=0 && hint<=24);
                if (i>=full.ranges().base() || data.vertices()[vertex*9+1]>=233) assertEquals(0,hint);
                if (hint==0) continue;
                if (data.vertices()[vertex*9+4]==1) tops++;
                else sides++;
            }
            assertTrue(tops>0 && sides>0,"Missing mountain lighting at step "+step);
        }
        float[][] h=new float[18][18];
        int[][] m=new int[18][18];
        h[1][2]=10;
        assertTrue(DistantTerrainMesher.slope(h,m,2,2,4)>0);
        m[1][2]=Blocks.WATER;
        assertEquals(0,DistantTerrainMesher.slope(h,m,2,2,4));
        m[1][2]=Blocks.SNOW;
        h[1][2]=80;
        assertEquals(0,DistantTerrainMesher.slope(h,m,2,2,4));
    }

    @Test void coarseLimitIncludesLayerBytes() {
        var mesh=DistantTerrainMesher.Builder.coarse();
        int quads=(int)(TerrainBuildQueue.RESULT/172);
        for (int i=0;i<quads;i++) mesh.face(Face.TOP,0,0,0,1,1,1,Blocks.GRASS);
        assertThrows(DistantTerrainMesher.Oversize.class,
                () -> mesh.face(Face.TOP,0,0,0,1,1,1,Blocks.GRASS));
        assertEquals(172L*quads,DetailedMeshScheduler.bytes(mesh.finish()));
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
