package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.Mesh;
import dev.jayms.ShaderProgram;
import dev.jayms.VoxelModelRenderer;
import dev.jayms.World;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

/** Captures planar reflections and draws water using the opaque scene for depth-aware refraction. */
public final class WaterRenderer implements AutoCloseable {
    private static final float CLIP_BIAS = .02f;
    private final ShaderProgram water =
            new ShaderProgram("shaders/voxel.vert", "shaders/water.frag");
    private final ShaderProgram simpleReflection =
            new ShaderProgram("shaders/voxel.vert", "shaders/planar.frag");
    private final ShaderProgram litReflection =
            new ShaderProgram("shaders/voxel.vert", "shaders/voxel.frag");
    private final ShaderProgram sky =
            new ShaderProgram("shaders/fullscreen.vert", "shaders/probe-sky.frag");
    private final int reflectionFbo = glGenFramebuffers(),
            reflectionColor = glGenTextures(),
            reflectionDepth = glGenRenderbuffers(),
            skyVao = glGenVertexArrays();
    private int reflectionWidth, reflectionHeight;
    private final WaterPlane plane = new WaterPlane();
    private final Matrix4f reflectionVP = new Matrix4f();
    private final Matrix4f reflectedView = new Matrix4f();
    private final Vector3f reflectedEye = new Vector3f();
    private final Matrix4f model = new Matrix4f();

    private enum Pass {
        REFLECTION,
        SURFACE
    }

    private boolean optics = true;

    public void optics(boolean enabled) {
        optics = enabled;
    }

    public boolean found() {
        return plane.found();
    }

    public void capture(
            World world,
            VoxelModelRenderer models,
            Matrix4f projection,
            Matrix4f view,
            Vector3f eye,
            int w,
            int h,
            int environment,
            Vector3f sun,
            float ambient,
            float daylight) {
        capture(
                world,
                models,
                projection,
                view,
                eye,
                w,
                h,
                environment,
                sun,
                ambient,
                daylight,
                null);
    }

    public void capture(
            World world,
            VoxelModelRenderer models,
            Matrix4f projection,
            Matrix4f view,
            Vector3f eye,
            int w,
            int h,
            int environment,
            Vector3f sun,
            float ambient,
            float daylight,
            Consumer<ShaderProgram> lighting) {
        plane.reset();
        for (var entry : world.getLoadedChunks().entrySet()) {
            Chunk chunk = entry.getValue();
            if (chunk.getMesh() != null) plane.consider(entry.getKey(), chunk.waterHeight(), eye);
        }
        // Water is still drawn below the surface and when optical effects are disabled.
        if (!plane.shouldReflect(eye.y, optics)) return;
        bindReflectionTarget(w, h);
        plane.reflect(view, eye, reflectedView, reflectedEye);
        reflectionVP.set(projection).mul(reflectedView);
        drawReflectedSky(environment);

        // Mirroring reverses winding. Clip geometry below the waterline for this pass only.
        glFrontFace(GL_CW);
        glEnable(GL_CLIP_DISTANCE0);
        try {
            ShaderProgram shader =
                    bindReflectionShader(projection, sun, ambient, daylight, lighting);
            FrustumIntersection frustum = new FrustumIntersection(reflectionVP);
            drawChunks(world, frustum, shader, Pass.REFLECTION);
            models.render(world, frustum, shader);
        } finally {
            glDisable(GL_CLIP_DISTANCE0);
            glFrontFace(GL_CCW);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
    }

    private void bindReflectionTarget(int w, int h) {
        int targetWidth = Math.max(1, w / 2), targetHeight = Math.max(1, h / 2);
        glBindFramebuffer(GL_FRAMEBUFFER, reflectionFbo);
        if (targetWidth != reflectionWidth || targetHeight != reflectionHeight) {
            reflectionWidth = targetWidth;
            reflectionHeight = targetHeight;
            glBindTexture(GL_TEXTURE_2D, reflectionColor);
            glTexImage2D(
                    GL_TEXTURE_2D,
                    0,
                    GL_RGBA16F,
                    reflectionWidth,
                    reflectionHeight,
                    0,
                    GL_RGBA,
                    GL_FLOAT,
                    (ByteBuffer) null);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glBindRenderbuffer(GL_RENDERBUFFER, reflectionDepth);
            glRenderbufferStorage(
                    GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, reflectionWidth, reflectionHeight);
            glFramebufferTexture2D(
                    GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, reflectionColor, 0);
            glFramebufferRenderbuffer(
                    GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, reflectionDepth);
            TextureTarget.checkComplete("planar");
        }
    }

    private void drawReflectedSky(int environment) {
        glViewport(0, 0, reflectionWidth, reflectionHeight);
        glClear(GL_DEPTH_BUFFER_BIT);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        sky.bind();
        sky.setMatrix4("uInverseVP", new Matrix4f(reflectionVP).invert());
        sky.setVector3("uCenter", reflectedEye.x, reflectedEye.y, reflectedEye.z);
        sky.setInt("uEnvironment", 0);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_CUBE_MAP, environment);
        glBindVertexArray(skyVao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_CULL_FACE);
    }

    private ShaderProgram bindReflectionShader(
            Matrix4f projection,
            Vector3f sun,
            float ambient,
            float daylight,
            Consumer<ShaderProgram> lighting) {
        ShaderProgram pass = lighting == null ? simpleReflection : litReflection;
        pass.bind();
        pass.setMatrix4("uProjection", projection);
        pass.setMatrix4("uView", reflectedView);
        pass.setInt("uVertexColor", 1);
        pass.setInt("uInstanced", 0);
        pass.setInt("uClipEnabled", 1);
        pass.setFloat("uClipPlaneY", plane.height() + CLIP_BIAS);
        pass.setVector3("uSun", sun.x, sun.y, sun.z);
        pass.setFloat("uAmbient", ambient);
        pass.setFloat("uDaylight", daylight);
        if (lighting != null) {
            lighting.accept(pass);
            pass.setVector3("uCameraPosition", reflectedEye.x, reflectedEye.y, reflectedEye.z);
            pass.setVector3("uAtmosphereRayOrigin", reflectedEye.x, reflectedEye.y, reflectedEye.z);
            pass.setInt("uProbeReady", 0);
            pass.setInt("uFog", 1);
            pass.setInt("uAtmosphereReflection", 1);
            pass.setFloat("uAtmosphereReflectionPlane", plane.height());
            pass.setVector3(
                    "uAtmosphereReflectedEye", reflectedEye.x, reflectedEye.y, reflectedEye.z);
        }
        return pass;
    }

    public void render(
            World world,
            Matrix4f projection,
            Matrix4f view,
            Vector3f eye,
            int scene,
            int sceneDepth,
            int environment,
            int w,
            int h,
            float jitterX,
            float jitterY) {
        render(
                world,
                projection,
                view,
                eye,
                scene,
                sceneDepth,
                environment,
                w,
                h,
                jitterX,
                jitterY,
                null);
    }

    public void render(
            World world,
            Matrix4f projection,
            Matrix4f view,
            Vector3f eye,
            int scene,
            int sceneDepth,
            int environment,
            int w,
            int h,
            float jitterX,
            float jitterY,
            Consumer<ShaderProgram> lighting) {
        if (!found()) return;
        Matrix4f vp = new Matrix4f().translation(jitterX, jitterY, 0).mul(projection).mul(view);
        FrustumIntersection frustum = new FrustumIntersection(vp);
        water.bind();
        water.setFloat("uJitterX", jitterX);
        water.setFloat("uJitterY", jitterY);
        water.setMatrix4("uProjection", projection);
        water.setMatrix4("uView", view);
        water.setMatrix4("uInverseVP", new Matrix4f(vp).invert());
        water.setMatrix4("uReflectionVP", reflectionVP);
        water.setFloat("uPlaneY", plane.height());
        water.setVector3("uCamera", eye.x, eye.y, eye.z);
        water.setFloat("uTime", (float) (System.nanoTime() / 1e9 % 10000));
        water.setInt("uInstanced", 0);
        water.setFloat("uWidth", w);
        water.setFloat("uHeight", h);
        water.setInt("uPlanarReady", plane.shouldReflect(eye.y, optics) ? 1 : 0);
        water.setInt("uOptics", optics ? 1 : 0);
        if (lighting != null) lighting.accept(water);
        else water.setInt("uPlanetLighting", 0);
        bindWaterTextures(scene, sceneDepth, environment);
        drawChunks(world, frustum, water, Pass.SURFACE);
        glActiveTexture(GL_TEXTURE0);
    }

    private void bindWaterTextures(int scene, int sceneDepth, int environment) {
        bindTexture("uEnvironment", 0, GL_TEXTURE_CUBE_MAP, environment);
        bindTexture("uScene", 1, GL_TEXTURE_2D, scene);
        bindTexture("uDepth", 2, GL_TEXTURE_2D, sceneDepth);
        bindTexture("uPlanar", 13, GL_TEXTURE_2D, reflectionColor);
    }

    private void bindTexture(String sampler, int unit, int target, int texture) {
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(target, texture);
        water.setInt(sampler, unit);
    }

    private void drawChunks(
            World world, FrustumIntersection frustum, ShaderProgram shader, Pass pass) {
        for (var entry : world.getLoadedChunks().entrySet()) {
            Chunk chunk = entry.getValue();
            Mesh mesh = chunk.getMesh();
            if (mesh == null) continue;
            // Dry chunks can appear in a reflection but have no water surface to shade.
            if (pass == Pass.SURFACE && !Float.isFinite(chunk.waterHeight())) continue;
            ChunkPos pos = entry.getKey();
            int x = pos.chunkX() * Chunk.WIDTH;
            int y = pos.chunkY() * Chunk.HEIGHT;
            int z = pos.chunkZ() * Chunk.LENGTH;
            if (!frustum.testAab(x, y, z, x + Chunk.WIDTH, y + Chunk.HEIGHT, z + Chunk.LENGTH))
                continue;
            shader.setMatrix4("uModel", model.translation(x, y, z));
            mesh.render();
        }
    }

    @Override
    public void close() {
        water.close();
        simpleReflection.close();
        litReflection.close();
        sky.close();
        glDeleteFramebuffers(reflectionFbo);
        glDeleteTextures(reflectionColor);
        glDeleteRenderbuffers(reflectionDepth);
        glDeleteVertexArrays(skyVao);
    }
}
