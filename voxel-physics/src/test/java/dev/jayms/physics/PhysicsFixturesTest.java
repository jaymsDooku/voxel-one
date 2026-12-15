package dev.jayms.physics;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static dev.jayms.physics.PhysicsFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PhysicsFixturesTest {
    @Test void stackSettlesOnFloor() {
        var world = stack();
        for (int i = 0; i < TICKS; i++) world.step(DT);
        for (int level = 0; level < 4; level++) {
            var box = world.bodies.get(level + 1);
            assertEquals(level + .5, box.position.y, .01);
            assertEquals(0, box.velocity.length(), .03);
        }
    }

    @Test void loadedSpanDeflectsBetweenFixedSupports() {
        var world = bridge();
        for (int i = 0; i < TICKS; i++) world.step(DT);
        assertEquals(new Vector3f(-4, 3, 0), world.bodies.get(0).position);
        assertEquals(new Vector3f(4, 3, 0), world.bodies.get(8).position);
        float sag = 3 - world.bodies.get(4).position.y;
        assertTrue(sag > .05f && sag < 1, "midspan sag " + sag);
        for (var joint : world.joints) assertFalse(joint.broken());
    }

    @Test void basinConservesWaterAndKeepsFarSideDry() {
        checkBasin(basin());
    }

    @Test void breachTriggersContainmentFailure() {
        var grid = basin();
        grid.solid[grid.index(WALL, 0, 2)] = false;
        var failure = assertThrows(AssertionError.class, () -> checkBasin(grid));
        assertTrue(failure.getMessage().contains("water crossed partition"), failure::getMessage);
        System.out.println("Expected breach detected: " + failure.getMessage());
    }

    private static void checkBasin(FluidGrid grid) {
        for (int i = 0; i < TICKS; i++) grid.step(DT);
        double total = 0, escaped = 0;
        for (int i = 0; i < grid.water.length; i++) {
            float water = grid.water[i];
            assertTrue(water >= 0 && water <= 1);
            total += water;
            if (i % grid.nx > WALL) escaped += water;
        }
        assertEquals(144, total, .002);
        assertTrue(grid.water[grid.index(0, 0, 0)] > .9f);
        assertEquals(0, escaped, 0, "water crossed partition");
    }
}
