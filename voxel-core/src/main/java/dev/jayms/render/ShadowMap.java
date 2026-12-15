package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

import dev.jayms.Chunk;
import dev.jayms.ShaderProgram;
import dev.jayms.VoxelModelRenderer;
import dev.jayms.World;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;

/** Owns the cascaded depth map, its draw state and the revision of its last complete render. */
final class ShadowMap implements AutoCloseable {
    private record ShadowRevision(
            World world,
            long edits,
            long scene,
            long models,
            int cascades,
            int distance,
            float cellX,
            float cellZ,
            float y,
            float sunX,
            float sunY,
            float sunZ,
            boolean night) {}

    private ShadowRevision shadowRevision;
    private final ShaderProgram shadow =
            new ShaderProgram("shaders/shadow.vert", "shaders/shadow.frag");
    private final Matrix4f[] shadowMatrices = {new Matrix4f(), new Matrix4f(), new Matrix4f()};

    private final int shadowTexture = glGenTextures();
    private final int shadowFbo = glGenFramebuffers();
    private final RenderSettings settings;
    private final int shadowResolution;

    ShadowMap(RenderSettings settings, GraphicsProfile profile) {
        this.settings = settings;
        try {
            shadowResolution = profile == null ? defaultResolution() : profile.shadowSize();
            initializeShadowMap();
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    private static int defaultResolution() {
        boolean software =
                glGetString(GL_RENDERER)
                        .toLowerCase(java.util.Locale.ROOT)
                        .matches(".*(llvmpipe|softpipe|swrast|software).*");

        return software ? 1024 : 2048;
    }

    long estimatedBytes() {
        return (long) shadowResolution * shadowResolution * shadowMatrices.length * 4;
    }

    int texture() {
        return shadowTexture;
    }

    void bindMatrices(ShaderProgram shader) {
        for (int i = 0; i < shadowMatrices.length; i++)
            shader.setMatrix4("uShadowMatrix[" + i + "]", shadowMatrices[i]);
    }

    private void initializeShadowMap() {
        glBindTexture(GL_TEXTURE_2D_ARRAY, shadowTexture);
        glTexImage3D(
                GL_TEXTURE_2D_ARRAY,
                0,
                GL_DEPTH_COMPONENT24,
                shadowResolution,
                shadowResolution,
                shadowMatrices.length,
                0,
                GL_DEPTH_COMPONENT,
                GL_FLOAT,
                (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glBindFramebuffer(GL_FRAMEBUFFER, shadowFbo);
        glFramebufferTextureLayer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, shadowTexture, 0, 0);
        glDrawBuffer(GL_NONE);
        glReadBuffer(GL_NONE);
        TextureTarget.checkComplete("shadow map");
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }

    void update(
            World world,
            VoxelModelRenderer models,
            Vector3f position,
            long sceneGeneration,
            Vector3f sun,
            float daylight) {
        float nearTexel =
                cascadeExtent(0, settings.shadowCascades, settings.shadowDistance)
                        * 2
                        / shadowResolution;
        var key =
                new ShadowRevision(
                        world,
                        world.editsVersion(),
                        sceneGeneration,
                        world.models().revision(),
                        settings.shadowCascades,
                        settings.shadowDistance,
                        shadowCell(position.x, nearTexel),
                        shadowCell(position.z, nearTexel),
                        position.y,
                        sun.x,
                        sun.y,
                        sun.z,
                        daylight <= .01f);
        if (key.equals(shadowRevision)) return;
        // A failed cascade draw may leave the previous map partially overwritten.
        shadowRevision = null;

        glBindFramebuffer(GL_FRAMEBUFFER, shadowFbo);
        try {
            glViewport(0, 0, shadowResolution, shadowResolution);
            glEnable(GL_DEPTH_TEST);
            glEnable(GL_CULL_FACE);
            shadow.bind();
            shadow.setInt("uInstanced", 0);
            Vector3f direction = daylight > .01f ? sun : new Vector3f(sun).negate();
            Vector3f up =
                    Math.abs(direction.y) > .98f ? new Vector3f(0, 0, 1) : new Vector3f(0, 1, 0);
            for (int cascade = 0; cascade < settings.shadowCascades; cascade++) {
                renderCascade(world, models, position, cascade, direction, up);
            }
            shadowRevision = key;
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
    }

    // The last active cascade always reaches the configured distance.
    static float cascadeExtent(int cascade, int count, int distance) {
        if (cascade == count - 1) return distance;
        return Math.min(cascade == 0 ? 32 : 96, distance);
    }

    static float shadowCell(float coordinate, float texel) {
        return (float) Math.floor(coordinate / texel);
    }

    private void renderCascade(
            World world,
            VoxelModelRenderer models,
            Vector3f position,
            int cascade,
            Vector3f direction,
            Vector3f up) {
        float extent = cascadeExtent(cascade, settings.shadowCascades, settings.shadowDistance);
        float texel = extent * 2 / shadowResolution;
        var center =
                new Vector3f(
                        shadowCell(position.x, texel) * texel,
                        position.y,
                        shadowCell(position.z, texel) * texel);
        var view = new Matrix4f().lookAt(new Vector3f(center).fma(384, direction), center, up);
        var projection = new Matrix4f().ortho(-extent, extent, -extent, extent, 1, 768);
        shadowMatrices[cascade].set(projection).mul(view);
        var frustum = new FrustumIntersection(shadowMatrices[cascade]);
        glFramebufferTextureLayer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, shadowTexture, 0, cascade);
        glClear(GL_DEPTH_BUFFER_BIT);
        shadow.setMatrix4("uProjection", projection);
        shadow.setMatrix4("uView", view);
        for (var entry : world.getLoadedChunks().entrySet()) {
            var pages = entry.getValue().meshPages();
            if (pages.isEmpty()) continue;
            var p = entry.getKey();
            int x = p.chunkX() * Chunk.WIDTH;
            int y = p.chunkY() * Chunk.HEIGHT;
            int z = p.chunkZ() * Chunk.LENGTH;
            if (!frustum.testAab(x, y, z, x + Chunk.WIDTH, y + Chunk.HEIGHT, z + Chunk.LENGTH))
                continue;
            shadow.setMatrix4("uModel", new Matrix4f().translation(x, y, z));
            for (var page : pages) page.render();
        }
        models.render(world, frustum, shadow);
    }

    @Override
    public void close() {
        glDeleteTextures(shadowTexture);
        glDeleteFramebuffers(shadowFbo);
        shadow.close();
    }
}
