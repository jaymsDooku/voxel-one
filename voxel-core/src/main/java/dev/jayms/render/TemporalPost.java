package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

import dev.jayms.ShaderProgram;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;

/** Depth-reprojected HDR history and temporal upscaling. UI is drawn after this pass. */
public final class TemporalPost implements AutoCloseable {
    public boolean atmosphereComposed;
    private final ShaderProgram effects =
            new ShaderProgram("shaders/fullscreen.vert", "shaders/effects.frag");
    private final ShaderProgram simple = Boolean.getBoolean("voxel.simplePost")
            ? new ShaderProgram("shaders/fullscreen.vert", "shaders/simple-post.frag") : null;
    private boolean usedSimple;
    private final ShaderProgram tone =
            new ShaderProgram("shaders/fullscreen.vert", "shaders/tonemap.frag");
    private final int vao = glGenVertexArrays(), lutTexture = glGenTextures();
    private int lutSize;
    private TextureTarget history, output;
    private final Matrix4f previous = new Matrix4f(), current = new Matrix4f();
    private final Vector3f camera = new Vector3f(),
            previousCamera = new Vector3f(Float.POSITIVE_INFINITY);
    private int width, height, frame;
    private boolean valid;
    private float exposure = 1;
    private long lastTime;
    private final int[] exposureBuffers = {glGenBuffers(), glGenBuffers(), glGenBuffers()};
    private final long[] exposureFences = new long[3];
    private int exposureSlot;
    private float luminance = .35f;
    public final RenderSettings settings;
    private final java.util.List<Decal> decals = new java.util.ArrayList<>();

    public void addDecal(Decal decal) {
        if (decals.size() == 16) decals.remove(0);
        decals.add(java.util.Objects.requireNonNull(decal));
        reset();
    }

    public void clearDecals() {
        decals.clear();
        reset();
    }

    public TemporalPost(RenderSettings settings) {
        this.settings = settings;
        setLut(ColourLut.identity(16));
        for (int buffer : exposureBuffers) {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, buffer);
            glBufferData(GL_PIXEL_PACK_BUFFER, 16, GL_STREAM_READ);
        }
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    }

    /** Read only completed 1x1 mip copies; never wait for GPU exposure work. */
    private void sampleExposure(int level) {
        int slot = exposureSlot++ % 3;
        if (exposureFences[slot] != 0) {
            int status = glClientWaitSync(exposureFences[slot], 0, 0);
            if (status == GL_WAIT_FAILED) throw new IllegalStateException("Exposure fence failed");
            if (status == GL_TIMEOUT_EXPIRED) return;
            glBindBuffer(GL_PIXEL_PACK_BUFFER, exposureBuffers[slot]);
            ByteBuffer data = glMapBuffer(GL_PIXEL_PACK_BUFFER, GL_READ_ONLY, 16, null);
            if (data == null) throw new IllegalStateException("Exposure buffer map failed");
            data.order(java.nio.ByteOrder.nativeOrder());
            float value =
                    data.getFloat(0) * .2126f
                            + data.getFloat(4) * .7152f
                            + data.getFloat(8) * .0722f;
            glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
            glDeleteSync(exposureFences[slot]);
            exposureFences[slot] = 0;
            if (Float.isFinite(value) && value >= 0) luminance = value;
        }
        glBindBuffer(GL_PIXEL_PACK_BUFFER, exposureBuffers[slot]);
        glGetTexImage(GL_TEXTURE_2D, level, GL_RGBA, GL_FLOAT, 0L);
        exposureFences[slot] = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    }

    public void setLut(ColourLut lut) {
        lutSize = lut.size();
        glBindTexture(GL_TEXTURE_3D, lutTexture);
        glTexImage3D(
                GL_TEXTURE_3D,
                0,
                GL_RGB16F,
                lutSize,
                lutSize,
                lutSize,
                0,
                GL_RGB,
                GL_FLOAT,
                lut.rgb());
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
    }

    public float jitterX(int w) {
        return settings.taa ? (halton(frame + 1, 2) - .5f) * 2 / w : 0;
    }

    public float jitterY(int h) {
        return settings.taa ? (halton(frame + 1, 3) - .5f) * 2 / h : 0;
    }

    private static float halton(int n, int base) {
        float value = 0, f = 1;
        for (; n > 0; n /= base) {
            f /= base;
            value += f * (n % base);
        }
        return value;
    }

    public void begin(
            Matrix4f projection, Matrix4f view, Vector3f eye, int w, int h, int outW, int outH) {
        prepare(outW, outH);
        camera.set(eye);
        current.identity().translation(jitterX(w), jitterY(h), 0).mul(projection).mul(view);
        if (camera.distanceSquared(previousCamera) > 64) valid = false;
    }

    public void prepare(int w, int h) {
        if (w != width || h != height) resize(w, h);
    }

    public void reset() {
        valid = false;
    }

    public float exposure() {
        return exposure;
    }

    long historyBytes() {
        // Two RGBA16F/R32F targets at output resolution, even for scaled scenes.
        return 2L * width * height * 12;
    }

    public int historyFrames() {
        return frame;
    }

    public void finish(int scene, int sceneDepth, Vector3f sun, float daylight, float ambient) {
        renderEffects(scene, sceneDepth, sun, daylight, ambient);
        updateExposure();
        toneMap();

        // Only a completed frame may become the next history input.
        TextureTarget previousHistory = history;
        history = output;
        output = previousHistory;
        previous.set(current);
        previousCamera.set(camera);
        valid = true;
        frame++;
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_CULL_FACE);
        glActiveTexture(GL_TEXTURE0);
    }

    public boolean simplePost() {
        return usedSimple;
    }

    // Match the effective effects.frag uniforms, including resets and the first TAA frame.
    static boolean canCopy(RenderSettings settings, boolean composed, boolean valid, boolean hasDecals) {
        return !settings.ao && !settings.contactShadows && !settings.reflections && !settings.screenGi
                && !(settings.volumetrics && !composed) && !hasDecals && !(settings.taa && valid);
    }

    private void renderEffects(
            int scene, int sceneDepth, Vector3f sun, float daylight, float ambient) {
        glBindFramebuffer(GL_FRAMEBUFFER, output.framebuffer);
        glViewport(0, 0, width, height);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        usedSimple = simple != null && canCopy(settings, atmosphereComposed, valid, !decals.isEmpty());
        ShaderProgram pass = usedSimple ? simple : effects;
        pass.bind();
        bind(0, scene);
        bind(1, sceneDepth);
        bind(2, history.color);
        bind(3, history.depth);
        pass.setInt("uScene", 0);
        pass.setInt("uDepth", 1);
        if (usedSimple) {
            draw();
            return;
        }
        effects.setInt("uHistory", 2);
        effects.setInt("uHistoryDepth", 3);
        effects.setMatrix4("uInverseVP", new Matrix4f(current).invert());
        effects.setMatrix4("uVP", current);
        effects.setMatrix4("uPreviousVP", previous);
        effects.setVector3("uCamera", camera.x, camera.y, camera.z);
        effects.setVector3("uSun", sun.x, sun.y, sun.z);
        effects.setFloat("uDaylight", daylight);
        effects.setFloat("uAmbient", ambient);
        effects.setFloat("uFogDensity", settings.fogDensity);
        effects.setInt("uDecalCount", decals.size());
        for (int i = 0; i < decals.size(); i++) {
            Decal d = decals.get(i);
            Vector3f p = d.center(), n = d.normal(), c = d.color();
            effects.setVector3("uDecalCenter[" + i + "]", p.x, p.y, p.z);
            effects.setVector3("uDecalNormal[" + i + "]", n.x, n.y, n.z);
            effects.setVector3("uDecalColor[" + i + "]", c.x, c.y, c.z);
            effects.setFloat("uDecalRadius[" + i + "]", d.radius());
            effects.setFloat("uDecalDepth[" + i + "]", d.depth());
            effects.setFloat("uDecalOpacity[" + i + "]", d.opacity());
        }
        effects.setInt("uFrame", frame);
        effects.setInt("uTAA", settings.taa && valid ? 1 : 0);
        effects.setInt("uAO", settings.ao ? 1 : 0);
        effects.setInt("uContact", settings.contactShadows ? 1 : 0);
        effects.setInt("uSSR", settings.reflections ? 1 : 0);
        effects.setInt("uGI", settings.screenGi ? 1 : 0);
        effects.setInt("uVolume", settings.volumetrics && !atmosphereComposed ? 1 : 0);
        draw();
    }

    private void updateExposure() {
        glBindTexture(GL_TEXTURE_2D, output.color);
        if (settings.autoExposure || settings.bloom) glGenerateMipmap(GL_TEXTURE_2D);
        long now = System.nanoTime();
        float dt = lastTime == 0 ? 1 / 60f : Math.min(1, (now - lastTime) / 1e9f);
        lastTime = now;
        if (settings.autoExposure) {
            int level = 31 - Integer.numberOfLeadingZeros(Math.max(width, height));
            sampleExposure(level);
            float goal = Math.max(.02f, Math.min(4, .35f / Math.max(.001f, luminance)));
            if (Float.isFinite(goal))
                exposure += (goal - exposure) * (1 - (float) Math.exp(-dt * 1.5f));
        } else exposure = settings.exposure;
    }

    private void toneMap() {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, width, height);
        tone.bind();
        bind(0, output.color);
        glActiveTexture(GL_TEXTURE4);
        glBindTexture(GL_TEXTURE_3D, lutTexture);
        tone.setInt("uLut", 4);
        tone.setFloat("uLutSize", lutSize);
        tone.setInt("uScene", 0);
        tone.setInt("uBloom", settings.bloom ? 1 : 0);
        tone.setFloat("uExposure", exposure);
        tone.setFloat("uSaturation", settings.saturation);
        tone.setFloat("uContrast", settings.contrast);
        draw();
    }

    private static void bind(int unit, int texture) {
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, texture);
    }

    private void draw() {
        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindVertexArray(0);
    }

    private void resize(int w, int h) {
        TextureTarget nextHistory = TextureTarget.history(w, h);
        TextureTarget nextOutput;
        try {
            nextOutput = TextureTarget.history(w, h);
        } catch (RuntimeException failure) {
            nextHistory.close();
            throw failure;
        }
        releaseHistory();
        history = nextHistory;
        output = nextOutput;
        width = w;
        height = h;
        reset();
    }

    private void releaseHistory() {
        if (history != null) history.close();
        if (output != null) output.close();
    }

    @Override
    public void close() {
        releaseHistory();
        for (int i = 0; i < 3; i++) {
            if (exposureFences[i] != 0) glDeleteSync(exposureFences[i]);
            glDeleteBuffers(exposureBuffers[i]);
        }
        glDeleteTextures(lutTexture);
        effects.close();
        if (simple != null) simple.close();
        tone.close();
        glDeleteVertexArrays(vao);
    }
}
