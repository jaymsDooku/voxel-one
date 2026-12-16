package dev.jayms;

/**
 * Interleaved XYZ position, normal and RGB, plus optional emission, roughness and texture layer per
 * vertex. Coarse terrain quads instead use one signed byte per vertex on attribute
 * 4. Negative values distinguish them from nonnegative emission. -1 is plain
 * colour and -2 through -6 select ground layers 0 through 4.
 */
public record MeshData(float[] vertices, int[] indices, float[] surface, byte[] coarseLayers) {
    public MeshData {
        if (coarseLayers!=null && (surface!=null || coarseLayers.length%4!=0
                || coarseLayers.length*9!=vertices.length))
            throw new IllegalArgumentException("Coarse quad layer count");
    }

    public MeshData(float[] vertices, int[] indices, float[] surface) {
        this(vertices,indices,surface,null);
    }

    static final int VERTEX_FLOATS = 9;
    static final int SURFACE_FLOATS = 3;

    public MeshData(float[] vertices, int[] indices) {
        this(vertices, indices, null);
    }
}
