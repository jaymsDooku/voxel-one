package dev.jayms.render;

import static org.lwjgl.opengl.EXTTextureFilterAnisotropic.*;
import static org.lwjgl.opengl.GL33.*;

import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/** Owns the material texture array and its sampling settings. */
public final class MaterialTextures implements AutoCloseable {
    public final int id;

    public static int layer(int type) {
        return MaterialTile.layer(type);
    }

    /** Mean of the monochrome material tile for distant, untextured ground. */
    public static float mean(int layer) {
        return MaterialTile.mean(layer);
    }

    public MaterialTextures() {
        id = glGenTextures();
        glBindTexture(GL_TEXTURE_2D_ARRAY, id);
        ByteBuffer pixels = MemoryUtil.memAlloc(MaterialTile.RGBA_BYTES);
        try {
            MaterialTile.writePixels(pixels);
            pixels.flip();
            glTexImage3D(
                    GL_TEXTURE_2D_ARRAY,
                    0,
                    GL_RGBA8,
                    MaterialTile.SIZE,
                    MaterialTile.SIZE,
                    MaterialTile.COUNT,
                    0,
                    GL_RGBA,
                    GL_UNSIGNED_BYTE,
                    pixels);
        } finally {
            MemoryUtil.memFree(pixels);
        }
        glGenerateMipmap(GL_TEXTURE_2D_ARRAY);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_S, GL_REPEAT);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_T, GL_REPEAT);
        applyFilters(false, true, 8);
    }

    public void configure(boolean pixel, boolean mipmaps, float anisotropy) {
        glBindTexture(GL_TEXTURE_2D_ARRAY, id);
        applyFilters(pixel, mipmaps, anisotropy);
    }

    private static void applyFilters(boolean pixel, boolean mipmaps, float anisotropy) {
        int magnification = pixel ? GL_NEAREST : GL_LINEAR;
        int minification = magnification;
        if (mipmaps) {
            minification = pixel ? GL_NEAREST_MIPMAP_NEAREST : GL_LINEAR_MIPMAP_LINEAR;
        }
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, minification);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, magnification);
        if (GL.getCapabilities().GL_EXT_texture_filter_anisotropic) {
            float maximum = glGetFloat(GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
            glTexParameterf(
                    GL_TEXTURE_2D_ARRAY,
                    GL_TEXTURE_MAX_ANISOTROPY_EXT,
                    Math.max(1, Math.min(anisotropy, maximum)));
        }
    }

    @Override
    public void close() {
        glDeleteTextures(id);
    }
}
