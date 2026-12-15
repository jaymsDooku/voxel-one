package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;

class LightingAtlasTest {
    private static final int[] SKY = {11, 12, 13, 14, 15, 16, 17};

    @Test
    void pooledAtlasWidensOnlyWhenTheReservedDepthExceedsTheLimit() {
        int required = 96 + (int) Math.ceil(WorldSkyVisibility.MAX_INTS / (96.0 * 128));
        var normal = LightingStores.atlasShape(required);
        assertEquals(96, normal.width());
        assertEquals(128, normal.height());
        assertEquals(required, normal.reservedDepth());

        var wide = LightingStores.atlasShape(required - 1);
        assertEquals(256, wide.width());
        assertEquals(256, wide.height());
        assertTrue(wide.reservedDepth() <= required - 1);
    }

    @Test
    void splitTransfersMatchFullAtlasWithAndWithoutPadding() {
        var volume = LightVolume.bake(0, 0, 0, 2, 2, 2, (x, y, z) -> 0);
        for (int i = 0; i < volume.roots.length; i++) volume.roots[i] = i + 1;
        checkSlices(
                volume, 2, 2, new int[] {1, 2, 3, 4, 5, 6, 7, 8, 11, 12, 13, 14, 15, 16, 17, 0});
        checkSlices(
                volume,
                3,
                3,
                new int[] {
                    1, 2, 0, 3, 4, 0, 0, 0, 0, 5, 6, 0, 7, 8, 0, 0, 0, 0, 11, 12, 13, 14, 15, 16,
                    17, 0, 0
                });
    }

    @Test
    void rectangularAtlasCanPadEitherAxis() {
        var volume = LightVolume.bake(0, 0, 0, 2, 2, 1, (x, y, z) -> 0);
        for (int i = 0; i < volume.roots.length; i++) volume.roots[i] = i + 1;
        checkSlices(
                volume,
                3,
                2,
                new int[] {1, 2, 0, 3, 4, 0, 11, 12, 13, 14, 15, 16, 17, 0, 0, 0, 0, 0});
        checkSlices(
                volume,
                2,
                3,
                new int[] {1, 2, 3, 4, 0, 0, 11, 12, 13, 14, 15, 16, 17, 0, 0, 0, 0, 0});
    }

    @Test
    void skyOnlyTransfersStartAtTheFirstTexel() {
        checkSlices(null, 2, 2, new int[] {11, 12, 13, 14, 15, 16, 17, 0});
    }

    private static void checkSlices(LightVolume volume, int width, int height, int[] expected) {
        int depth = expected.length / (width * height);
        var buffer = BufferUtils.createIntBuffer(expected.length);
        for (int z = 0; z < depth; z++)
            for (int y = 0; y < height; y++)
                for (int rows = 1; rows <= height - y; rows++) {
                    int maxPlanes = rows == height ? depth - z : 1;
                    for (int planes = 1; planes <= maxPlanes; planes++) {
                        buffer.clear();
                        while (buffer.hasRemaining()) buffer.put(-1);
                        LightingAtlas.pack(buffer, volume, SKY, width, height, y, z, rows, planes);
                        assertEquals(0, buffer.position());
                        assertEquals(planes * rows * width, buffer.remaining());
                        int start = (z * height + y) * width;
                        for (int i = 0; i < buffer.limit(); i++)
                            assertEquals(expected[start + i], buffer.get(i));
                    }
                }
    }
}
