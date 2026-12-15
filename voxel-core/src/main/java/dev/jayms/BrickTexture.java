package dev.jayms;

import static org.lwjgl.opengl.GL33.*;

/** Render-thread owned buffer texture, private to an upload until the chunk swaps detail. */
public final class BrickTexture implements AutoCloseable {
    private int buffer, texture;
    private int written, allocated;
    private static long resident;

    public static long residentBytes() { return resident; }
    public int id() { return texture; }
    public int bytes() { return written; }

    BrickTexture(BrickData data) {
        if (data.bytes()/4 > glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE))
            throw new IllegalStateException("Brick texture exceeds GL buffer texture limit");
        int priorBuffer = glGetInteger(GL_TEXTURE_BUFFER);
        int priorTexture = glGetInteger(GL_TEXTURE_BINDING_BUFFER);
        try {
            buffer = glGenBuffers();
            glBindBuffer(GL_TEXTURE_BUFFER, buffer);
            glBufferData(GL_TEXTURE_BUFFER, data.bytes(), GL_STATIC_DRAW);
            texture = glGenTextures();
            glBindTexture(GL_TEXTURE_BUFFER, texture);
            glTexBuffer(GL_TEXTURE_BUFFER, GL_R32UI, buffer);
            check();
            allocated = data.bytes();
            resident += allocated;
        } catch (RuntimeException failure) {
            close();
            throw failure;
        } finally {
            glBindTexture(GL_TEXTURE_BUFFER, priorTexture);
            glBindBuffer(GL_TEXTURE_BUFFER, priorBuffer);
        }
    }

    private static void check() {
        if (glGetError() != GL_NO_ERROR) throw new IllegalStateException("Brick texture upload failed");
    }

    int pump(BrickData data, int budget, long deadline) {
        int count = Math.min(data.bytes()-written, budget)/4;
        if (count <= 0 || System.nanoTime() >= deadline) return 0;
        int prior = glGetInteger(GL_TEXTURE_BUFFER);
        try {
            glBindBuffer(GL_TEXTURE_BUFFER, buffer);
            glBufferSubData(GL_TEXTURE_BUFFER, written, data.slice(written/4, count));
            check();
            written += count*4;
            return count*4;
        } finally {
            glBindBuffer(GL_TEXTURE_BUFFER, prior);
        }
    }

    @Override public void close() {
        if (texture != 0) glDeleteTextures(texture);
        if (buffer != 0) glDeleteBuffers(buffer);
        resident -= allocated;
        written = allocated = buffer = texture = 0;
    }
}
