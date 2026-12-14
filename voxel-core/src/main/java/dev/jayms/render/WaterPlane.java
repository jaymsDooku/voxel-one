package dev.jayms.render;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/** One planar reflection per view, chosen by distance to the water-bearing chunk's center. */
final class WaterPlane {
    private float nearestSquared = Float.POSITIVE_INFINITY;
    private float height;

    void reset() {
        nearestSquared = Float.POSITIVE_INFINITY;
    }

    void consider(ChunkPos position, float localHeight, Vector3f eye) {
        if (!Float.isFinite(localHeight)) return;
        int baseY = position.chunkY() * Chunk.HEIGHT;
        float distance =
                eye.distanceSquared(
                        position.chunkX() * Chunk.WIDTH + Chunk.WIDTH / 2,
                        baseY + Chunk.HEIGHT / 2,
                        position.chunkZ() * Chunk.LENGTH + Chunk.LENGTH / 2);
        if (distance < nearestSquared) {
            nearestSquared = distance;
            height = baseY + localHeight;
        }
    }

    boolean found() {
        return nearestSquared < Float.POSITIVE_INFINITY;
    }

    float height() {
        return height;
    }

    boolean shouldReflect(float eyeY, boolean optics) {
        return found() && optics && eyeY >= height;
    }

    void reflect(Matrix4f view, Vector3f eye, Matrix4f reflectedView, Vector3f reflectedEye) {
        reflectedView.translation(0, 2 * height, 0).scale(1, -1, 1);
        view.mul(reflectedView, reflectedView);
        reflectedEye.set(eye.x, 2 * height - eye.y, eye.z);
    }
}
