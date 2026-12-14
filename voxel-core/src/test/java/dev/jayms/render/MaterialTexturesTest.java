package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.jayms.net.Blocks;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.zip.CRC32;

class MaterialTexturesTest {
    @Test
    void blockLayersMatchTheUploadedTileOrder() {
        int[] blocks = {
            Blocks.DIRT,
            Blocks.GRASS,
            Blocks.STONE,
            Blocks.SAND,
            Blocks.SNOW,
            Blocks.WOOD,
            Blocks.LEAVES,
            Blocks.PLANKS,
            Blocks.BRICKS,
            Blocks.GLASS,
            Blocks.LED,
            Blocks.ASPHALT
        };
        assertEquals(blocks.length, MaterialTile.COUNT);
        for (int layer = 0; layer < blocks.length; layer++) {
            assertEquals(layer, MaterialTextures.layer(blocks[layer]));
        }
        int asphalt = MaterialTextures.layer(Blocks.ASPHALT);
        assertEquals(asphalt, MaterialTextures.layer(Blocks.ROAD_LINE_X));
        assertEquals(asphalt, MaterialTextures.layer(Blocks.ROAD_LINE_Z));
        assertEquals(-1, MaterialTextures.layer(-1));
    }

    @Test
    void activeTilesKeepTheirOriginalRgbaPixels() {
        ByteBuffer pixels = ByteBuffer.allocate(MaterialTile.RGBA_BYTES);
        MaterialTile.writePixels(pixels);
        assertEquals(pixels.capacity(), pixels.position());
        // Captured from the original texture array, excluding its two unused stripe layers.
        CRC32 checksum = new CRC32();
        checksum.update(pixels.flip());
        assertEquals(2903228457L, checksum.getValue());
    }
}
