package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.model.*;
import dev.jayms.render.LightVolume;

import org.junit.jupiter.api.Test;

import java.io.*;

class LightingTest {
    private static int stone() {
        return WorldVoxels.encode(Blocks.STONE);
    }

    @Test
    void translatedVolumeIncludesLowerBoundaryAndExcludesUpperBoundary() {
        var combined = LightVolume.bake(-3, 2, 7, 1, 1, 1, (x, y, z) -> 0);
        var separate = LightVolume.bake(-3, 2, 7, 1, 1, 1, 1f, (x, y, z) -> 0, true);
        assertArrayEquals(new float[] {0, 0, 0, 1}, separate.sampleLighting(-3, 2, 7));
        assertArrayEquals(new float[4], separate.sampleLighting(-2, 2, 7));
        assertArrayEquals(new float[4], separate.sampleLighting(-3.01f, 2, 7));
        assertArrayEquals(new float[] {.24f, .32f, .45f, 1}, combined.sampleLighting(-3, 2, 8));
    }

    @Test
    void coloredLightSpreadsEquallyAcrossAllSixFaces() {
        int led = WorldVoxels.encode(new Protocol.Edit(1, 1, 1, Blocks.LED).withColor(0x486078));
        var field =
                LightVolume.bake(
                        0, 0, 0, 3, 3, 3, 1f,
                        (x, y, z) -> x == 1 && y == 1 && z == 1 ? led : 0, true);
        var east = field.sample(2, 1, 1);
        assertTrue(east[0] > 0 && east[1] > east[0] && east[2] > east[1]);
        assertArrayEquals(east, field.sample(0, 1, 1));
        assertArrayEquals(east, field.sample(1, 2, 1));
        assertArrayEquals(east, field.sample(1, 0, 1));
        assertArrayEquals(east, field.sample(1, 1, 2));
        assertArrayEquals(east, field.sample(1, 1, 0));
    }

    @Test
    void horizontalBounceUsesNegativeXAndPositiveZWithEqualWeight() {
        int brick = WorldVoxels.encode(Blocks.BRICKS);
        var west = LightVolume.bake(0, 0, 0, 3, 1, 1, (x, y, z) -> x == 0 ? brick : 0);
        var east = LightVolume.bake(0, 0, 0, 3, 1, 1, (x, y, z) -> x == 2 ? brick : 0);
        var positiveZ = LightVolume.bake(0, 0, 0, 1, 1, 3, (x, y, z) -> z == 2 ? brick : 0);
        var negativeZ = LightVolume.bake(0, 0, 0, 1, 1, 3, (x, y, z) -> z == 0 ? brick : 0);
        var lit = west.sample(1, 0, 0);
        var unlit = east.sample(1, 0, 0);
        assertTrue(lit[0] > unlit[0]);
        assertArrayEquals(lit, positiveZ.sample(0, 0, 1));
        assertArrayEquals(unlit, negativeZ.sample(0, 0, 1));
    }

    @Test
    void roofBlocksSkyAndColoredLightFallsOffBehindWalls() {
        var dark =
                LightVolume.bake(
                        0,
                        0,
                        0,
                        9,
                        9,
                        9,
                        (x, y, z) ->
                                x == 0 || z == 0 || x == 8 || z == 8 || y == 0 || y == 8
                                        ? stone()
                                        : 0);
        assertTrue(dark.sample(4, 4, 4)[2] < .04f);
        var red =
                LightVolume.bake(
                        0,
                        0,
                        0,
                        9,
                        9,
                        9,
                        (x, y, z) ->
                                x == 0 || z == 0 || x == 8 || z == 8 || y == 0 || y == 8 || x == 5
                                        ? stone()
                                        : x == 2 && y == 4 && z == 4 ? 0xfeff0000 : 0);
        assertTrue(red.sample(3, 4, 4)[0] > 1);
        assertTrue(red.sample(3, 4, 4)[2] < .04f);
        assertTrue(red.sample(4, 4, 4)[0] < red.sample(3, 4, 4)[0]);
        assertTrue(red.sample(6, 4, 4)[0] < .04f);
    }

    @Test
    void lightsMixAndSunlightBouncesSurfaceColour() {
        var volume =
                LightVolume.bake(
                        0,
                        0,
                        0,
                        9,
                        9,
                        9,
                        (x, y, z) ->
                                y == 8 || y == 0 || x == 0 || x == 8 || z == 0 || z == 8
                                        ? stone()
                                        : y == 4 && z == 4 && x == 2
                                                ? 0xfeff0000
                                                : y == 4 && z == 4 && x == 6 ? 0xfe0000ff : 0);
        var c = volume.sample(4, 4, 4);
        assertTrue(c[0] > .7f && c[2] > .7f);
        assertTrue(c[1] < .04f);
        var bounce =
                LightVolume.bake(
                        0,
                        0,
                        0,
                        9,
                        9,
                        9,
                        (x, y, z) -> y == 1 ? WorldVoxels.encode(Blocks.BRICKS) : 0);
        var bounced = bounce.sample(4, 2, 4);
        assertTrue(bounced[0] > .24f); // outdoor sky plus a diffuse first bounce
        assertTrue(bounced[0] - .24f > bounced[2] - .45f);
    }

    @Test
    void coloredWholeAndFineLightsHaveEmissionAndStableSurfaceColours() throws Exception {
        for (int depth : new int[] {0, 1, 4}) {
            var edit =
                    new Protocol.Edit(0, 0, 0, Blocks.piece(Blocks.LED, depth), depth, 0, 0, 0)
                            .withColor(0x12abcd);
            Chunk chunk = new Chunk();
            chunk.apply(edit);
            var mesh = MeshDataGenerator.generate(chunk);
            assertTrue(mesh.vertices().length > 0);
            for (int i = 0; i < mesh.vertices().length; i += 9) {
                assertEquals(0x12 / 255f, mesh.vertices()[i + 6], .001);
                assertEquals(0xab / 255f, mesh.vertices()[i + 7], .001);
                assertEquals(0xcd / 255f, mesh.vertices()[i + 8], .001);
                assertEquals(4, mesh.surface()[i / 3]);
            }
            var tree = chunk.cell(0, 0, 0);
            var bytes = new ByteArrayOutputStream();
            tree.write(new DataOutputStream(bytes));
            var copy =
                    SparseVoxelOctree.read(
                            new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
            assertEquals(0x12abcd, WorldVoxels.lightColor(copy.get(0, 0, 0)));
        }
    }

    @Test
    void wireColorValidationAndCellRollbackRetainExactRgb() throws Exception {
        var edit =
                new Protocol.Edit(-1, 40, 2, Blocks.piece(Blocks.LED, 2), 2, 1, 2, 3)
                        .withColor(0x0000ff);
        var out = new ByteArrayOutputStream();
        edit.write(new DataOutputStream(out));
        assertEquals(
                edit,
                Protocol.Edit.read(
                        new DataInputStream(new ByteArrayInputStream(out.toByteArray()))));
        World world = new World();
        world.apply(edit);
        assertEquals(
                edit,
                new Protocol.CellState(
                                edit.x(),
                                edit.y(),
                                edit.z(),
                                world.cell(edit.x(), edit.y(), edit.z()))
                        .edits().stream()
                                .filter(e -> Blocks.material(e.type()) == Blocks.LED)
                                .findFirst()
                                .orElseThrow());
        assertFalse(edit.withColor(-1).valid());
        assertFalse(edit.withColor(0x1000000).valid());
        assertFalse(new Protocol.Edit(0, 1, 2, Blocks.STONE).withColor(1).valid());
    }
}
