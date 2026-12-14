package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol.Edit;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

class LightGridTest {
    private final LightGrid grid = new LightGrid();

    @Test
    void alpineWindowKeepsOnlyHighLed() {
        grid.reset(0, 0, 128);
        grid.capture(new Edit(0, 30, 0, Blocks.LED));
        grid.capture(new Edit(0, 255, 0, Blocks.LED));
        assertEquals(1, grid.snapshot().size());
        buildGrid();
        int top = (6 * 16 + 15) * 12 + 6;
        assertEquals(1, grid.ranges[2 * top + 1]);
    }

    @Test
    void fractionalLedPacksPositionRadiusAndColorIntoTwoTexels() {
        grid.reset(-16, 32);
        grid.capture(new Edit(-17, 10, 30, Blocks.piece(Blocks.LED, 2), 2, 1, 2, 3, 0xff8000));
        assertEquals(8, grid.uploadFloats());
        assertArrayEquals(
                new float[] {-16.625f, 10.625f, 30.875f, 12, 1, 128f / 255, 0, 0},
                Arrays.copyOf(grid.lightData, 8));
    }

    @Test
    void captureIncludesLightsThatReachTheGridFromOutside() {
        grid.reset(-16, 32);
        grid.capture(new Edit(-77, 0, 32, Blocks.LED));
        grid.capture(new Edit(-76, 0, 32, Blocks.LED));
        grid.capture(new Edit(-16, 108, 32, Blocks.LED));
        grid.capture(new Edit(-16, -45, 32, Blocks.LED));
        grid.capture(new Edit(-16, 0, 92, Blocks.LED));
        grid.capture(new Edit(-16, 0, 32, Blocks.STONE));
        assertEquals(1, grid.snapshot().size());
        buildGrid();
        // X varies fastest. Only the westernmost cell in this row is within range.
        int cell = (6 * 16 + 4) * 12;
        assertEquals(1, grid.ranges[2 * cell + 1]);
        assertEquals(0, grid.ranges[2 * (cell + 1) + 1]);
    }

    @Test
    void denseClustersPreserveCaptureOrderAndBothShaderLimits() {
        grid.reset(0, 0);
        for (int i = 0; i < 300; i++)
            grid.capture(new Edit(i % 8, i / 8 % 8, i / 64, Blocks.LED).withColor(i));
        assertEquals(256, grid.snapshot().size());
        assertEquals(256 * 8, grid.uploadFloats());
        buildGrid();
        int center = (6 * 16 + 4) * 12 + 6;
        int offset = grid.ranges[2 * center];
        assertEquals(32, grid.ranges[2 * center + 1]);
        for (int i = 0; i < 32; i++) assertEquals(i, grid.indices[offset + i]);
        assertEquals(offset + 32, grid.ranges[2 * (center + 1)]);
    }

    @Test
    void rebuildingAnEmptyGridRemovesReferencesWithoutChangingPublishedLights() {
        grid.reset(0, 0);
        grid.capture(new Edit(1, 1, 1, Blocks.LED));
        buildGrid();
        var published = grid.snapshot();
        assertTrue(grid.indexCount() > 0);
        grid.reset(16, 0);
        buildGrid();
        assertEquals(1, published.size());
        assertTrue(grid.empty());
        assertEquals(0, grid.indexCount());
        assertArrayEquals(new int[12 * 16 * 12 * 2], grid.ranges);
    }

    private void buildGrid() {
        for (int cell = 0; cell < LightGrid.CELL_COUNT; cell++) grid.buildCell(cell);
    }
}
