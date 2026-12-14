package dev.jayms.render;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/** OpenGL cubemap order and orientation, matching atmosphere-environment.frag. */
enum CubeFace {
    POSITIVE_X(1, 0, 0, 0, -1, 0),
    NEGATIVE_X(-1, 0, 0, 0, -1, 0),
    POSITIVE_Y(0, 1, 0, 0, 0, 1),
    NEGATIVE_Y(0, -1, 0, 0, 0, -1),
    POSITIVE_Z(0, 0, 1, 0, -1, 0),
    NEGATIVE_Z(0, 0, -1, 0, -1, 0);

    private final Vector3f direction;
    private final Vector3f up;

    CubeFace(int x, int y, int z, int upX, int upY, int upZ) {
        direction = new Vector3f(x, y, z);
        up = new Vector3f(upX, upY, upZ);
    }

    void setView(Matrix4f view, Vector3f center) {
        view.setLookAt(
                center.x,
                center.y,
                center.z,
                center.x + direction.x,
                center.y + direction.y,
                center.z + direction.z,
                up.x,
                up.y,
                up.z);
    }
}
