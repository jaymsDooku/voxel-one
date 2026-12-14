package dev.jayms;

/**
 * Interleaved XYZ position, normal and RGB, plus optional emission, roughness and texture layer per
 * vertex.
 */
public record MeshData(float[] vertices, int[] indices, float[] surface) {
    static final int VERTEX_FLOATS = 9;
    static final int SURFACE_FLOATS = 3;

    public MeshData(float[] vertices, int[] indices) {
        this(vertices, indices, null);
    }
}
