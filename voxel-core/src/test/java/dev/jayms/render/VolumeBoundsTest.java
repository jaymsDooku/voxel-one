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
        assertFalse(VolumeCoverage.sameBounds(null, current));
        assertTrue(VolumeCoverage.sameBounds(current, field(-2, -1, 0, 2, 2, 2)));
        assertFalse(VolumeCoverage.sameBounds(current, field(-1, -1, 0, 2, 2, 2)));
        assertFalse(VolumeCoverage.sameBounds(current, field(-2, 0, 0, 2, 2, 2)));
        assertFalse(VolumeCoverage.sameBounds(current, field(-2, -1, 1, 2, 2, 2)));
        assertFalse(VolumeCoverage.sameBounds(current, field(-2, -1, 0, 3, 2, 2)));
        assertFalse(VolumeCoverage.sameBounds(current, field(-2, -1, 0, 2, 3, 2)));
        assertFalse(VolumeCoverage.sameBounds(current, field(-2, -1, 0, 2, 2, 3)));
    }

    @Test
    void horizontalBoundsIncludeOnlyTheLowerEdges() {
        var v = field(-10, 2, -20, 4, 2, 5);
        assertTrue(VolumeCoverage.contains(v, -10, -20));
        assertTrue(VolumeCoverage.contains(v, -6.1f, -15.1f));
        assertFalse(VolumeCoverage.contains(v, -6, -20));
        assertFalse(VolumeCoverage.contains(v, -10, -15));
        assertFalse(VolumeCoverage.contains(v, -10.1f, -20));
        assertFalse(VolumeCoverage.contains(v, -10, -20.1f));
    }

    @Test
    void readinessMatchesAllNineDiagnosticSamples() {
        var v = field(-32, 0, -32, 64, 1, 64);
        assertEquals(0, VolumeCoverage.coveredSamples(null, 0, 0));
        assertFalse(VolumeCoverage.coversNeighborhood(null, 0, 0));
        assertTrue(VolumeCoverage.coversNeighborhood(v, -8, -8));
        assertEquals(9, VolumeCoverage.coveredSamples(v, -8, -8));
        assertFalse(VolumeCoverage.coversNeighborhood(v, 8, 0));
        assertEquals(6, VolumeCoverage.coveredSamples(v, 8, 0));
        assertEquals(4, VolumeCoverage.coveredSamples(v, 8, 8));
        for (int x = -60; x <= 60; x++)
            for (int z = -60; z <= 60; z++) {
                assertEquals(
                        VolumeCoverage.coveredSamples(v, x, z) == 9,
                        VolumeCoverage.coversNeighborhood(v, x, z));
            }
    }
}
