package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

import java.nio.ByteBuffer;

/** Sampleable color and depth for a resolved scene or one frame of temporal history. */
final class TextureTarget implements AutoCloseable {
    final int framebuffer = glGenFramebuffers();
    final int color = glGenTextures();
    final int depth = glGenTextures();

    private TextureTarget() {}

    static TextureTarget resolved(int width, int height) {
        TextureTarget target = new TextureTarget();
        try {
            target.bindColor(width, height);
            attach(
                    target.depth,
                    GL_DEPTH_ATTACHMENT,
                    GL_DEPTH_COMPONENT24,
                    GL_DEPTH_COMPONENT,
                    GL_NEAREST,
                    width,
                    height);
            checkComplete("lighting");
            return target;
        } catch (RuntimeException failure) {
            target.close();
            throw failure;
        }
    }

    static TextureTarget history(int width, int height) {
        TextureTarget target = new TextureTarget();
        try {
            target.bindColor(width, height);
            // The effects shader writes reprojected depth as a second color output.
            attach(target.depth, GL_COLOR_ATTACHMENT1, GL_R32F, GL_RED, GL_LINEAR, width, height);
            glDrawBuffers(new int[] {GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1});
            checkComplete("temporal");
            glClearBufferfv(GL_COLOR, 0, new float[] {0, 0, 0, 1});
            glClearBufferfv(GL_COLOR, 1, new float[] {1, 1, 1, 1});
            return target;
        } catch (RuntimeException failure) {
            target.close();
            throw failure;
        }
    }

    private void bindColor(int width, int height) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        attach(color, GL_COLOR_ATTACHMENT0, GL_RGBA16F, GL_RGBA, GL_LINEAR, width, height);
    }

    private static void attach(
            int texture,
            int attachment,
            int storage,
            int format,
            int filter,
            int width,
            int height) {
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexImage2D(
                GL_TEXTURE_2D, 0, storage, width, height, 0, format, GL_FLOAT, (ByteBuffer) null);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glFramebufferTexture2D(GL_FRAMEBUFFER, attachment, GL_TEXTURE_2D, texture, 0);
    }

    static void checkComplete(String pass) {
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
            throw new IllegalStateException("Incomplete " + pass + " framebuffer");
    }

    @Override
    public void close() {
        glDeleteFramebuffers(framebuffer);
        glDeleteTextures(color);
        glDeleteTextures(depth);
    }
}
