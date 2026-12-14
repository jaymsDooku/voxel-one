package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.World;

import org.junit.jupiter.api.Test;

class LightingFocusTest {
    @Test
    void clampsBothAxesAroundTheCameraAndReverses() throws Exception {
        try (var world = new World(42)) {
            var f = new LightingFocus();
            f.sample(world, 0, 0, 1, 0);
            f.sample(world, 1, -1, 1_000_000_001L, 60_000_000_000L);
            assertEquals(81, f.requestedX);
            assertEquals(-81, f.requestedZ);
            f.constrain(world, null, 1, -1, true);
            assertEquals(33, f.requestedX);
            assertEquals(-33, f.requestedZ);
            f.sample(world, 0, 0, 2_000_000_001L, 0);
            assertEquals(-24.375f, f.requestedX);
            assertEquals(24.375f, f.requestedZ);
            f.constrain(world, null, 0, 0, false);
            assertEquals(0, f.requestedX);
            assertEquals(0, f.requestedZ);
        }
    }

    @Test
    void resetsVelocityOnTeleportsAndWorldChanges() throws Exception {
        try (var world = new World(42);
                var other = new World(43)) {
            var f = new LightingFocus();
            f.sample(world, 0, 0, 1, 0);
            f.sample(world, 64, 1, 2, 0);
            assertFalse(f.stationary());
            f.sample(world, 129, 2, 3, 0);
            assertTrue(f.stationary());
            assertEquals(2, f.requestedZ);
            f.sample(other, 130, 3, 4, 0);
            assertTrue(f.stationary());
            f.reset();
            f.sample(other, 140, 5, 5, 0);
            assertTrue(f.stationary());
        }
    }
}
