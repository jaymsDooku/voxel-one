package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

/** The HDR drawing surface and its single-sample copy used by water and post-processing. */
final class SceneTargets implements AutoCloseable {
    final int width, height;
    final TextureTarget resolved;
    private final int framebuffer;
    private final int color, depth;

    SceneTargets(int width, int height, int samples) {
        int limit =
                Math.min(glGetInteger(GL_MAX_TEXTURE_SIZE), glGetInteger(GL_MAX_RENDERBUFFER_SIZE));
        if (width <= 0 || height <= 0 || width > limit || height > limit)
            throw new IllegalArgumentException("Render target exceeds device limits");
        this.width = width;
        this.height = height;
        framebuffer = glGenFramebuffers();
        color = glGenRenderbuffers();
        depth = glGenRenderbuffers();
        try {
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            attach(color, GL_COLOR_ATTACHMENT0, GL_RGBA16F, samples);
            attach(depth, GL_DEPTH_ATTACHMENT, GL_DEPTH_COMPONENT24, samples);
            TextureTarget.checkComplete("lighting");
            resolved = TextureTarget.resolved(width, height);
        } catch (RuntimeException failure) {
            deleteSurface();
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            throw failure;
        }
    }

    private void attach(int buffer, int attachment, int format, int samples) {
        glBindRenderbuffer(GL_RENDERBUFFER, buffer);
        if (samples > 1)
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, format, width, height);
        else glRenderbufferStorage(GL_RENDERBUFFER, format, width, height);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, attachment, GL_RENDERBUFFER, buffer);
    }

    void bind() {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, width, height);
    }

    void resolve() {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolved.framebuffer);
        glBlitFramebuffer(
                0,
                0,
                width,
                height,
                0,
                0,
                width,
                height,
                GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT,
                GL_NEAREST);
    }

    private void deleteSurface() {
        glDeleteFramebuffers(framebuffer);
        glDeleteRenderbuffers(color);
        glDeleteRenderbuffers(depth);
    }

    @Override
    public void close() {
        deleteSurface();
        resolved.close();
    }
}
