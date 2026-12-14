package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class CubeFaceTest {
    @Test
    void facesFollowOpenGlTextureOrder() {
        assertArrayEquals(
                new CubeFace[] {
                    CubeFace.POSITIVE_X,
                    CubeFace.NEGATIVE_X,
                    CubeFace.POSITIVE_Y,
                    CubeFace.NEGATIVE_Y,
                    CubeFace.POSITIVE_Z,
                    CubeFace.NEGATIVE_Z
                },
                CubeFace.values());
    }

    @Test
    void eachFaceAgreesWithEnvironmentShaderForOffAxisRays() {
        // Same asymmetric sample on all six faces catches both swaps and upside-down views.
        float u = .25f, v = -.75f;
        Vector3f[] rays = {
            new Vector3f(1, -v, -u), new Vector3f(-1, -v, u),
            new Vector3f(u, 1, v), new Vector3f(u, -1, -v),
            new Vector3f(u, -v, 1), new Vector3f(-u, -v, -1)
        };
        Matrix4f view = new Matrix4f();
        for (CubeFace face : CubeFace.values()) {
            face.setView(view, new Vector3f(4, 7, -11));
            Vector3f cameraRay = view.transformDirection(rays[face.ordinal()]);
            assertTrue(cameraRay.equals(new Vector3f(u, v, -1), 1e-6f), face.name());
        }
    }

    @Test
    void reusingTheViewReplacesThePreviousCenterAndOrientation() {
        Matrix4f view = new Matrix4f();
        CubeFace.POSITIVE_Y.setView(view, new Vector3f(50, 20, 0));
        Vector3f center = new Vector3f(-4.5f, 55, 18);
        CubeFace.NEGATIVE_Z.setView(view, center);
        assertTrue(view.transformPosition(new Vector3f(center)).length() < 1e-6f);
        assertEquals(new Vector3f(-4.5f, 55, 18), center);
    }
}
