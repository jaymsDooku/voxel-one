package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

import dev.jayms.ShaderProgram;
import dev.jayms.VoxelModelRenderer;
import dev.jayms.World;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

/** Rolling six-face local reflection capture; sky is used until all faces are complete. */
public final class ReflectionProbes implements AutoCloseable {
    private static final int RESOLUTION = 64;
    private static final int PROBE_UNIT = 14;
    private static final int REFRESH_INTERVAL = 120;
    private static final float MOVE_THRESHOLD = 16;
    private static final CubeFace[] FACES = CubeFace.values();

    private final int cube = glGenTextures();
    private final int fbo = glGenFramebuffers();
    private final int depth = glGenRenderbuffers();
    private final int vao = glGenVertexArrays();
    private final ShaderProgram voxel;
    private final boolean ownsVoxel;
    private final ShaderProgram sky =
            new ShaderProgram("shaders/fullscreen.vert", "shaders/probe-sky.frag");
    private final ReflectionChunks chunks = new ReflectionChunks();
    private final Vector3f center = new Vector3f();
    private final Matrix4f projection = new Matrix4f().perspective((float) Math.PI / 2, 1, .1f, 96);
    private final Matrix4f view = new Matrix4f();
    private final Matrix4f viewProjection = new Matrix4f();
    private final Matrix4f inverse = new Matrix4f();
    private final FrustumIntersection frustum = new FrustumIntersection();

    // The index just past the last face means there is no capture in progress.
    private int nextFace = FACES.length;
    private int idleFrames;
    private long revision = -1;
    private boolean ready;

    public ReflectionProbes() {
        this(null);
    }

    /**
     * A shared voxel program reuses driver variants; its owner keeps responsibility for closing it.
     */
    public ReflectionProbes(ShaderProgram sharedVoxel) {
        ownsVoxel = sharedVoxel == null;
        voxel =
                ownsVoxel
                        ? new ShaderProgram("shaders/voxel.vert", "shaders/voxel.frag")
                        : sharedVoxel;
        allocateCubemap();
        glBindRenderbuffer(GL_RENDERBUFFER, depth);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, RESOLUTION, RESOLUTION);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }

    private void allocateCubemap() {
        glBindTexture(GL_TEXTURE_CUBE_MAP, cube);
        // Keep the sampler complete from its first draw. Adding the mip chain only
        // after the sixth captured face changes the driver's sampler state and can
        // compile new terrain, glass and held-object variants during play.
        // Match the main HDR format to reuse color-output variants; RGB precision is unchanged.
        // Contents remain hidden by ready=false until all six faces are captured.
        for (int level = 0, size = RESOLUTION; size > 0; level++, size >>= 1)
            for (int face = 0; face < FACES.length; face++)
                glTexImage2D(
                        GL_TEXTURE_CUBE_MAP_POSITIVE_X + face,
                        level,
                        GL_RGBA16F,
                        size,
                        size,
                        0,
                        GL_RGBA,
                        GL_FLOAT,
                        (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
    }

    public void invalidate() {
        ready = false;
        nextFace = FACES.length;
        revision = -1;
    }

    public void capture(
            World world,
            VoxelModelRenderer models,
            Vector3f eye,
            int environment,
            Consumer<ShaderProgram> lighting) {
        if (!prepareFace(world.editsVersion(), eye)) return;

        FACES[nextFace].setView(view, center);
        viewProjection.set(projection).mul(view);
        frustum.set(viewProjection);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        try {
            glFramebufferTexture2D(
                    GL_FRAMEBUFFER,
                    GL_COLOR_ATTACHMENT0,
                    GL_TEXTURE_CUBE_MAP_POSITIVE_X + nextFace,
                    cube,
                    0);
            glViewport(0, 0, RESOLUTION, RESOLUTION);
            glClear(GL_DEPTH_BUFFER_BIT);
            drawSky(environment);
            bindVoxel(environment, lighting);
            chunks.draw(world, frustum, voxel, ReflectionChunks.Layer.ALL);
            models.render(world, frustum, voxel);
            if (++nextFace == FACES.length) finishCubemap();
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
    }

    /** Edits restart immediately. Movement is evaluated only between complete cubemaps. */
    private boolean prepareFace(long editsVersion, Vector3f eye) {
        if (revision != editsVersion) invalidate();
        if (nextFace < FACES.length) return true;

        boolean moved = center.distanceSquared(eye) > MOVE_THRESHOLD * MOVE_THRESHOLD;
        if (revision == editsVersion && !moved) {
            // Periodic refresh keeps the existing reflection visible while faces are replaced.
            if (idleFrames++ % REFRESH_INTERVAL != 0) return false;
        } else {
            ready = false;
        }
        center.set(eye);
        revision = editsVersion;
        nextFace = 0;
        return true;
    }

    private void finishCubemap() {
        glActiveTexture(GL_TEXTURE0 + PROBE_UNIT);
        glBindTexture(GL_TEXTURE_CUBE_MAP, cube);
        glGenerateMipmap(GL_TEXTURE_CUBE_MAP);
        ready = true;
    }

    private void drawSky(int environment) {
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        sky.bind();
        sky.setMatrix4("uInverseVP", viewProjection.invert(inverse));
        sky.setVector3("uCenter", center.x, center.y, center.z);
        sky.setInt("uEnvironment", 0);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_CUBE_MAP, environment);
        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindVertexArray(0);
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_CULL_FACE);
    }

    private void bindVoxel(int environment, Consumer<ShaderProgram> lighting) {
        voxel.bind();
        voxel.setMatrix4("uProjection", projection);
        voxel.setMatrix4("uView", view);
        lighting.accept(voxel);
        voxel.setVector3("uCameraPosition", center.x, center.y, center.z);
        voxel.setVector3("uAtmosphereRayOrigin", center.x, center.y, center.z);
        voxel.setInt("uAtmosphereOrtho", 0);
        voxel.setInt("uVertexColor", 1);
        voxel.setInt("uInstanced", 0);
        voxel.setInt("uFog", 1);
        voxel.setInt("uProbeReady", 0);
        voxel.setFloat("uTransparency", 0);
        voxel.setFloat("uJitterX", 0);
        voxel.setFloat("uJitterY", 0);
        // Do not bind the cube being rendered to any active sampler, even with recursion off.
        glActiveTexture(GL_TEXTURE0 + PROBE_UNIT);
        glBindTexture(GL_TEXTURE_CUBE_MAP, environment);
        voxel.setInt("uReflectionProbe", PROBE_UNIT);
    }

    public void bind(ShaderProgram shader) {
        glActiveTexture(GL_TEXTURE0 + PROBE_UNIT);
        glBindTexture(GL_TEXTURE_CUBE_MAP, cube);
        shader.setInt("uReflectionProbe", PROBE_UNIT);
        shader.setInt("uProbeReady", ready ? 1 : 0);
        shader.setVector3("uProbeCenter", center.x, center.y, center.z);
    }

    public boolean ready() {
        return ready;
    }

    @Override
    public void close() {
        glDeleteTextures(cube);
        glDeleteFramebuffers(fbo);
        glDeleteRenderbuffers(depth);
        glDeleteVertexArrays(vao);
        if (ownsVoxel) voxel.close();
        sky.close();
    }
}
