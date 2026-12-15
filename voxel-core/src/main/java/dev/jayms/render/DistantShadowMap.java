package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

import dev.jayms.DistantTerrainRenderer;
import dev.jayms.ShaderProgram;
import dev.jayms.WorldBounds;
import dev.jayms.net.Terrain;
import java.nio.ByteBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** One world-space sun map shared by perspective and overview, independent of near cascades. */
final class DistantShadowMap implements AutoCloseable {
    private static final long REFRESH_NS = 250_000_000L;
    private static final float HEIGHT = (Terrain.MAX_Y + 1 - Terrain.MIN_Y) * .5f;

    record Key(DistantTerrainRenderer source, long revision, int x, int z, float radius,
               int sunX, int sunY, int sunZ) {
        static Key of(DistantTerrainRenderer source, long revision, WorldBounds bounds, Vector3f sun) {
            // Fixed anchor cells and angular bins avoid updating for sub-texel jitter.
            return new Key(source, revision,
                    64 * Math.round((bounds.minX() + bounds.maxX()) / 128),
                    64 * Math.round((bounds.minZ() + bounds.maxZ()) / 128),
                    (bounds.maxX() - bounds.minX()) * .5f,
                    Math.round(sun.x*512), Math.round(sun.y*512), Math.round(sun.z*512));
        }

        boolean needsUpdate(Key previous, long elapsed) {
            if (previous == null || source != previous.source || radius != previous.radius
                    || Math.abs(x - previous.x) > 128 || Math.abs(z - previous.z) > 128
                    || Math.abs(sunX - previous.sunX) > 32 || Math.abs(sunY - previous.sunY) > 32
                    || Math.abs(sunZ - previous.sunZ) > 32) return true;
            return elapsed >= REFRESH_NS && !equals(previous);
        }

        Matrix4f matrix(int resolution) {
            // Enclose the horizon square, full terrain height and anchor drift for any sun angle.
            float extent = (float) Math.hypot((radius + 192) * Math.sqrt(2), HEIGHT);
            float texel = 2 * extent / resolution;
            var direction = new Vector3f(sunX, sunY, sunZ).normalize();
            var up = Math.abs(direction.y) > .98f ? new Vector3f(0,0,1) : new Vector3f(0,1,0);
            var view = new Matrix4f().lookAlong(direction.negate(), up);
            var center = view.transformPosition(new Vector3f(x, Terrain.MIN_Y + HEIGHT, z));
            view.setTranslation(-texel * Math.round(center.x / texel),
                    -texel * Math.round(center.y / texel), -center.z);
            return new Matrix4f().ortho(-extent,extent,-extent,extent,-extent,extent).mul(view);
        }
    }

    private final int resolution;
    private ShaderProgram depth;
    private int texture, framebuffer, casters;
    private long refreshed, updates;
    private Key key;
    private Matrix4f matrix;

    DistantShadowMap(int resolution) {
        this.resolution = resolution;
    }

    private void initialize() {
        depth = new ShaderProgram("shaders/shadow.vert", "shaders/shadow.frag");
        texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT24, resolution, resolution, 0,
                GL_DEPTH_COMPONENT, GL_FLOAT, (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_REF_TO_TEXTURE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_FUNC, GL_LEQUAL);
        framebuffer = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, texture, 0);
        glDrawBuffer(GL_NONE);
        glReadBuffer(GL_NONE);
        TextureTarget.checkComplete("distant terrain shadows");
    }

    static boolean active(boolean shadows, float daylight, float sunY) {
        return shadows && daylight > .01f && sunY > .01f;
    }

    void update(DistantTerrainRenderer renderer, boolean shadows, Vector3f sun, float daylight) {
        if (renderer == null || !active(shadows, daylight, sun.y)) {
            key = null;
            return;
        }
        var next = Key.of(renderer, renderer.casterRevision(), renderer.bounds(), sun);
        long now = System.nanoTime();
        if (!next.needsUpdate(key, now - refreshed)) return;
        key = null;
        try {
            if (depth == null) initialize();
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            glViewport(0, 0, resolution, resolution);
            glEnable(GL_DEPTH_TEST);
            glEnable(GL_CULL_FACE);
            glClear(GL_DEPTH_BUFFER_BIT);
            matrix = next.matrix(resolution);
            depth.bind();
            depth.setInt("uInstanced", 0);
            depth.setMatrix4("uProjection", matrix);
            depth.setMatrix4("uView", new Matrix4f());
            casters = renderer.renderSunCasters(depth);
            key = next;
            refreshed = now;
            updates++;
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
    }

    void bind(ShaderProgram far) {
        SceneBindings.bindDistantShadow(far, texture);
        far.setInt("uDistantShadowEnabled", key != null && casters > 0 ? 1 : 0);
        if (key != null) far.setMatrix4("uDistantShadowMatrix", matrix);
    }

    String status() {
        return key == null ? "off" : resolution + " px  |  Tiles " + casters + "  |  Updates " + updates;
    }

    long estimatedBytes() { return texture == 0 ? 0 : 4L * resolution * resolution; }

    @Override public void close() {
        if (depth != null) depth.close();
        glDeleteTextures(texture);
        glDeleteFramebuffers(framebuffer);
    }
}
