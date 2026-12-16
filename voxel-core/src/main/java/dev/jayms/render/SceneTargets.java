package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

/** HDR drawing surface and sampleable inputs for post-processing and refraction. */
final class SceneTargets implements AutoCloseable {
    final int width, height, samples;
    final boolean direct;
    final TextureTarget resolved;
    private final int framebuffer, storedSamples;
    private final int color, depth;
    private TextureTarget water;

    SceneTargets(int width, int height, int samples, boolean requestDirect) {
        int limit =
                Math.min(glGetInteger(GL_MAX_TEXTURE_SIZE), glGetInteger(GL_MAX_RENDERBUFFER_SIZE));
        if (width <= 0 || height <= 0 || width > limit || height > limit)
            throw new IllegalArgumentException("Render target exceeds device limits");
        this.width = width;
        this.height = height;
        this.samples = samples;
        direct = requestDirect && samples == 1;
        framebuffer = direct ? 0 : glGenFramebuffers();
        color = direct ? 0 : glGenRenderbuffers();
        depth = direct ? 0 : glGenRenderbuffers();
        try {
            if (!direct) {
                glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
                attach(color, GL_COLOR_ATTACHMENT0, GL_RGBA16F, samples);
                attach(depth, GL_DEPTH_ATTACHMENT, GL_DEPTH_COMPONENT24, samples);
                TextureTarget.checkComplete("lighting");
            }
            // Some drivers round the requested multisample count up.
            storedSamples = direct ? 0 : Math.max(1,
                    glGetRenderbufferParameteri(GL_RENDERBUFFER, GL_RENDERBUFFER_SAMPLES));
            resolved = allocateTextures();
        } catch (RuntimeException failure) {
            deleteSurface();
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            throw failure;
        }
    }

    private TextureTarget allocateTextures() {
        int previous = glGetInteger(GL_TEXTURE_BINDING_2D);
        try {
            return TextureTarget.resolved(width, height);
        } finally {
            glBindTexture(GL_TEXTURE_2D, previous);
        }
    }

    private void attach(int buffer, int attachment, int format, int samples) {
        glBindRenderbuffer(GL_RENDERBUFFER, buffer);
        if (samples > 1)
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, format, width, height);
        else glRenderbufferStorage(GL_RENDERBUFFER, format, width, height);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, attachment, GL_RENDERBUFFER, buffer);
    }

    private int surface() {
        return direct ? resolved.framebuffer : framebuffer;
    }

    void bind() {
        glBindFramebuffer(GL_FRAMEBUFFER, surface());
        glViewport(0, 0, width, height);
    }

    /** Preserve both opaque inputs. Water draws back into the original surface. */
    TextureTarget snapshotForWater() {
        if (direct && water == null) water = allocateTextures();
        TextureTarget snapshot = direct ? water : resolved;
        copyTo(snapshot);
        return snapshot;
    }

    /** Return whether a finish blit was issued. Post binds its output before sampling. */
    boolean finishScene() {
        if (direct) return false;
        copyTo(resolved);
        return true;
    }

    private void copyTo(TextureTarget destination) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, surface());
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, destination.framebuffer);
        glBlitFramebuffer(
                0, 0, width, height,
                0, 0, width, height,
                GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT,
                GL_NEAREST);
    }

    long estimatedBytes() {
        // RGBA16F and D24 (charged as four bytes) per sample, including retained scratch.
        return 12L * width * height * (1L + storedSamples + (water == null ? 0 : 1));
    }

    private void deleteSurface() {
        if (direct) return;
        glDeleteFramebuffers(framebuffer);
        glDeleteRenderbuffers(color);
        glDeleteRenderbuffers(depth);
    }

    @Override
    public void close() {
        deleteSurface();
        resolved.close();
        if (water != null) water.close();
    }
}
