package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.ChunkPos;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class WaterPlaneTest {
    private final WaterPlane plane = new WaterPlane();

    @Test
    void nearestChunkCenterWinsEvenWhenItsSurfaceIsFartherFromTheEye() {
        var eye = new Vector3f(-8, -8, 8);
        plane.consider(new ChunkPos(0, -1, 0), 8, eye);
        plane.consider(new ChunkPos(-1, -1, 0), 3.5f, eye);
        plane.consider(new ChunkPos(-2, -1, 0), 8, eye);
        assertEquals(-12.5f, plane.height());
    }

    @Test
    void equalDistancesKeepTheFirstPlane() {
        var eye = new Vector3f(16, 8, 8);
        plane.consider(new ChunkPos(0, 0, 0), 5, eye);
        plane.consider(new ChunkPos(1, 0, 0), 9, eye);
        assertEquals(5, plane.height());
    }

    @Test
    void aDryViewCannotReuseThePreviousReflection() {
        var eye = new Vector3f(8, 9, 8);
        var chunk = new ChunkPos(0, 0, 0);
        plane.consider(chunk, 7, eye);
        assertTrue(plane.found());
        plane.reset();
        plane.consider(chunk, Float.NaN, eye);
        plane.consider(chunk, Float.POSITIVE_INFINITY, eye);
        assertFalse(plane.found());
        assertFalse(plane.shouldReflect(eye.y, true));
    }

    @Test
    void onlyCaptureRequiresOpticsAndAnEyeAtOrAboveTheSurface() {
        plane.consider(new ChunkPos(0, 4, 0), 10, new Vector3f(8, 80, 8));
        assertTrue(plane.shouldReflect(74, true));
        assertTrue(plane.shouldReflect(80, true));
        assertFalse(plane.shouldReflect(73, true));
        assertFalse(plane.shouldReflect(80, false));
        assertTrue(plane.found());
    }

    @Test
    void reflectionMirrorsTheEyeAndLeavesPointsOnThePlaneFixed() {
        var eye = new Vector3f(4, 13, 7);
        var view = new Matrix4f().lookAt(eye, new Vector3f(2, 8, 3), new Vector3f(0, 1, 0));
        plane.consider(new ChunkPos(0, 0, 0), 8, eye);
        var reflectedView = new Matrix4f();
        var reflectedEye = new Vector3f();
        plane.reflect(view, eye, reflectedView, reflectedEye);
        assertEquals(new Vector3f(4, 3, 7), reflectedEye);
        assertTrue(reflectedView.transformPosition(new Vector3f(reflectedEye)).length() < 1e-5f);
        var surface = new Vector3f(3, 8, 1);
        assertTrue(
                view.transformPosition(new Vector3f(surface))
                                .distance(reflectedView.transformPosition(new Vector3f(surface)))
                        < 1e-5f);
    }
}
