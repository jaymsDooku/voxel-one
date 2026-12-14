package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class VolumeBoundsTest {
    private static LightVolume field(int x, int y, int z, int w, int h, int d) {
        return LightVolume.bake(x, y, z, w, h, d, (a, b, c) -> 0);
    }

    @Test
    void reuseRequiresTheSameOriginAndDimensions() {
        var current = field(-2, -1, 0, 2, 2, 2);
        assertFalse(RenderPipeline.sameBounds(null, current));
        assertTrue(RenderPipeline.sameBounds(current, field(-2, -1, 0, 2, 2, 2)));
        assertFalse(RenderPipeline.sameBounds(current, field(-1, -1, 0, 2, 2, 2)));
        assertFalse(RenderPipeline.sameBounds(current, field(-2, 0, 0, 2, 2, 2)));
        assertFalse(RenderPipeline.sameBounds(current, field(-2, -1, 1, 2, 2, 2)));
        assertFalse(RenderPipeline.sameBounds(current, field(-2, -1, 0, 3, 2, 2)));
        assertFalse(RenderPipeline.sameBounds(current, field(-2, -1, 0, 2, 3, 2)));
        assertFalse(RenderPipeline.sameBounds(current, field(-2, -1, 0, 2, 2, 3)));
    }
}
