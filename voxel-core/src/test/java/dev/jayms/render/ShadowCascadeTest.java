package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ShadowCascadeTest {
    @Test
    void lastCascadeCoversTheConfiguredDistance() {
        assertEquals(256, RenderPipeline.cascadeExtent(0, 1, 256));
        assertEquals(32, RenderPipeline.cascadeExtent(0, 2, 256));
        assertEquals(256, RenderPipeline.cascadeExtent(1, 2, 256));
        assertEquals(96, RenderPipeline.cascadeExtent(1, 3, 256));
        assertEquals(256, RenderPipeline.cascadeExtent(2, 3, 256));
        assertEquals(64, RenderPipeline.cascadeExtent(1, 3, 64));
    }

    @Test
    void cellBoundariesUseFloorOnBothSidesOfTheOrigin() {
        assertEquals(-2, RenderPipeline.shadowCell(-.51f, .5f));
        assertEquals(-1, RenderPipeline.shadowCell(-.5f, .5f));
        assertEquals(-1, RenderPipeline.shadowCell(-.01f, .5f));
        assertEquals(0, RenderPipeline.shadowCell(.49f, .5f));
        assertEquals(1, RenderPipeline.shadowCell(.5f, .5f));
        assertEquals(3_200_000_000f, RenderPipeline.shadowCell(50_000_000f, 1f / 64));
    }
}
