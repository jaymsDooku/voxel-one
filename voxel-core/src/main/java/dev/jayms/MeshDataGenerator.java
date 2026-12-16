package dev.jayms;

import static dev.jayms.MeshData.SURFACE_FLOATS;
import static dev.jayms.MeshData.VERTEX_FLOATS;

import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;
import dev.jayms.net.TerrainCell;
import dev.jayms.net.WorldVoxels;
import dev.jayms.net.model.ModelMesher;
import dev.jayms.render.MaterialTextures;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.concurrent.CancellationException;

/** Builds indexed quads for a cubic chunk, preserving the order of fractional and full faces. */
public final class MeshDataGenerator {
    static final int PAGE_QUADS = 32_768;
    static final int QUAD_BYTES = (4 * (VERTEX_FLOATS + SURFACE_FLOATS) + 6) * 4;
    static final long MAX_STAGED_BYTES = 64L << 20;
    enum Limit { VERTEX, INDEX, PAYLOAD }

    static final class BudgetExceeded extends IllegalStateException {
        final Limit limit;

        BudgetExceeded(Limit limit) {
            super("Chunk mesh exceeds bounded " + limit.name().toLowerCase(java.util.Locale.ROOT) + " budget");
            this.limit = limit;
        }
    }

    private static final int SIDE = Chunk.WIDTH;
    private static final int CELLS_PER_BLOCK = 16;
    private static final int MAX_PARTIAL_QUADS =
            6 * CELLS_PER_BLOCK * CELLS_PER_BLOCK * CELLS_PER_BLOCK;
    private static final int QUAD_VERTICES = 4;
    private static final int[] FACE_INDICES = {0, 1, 2, 2, 3, 0};
    private static final Face[] FACES = Face.values();
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    public static MeshData generate(Chunk chunk) {
        Scratch out = SCRATCH.get();
        out.reset();
        emit(chunk, out);
        return out.page(chunk);
    }

    /** Streaming output in original draw order. The consumer owns each trimmed page. */
    public static void pages(Chunk chunk, Consumer<MeshData> sink) {
        pages(chunk, PAGE_QUADS, MAX_STAGED_BYTES, sink);
    }

    static void pages(Chunk chunk, int pageQuads, long maxBytes, Consumer<MeshData> sink) {
        if (pageQuads <= 0 || pageQuads > PAGE_QUADS || maxBytes > MAX_STAGED_BYTES)
            throw new IllegalArgumentException("Invalid detail page budget");
        // Keep the callback and chunk out of thread-local storage.
        Scratch out = new Scratch();
        out.chunk = chunk;
        out.sink = java.util.Objects.requireNonNull(sink);
        out.pageQuads = pageQuads;
        out.maxBytes = maxBytes;
        emit(chunk, out);
        // A non-air chunk with no exposed faces still completes its column,
        // just as the original zero-index Mesh did.
        if (out.indices.count != 0 || !chunk.isEmpty()) out.flush();
    }

    /** Count the same greedy faces without allocating pages for pathological edited regions. */
    static boolean exceedsBudget(Chunk chunk) {
        if (!chunk.hasFractional()) return false;
        // One edited block contributes at most 12,288 faces. Avoid a second traversal
        // on ordinary terrain. The streaming writer still guards every emitted quad.
        int edited = 0;
        for (int i=0; i<4096; i++) {
            int x=i&15, y=i>>8, z=i>>4&15;
            if (chunk.getBlock(x,y,z)==Blocks.PARTIAL && chunk.generatedAt(x,y,z)==null) edited++;
        }
        if (edited < 24) return false;
        var count = new Scratch();
        count.countOnly = true;
        count.maxBytes = MAX_STAGED_BYTES;
        try {
            emit(chunk, count);
            return false;
        } catch (BudgetExceeded limit) {
            return true;
        }
    }

    /** An auxiliary or first-load proxy. Use one representative occupied material per partial block. */
    static Chunk coarse(Chunk source) {
        Chunk proxy = new Chunk();
        proxy.terrainVersion = source.terrainVersion;
        for (int y = 0; y < SIDE; y++) {
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) {
                    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                    int type = coarseMaterial(source, x, y, z);
                    if (isFullBlock(type)) proxy.setBlock(x, y, z, type);
                }
            }
        }
        return proxy;
    }

    private static int coarseMaterial(Chunk source, int x, int y, int z) {
        int type = source.getBlock(x, y, z);
        if (type != Blocks.PARTIAL) return type;

        // The first occupied cell wins. Scan X fastest, then Z, then Y.
        int minX = x * CELLS_PER_BLOCK;
        int minY = y * CELLS_PER_BLOCK;
        int minZ = z * CELLS_PER_BLOCK;
        for (int i = 0; i < CELLS_PER_BLOCK * CELLS_PER_BLOCK * CELLS_PER_BLOCK; i++) {
            int raw = source.value(minX + (i & 15), minY + (i >> 8), minZ + ((i >> 4) & 15));
            if (raw != 0) return WorldVoxels.decode(raw);
        }
        return Blocks.AIR;
    }

    private static void emit(Chunk chunk, Scratch out) {
        out.detailed = Terrain.detailedVersion(chunk.terrainVersion);
        if (out.detailed) {
            // Cache one material per whole block, never a dense fine voxel array.
            for (int i = 0; i < out.types.length; i++)
                out.types[i] = chunk.getBlock(i&15, i>>8, (i>>4)&15);
        }
        if (chunk.hasFractional()) appendFractionalBlocks(chunk, out);
        for (Face face : FACES) {
            int axis = faceAxis(face);
            for (int slice = 0; slice < SIDE; slice++) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                fillMask(chunk, face, axis, slice, out);
                mergeFaces(out, face, axis, slice);
            }
        }
    }

    // Each slice uses the two remaining axes in cyclic order: X -> YZ, Y -> ZX, Z -> XY.
    private static void fillMask(Chunk chunk, Face face, int axis, int slice, Scratch out) {
        int[] mask = out.mask;
        for (int row = 0; row < SIDE; row++) {
            for (int col = 0; col < SIDE; col++) {
                mask[row * SIDE + col] =
                        switch (axis) {
                            case 0 -> visibleValue(out, chunk, face, slice, col, row);
                            case 1 -> visibleValue(out, chunk, face, row, slice, col);
                            case 2 -> visibleValue(out, chunk, face, col, row, slice);
                            default -> throw new IllegalArgumentException("Unknown face axis");
                        };
            }
        }
    }

    private static boolean isFullBlock(int type) {
        return type != Blocks.AIR && type != Blocks.PARTIAL && !Blocks.isModel(type);
    }

    private static int visibleValue(Scratch out, Chunk chunk, Face face, int x, int y, int z) {
        int type = out.detailed ? out.types[chunk.index(x,y,z)] : chunk.getBlock(x,y,z);
        if (!isFullBlock(type)) return 0;
        int nx = x + face.dx(), ny = y + face.dy(), nz = z + face.dz();
        int neighbor = out.detailed && (nx|ny|nz) >= 0 && (nx|ny|nz) < 16
                ? out.types[chunk.index(nx,ny,nz)] : chunk.neighbor(nx,ny,nz);
        if (neighbor == Blocks.PARTIAL && Terrain.detailedVersion(chunk.terrainVersion)) {
            strips(out, chunk, x, y, z, TerrainCell.full(type), face, neighbor);
            return 0;
        }
        // Water needs the opaque floor and walls behind its refracted surface.
        boolean submerged = neighbor == Blocks.WATER && type != Blocks.WATER;
        if (isFullBlock(neighbor) && !submerged) return 0;
        // Isolate blended top faces in the greedy mask. Bits 8–23 are unused on
        // ordinary blocks, so decoding still returns the original material.
        if (face == Face.TOP && dev.jayms.net.Terrain.evolvedVersion(chunk.terrainVersion)
                && TerrainPalette.ground(type)) {
            for (Face side : FACES) {
                if (side.dy() != 0) continue;
                int other = chunk.paletteNeighbor(x+side.dx(),y,z+side.dz());
                if (other != type && TerrainPalette.ground(other))
                    return WorldVoxels.encode(type) | ((1+x+16*z) << 8);
            }
        }
        // Compare encoded values so adjacent LEDs of different colours never merge.
        return chunk.value(x * CELLS_PER_BLOCK, y * CELLS_PER_BLOCK, z * CELLS_PER_BLOCK);
    }

    private static void mergeFaces(Scratch out, Face face, int axis, int slice) {
        int[] mask = out.mask;
        int horizontal = (axis + 1) % 3;
        int vertical = (axis + 2) % 3;
        out.origin[axis] = slice;
        out.scale[axis] = 1;
        for (int row = 0; row < SIDE; row++) {
            for (int col = 0; col < SIDE; ) {
                int start = row * SIDE + col;
                int raw = mask[start];
                if (raw == 0) {
                    col++;
                    continue;
                }
                int width = 1;
                while (col + width < SIDE && mask[start + width] == raw) width++;
                int height = 1;
                while (row + height < SIDE && matchesRow(mask, start + height * SIDE, width, raw))
                    height++;

                out.origin[horizontal] = col;
                out.origin[vertical] = row;
                out.scale[horizontal] = width;
                out.scale[vertical] = height;
                appendQuad(out, face, WorldVoxels.decode(raw));

                // The current row is consumed by advancing col. Only later rows need clearing.
                for (int dy = 1; dy < height; dy++) {
                    int offset = start + dy * SIDE;
                    Arrays.fill(mask, offset, offset + width, 0);
                }
                col += width;
            }
        }
    }

    private static boolean matchesRow(int[] mask, int start, int width, int value) {
        for (int i = 0; i < width; i++) {
            if (mask[start + i] != value) return false;
        }
        return true;
    }

    private static int faceMaterial(int type, float normalY) {
        return type == Blocks.GRASS && normalY < 1 ? Blocks.DIRT : type;
    }

    private static void appendQuad(Scratch out, Face face, int type) {
        int first = out.beginQuad();
        if (out.countOnly) return;
        float[] color = Blocks.color(faceMaterial(type, face.dy()));
        float[] corners = face.vertices();
        for (int vertex = 0; vertex < QUAD_VERTICES; vertex++) {
            for (int axis = 0; axis < 3; axis++) {
                out.vertices.add(out.origin[axis] + corners[vertex * 3 + axis] * out.scale[axis]);
            }
            out.vertices.add(face.dx());
            out.vertices.add(face.dy());
            out.vertices.add(face.dz());
            for (float component : color) out.vertices.add(component);
        }
        for (int index : FACE_INDICES) out.indices.add(first + index);
    }

    private static void appendFractionalBlocks(Chunk chunk, Scratch out) {
        for (int y = 0; y < SIDE; y++) {
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) {
                    if (chunk.getBlock(x, y, z) != Blocks.PARTIAL) continue;
                    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                    appendFractionalBlock(out, chunk, x, y, z);
                }
            }
        }
    }

    private static void appendFractionalBlock(Scratch out, Chunk chunk, int x, int y, int z) {
        TerrainCell generated = chunk.generatedAt(x, y, z);
        if (generated == null) {
            // Edits invalidate the compact terrain cell and require full voxel sampling.
            appendVoxelGeometry(out, chunk, x, y, z);
            return;
        }

        for (Face face : FACES) {
            int neighbor = chunk.neighbor(x + face.dx(), y + face.dy(), z + face.dz());
            strips(out, chunk, x, y, z, generated, face, neighbor);
        }
    }

    private static int faceAxis(Face face) {
        if (face.dx() != 0) return 0;
        return face.dy() != 0 ? 1 : 2;
    }

    private enum StripSampling {
        EDITED, QUARTER, FLAT;

        int stride(int axis) {
            if (this == EDITED) return 1;
            // A flat stack still has four distinct heights along Y.
            return this == FLAT && axis != 1 ? CELLS_PER_BLOCK : 4;
        }
    }

    /** Emit one block's exposed quarter planes in face order. */
    private static void strips(Scratch out, Chunk chunk, int x, int y, int z,
                               TerrainCell own, Face face, int neighbor) {
        int axis = faceAxis(face);
        StripMask mask = out.stripMask;
        mask.block[0] = x;
        mask.block[1] = y;
        mask.block[2] = z;
        mask.u = (axis + 1) % 3;
        mask.v = (axis + 2) % 3;
        TerrainCell other = neighbor == Blocks.PARTIAL
                ? chunk.generatedAt(x + face.dx(), y + face.dy(), z + face.dz()) : null;
        int boundary = face.dx() + face.dy() + face.dz() > 0 ? 3 : 0;
        for (int plane = 0; plane < 4; plane++) {
            boolean edge = plane == boundary;
            if (edge) {
                if (isFullBlock(neighbor) && neighbor != Blocks.WATER) continue;
            } else if (own.type() != Blocks.PARTIAL || (own.flat() && face.dy() == 0)) {
                continue;
            }

            StripSampling sampling = stripSampling(own, other, neighbor, edge);
            mask.du = sampling.stride(mask.u);
            mask.dv = sampling.stride(mask.v);
            mask.local[axis] = plane * 4 + boundary;
            mask.fill(chunk, own, face, edge, other, neighbor);
            out.origin[axis] = mask.block[axis] + plane * .25f;
            out.scale[axis] = .25f;
            mask.merge(out, face);
        }
    }

    private static StripSampling stripSampling(TerrainCell own, TerrainCell other, int neighbor, boolean edge) {
        if (edge && neighbor == Blocks.PARTIAL && other == null) return StripSampling.EDITED;
        if (own.flat() && (!edge || other == null || other.flat())) return StripSampling.FLAT;
        return StripSampling.QUARTER;
    }

    /** Thread-local workspace for one plane. Only the active rectangle is read after fill. */
    private static final class StripMask {
        final int[] materials = new int[CELLS_PER_BLOCK * CELLS_PER_BLOCK];
        final int[] local = new int[3];
        final int[] block = new int[3];
        int u, v, du, dv;

        void fill(Chunk chunk, TerrainCell own, Face face, boolean edge, TerrainCell other, int neighbor) {
            int[] p = local;
            int index = 0;
            for (int row = 0; row < CELLS_PER_BLOCK; row += dv) {
                p[v] = row;
                for (int col = 0; col < CELLS_PER_BLOCK; col += du) {
                    p[u] = col;
                    int type = own.material(p[0], p[1], p[2]);
                    int adjacent = adjacentMaterial(chunk, own, face, edge, other, neighbor);
                    boolean blocked = isFullBlock(adjacent) && (adjacent != Blocks.WATER || type == Blocks.WATER);
                    materials[index++] = blocked ? 0 : type;
                }
            }
        }

        private int adjacentMaterial(Chunk chunk, TerrainCell own, Face face,
                                            boolean edge, TerrainCell other, int neighbor) {
            int x = local[0] + face.dx();
            int y = local[1] + face.dy();
            int z = local[2] + face.dz();
            if (!edge) return own.material(x, y, z);
            if (other != null) return other.material(x & 15, y & 15, z & 15);
            if (neighbor != Blocks.PARTIAL) return neighbor;

            // Edited neighbours have no compact stack. Sample their actual sub-block geometry.
            return WorldVoxels.decode(chunk.value(block[0] * 16 + x,
                    block[1] * 16 + y, block[2] * 16 + z));
        }

        void merge(Scratch out, Face face) {
            int width = CELLS_PER_BLOCK / du, height = CELLS_PER_BLOCK / dv;
            for (int row = 0; row < height; row++) {
                for (int col = 0; col < width; ) {
                    int start = row * width + col;
                    int type = materials[start];
                    if (type == 0) {
                        col++;
                        continue;
                    }
                    int w = 1, h = 1;
                    while (col + w < width && materials[start + w] == type) w++;
                    while (row + h < height && matchesRow(materials, start + h * width, w, type)) {
                        int next = start + h * width;
                        Arrays.fill(materials, next, next + w, 0);
                        h++;
                    }
                    out.origin[u] = block[u] + col * du / 16f;
                    out.origin[v] = block[v] + row * dv / 16f;
                    out.scale[u] = w * du / 16f;
                    out.scale[v] = h * dv / 16f;
                    appendQuad(out, face, type);
                    col += w;
                }
            }
        }
    }

    private static void appendVoxelGeometry(Scratch out, Chunk chunk, int bx, int by, int bz) {
        int cellX = bx * CELLS_PER_BLOCK;
        int cellY = by * CELLS_PER_BLOCK;
        int cellZ = bz * CELLS_PER_BLOCK;
        try {
            ModelMesher.VoxelSampler sampler = (x,y,z) ->
                    WorldVoxels.surfaceColor(chunk.value(cellX + x, cellY + y, cellZ + z));
            if (out.countOnly) {
                out.emitted += (long) QUAD_BYTES * ModelMesher.count(CELLS_PER_BLOCK, sampler, MAX_PARTIAL_QUADS);
                if (out.emitted > out.maxBytes) throw new BudgetExceeded(Limit.PAYLOAD);
                return;
            }
            var geometry = ModelMesher.mesh(CELLS_PER_BLOCK, sampler, MAX_PARTIAL_QUADS);
            float[] vertices = geometry.vertices();
            for (int q = 0; q < geometry.quads(); q++) {
                int first = out.beginQuad();
                for (int k = 0; k < QUAD_VERTICES; k++) {
                    int i = (q * QUAD_VERTICES + k) * VERTEX_FLOATS;
                    out.vertices.add(vertices[i] + bx);
                    out.vertices.add(vertices[i + 1] + by);
                    out.vertices.add(vertices[i + 2] + bz);
                    for (int j = 3; j < VERTEX_FLOATS; j++) out.vertices.add(vertices[i + j]);
                }
                for (int i = 0; i < 6; i++)
                    out.indices.add(first + geometry.indices()[q * 6 + i] - q * QUAD_VERTICES);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Fractional surface exceeds mesh budget", e);
        }
    }

    // Sample just inside the face so a point on the boundary selects the emitting block.
    private static int sampleCell(float[] vertices, int base, int axis) {
        float sum = 0;
        for (int j = 0; j < QUAD_VERTICES; j++) sum += vertices[base + j * VERTEX_FLOATS + axis];
        float normal = vertices[base + 3 + axis];
        return (int) Math.floor((sum / QUAD_VERTICES - normal * .001f) * CELLS_PER_BLOCK);
    }

    private static float[] buildSurface(Chunk chunk, float[] vertices) {
        float[] surface = new float[vertices.length / VERTEX_FLOATS * SURFACE_FLOATS];
        int next = 0;
        for (int base = 0; base < vertices.length; base += QUAD_VERTICES * VERTEX_FLOATS) {
            int raw =
                    chunk.value(
                            sampleCell(vertices, base, 0),
                            sampleCell(vertices, base, 1),
                            sampleCell(vertices, base, 2));
            int type = WorldVoxels.decode(raw);
            if (dev.jayms.net.Terrain.evolvedVersion(chunk.terrainVersion)
                    && vertices[base+4] == 1 && TerrainPalette.ground(type)) {
                int y = sampleCell(vertices, base, 1) / CELLS_PER_BLOCK;
                for (int j = 0; j < 4; j++) {
                    int offset = base + j * VERTEX_FLOATS;
                    int dx = (int) Face.TOP.vertices()[j*3], dz = (int) Face.TOP.vertices()[j*3+2];
                    int x = (int) vertices[offset] - dx, z = (int) vertices[offset+2] - dz;
                    TerrainPalette.blend(vertices, offset+6, type,
                            chunk.paletteNeighbor(x+2*dx-1,y,z), chunk.paletteNeighbor(x,y,z+2*dz-1));
                }
            }
            boolean led = type == Blocks.LED;
            int rgb = led ? WorldVoxels.lightColor(raw) : 0;
            float roughness =
                    switch (type) {
                        case Blocks.GLASS, Blocks.ICE -> .12f;
                        case Blocks.LED -> .25f;
                        default -> .85f;
                    };
            float layer =
                    type == Blocks.WATER
                            ? -2
                            : MaterialTextures.layer(faceMaterial(type, vertices[base + 4]));
            for (int j = 0; j < QUAD_VERTICES; j++) {
                if (led) {
                    int color = base + j * VERTEX_FLOATS + 6;
                    vertices[color] = (rgb >> 16 & 255) / 255f;
                    vertices[color + 1] = (rgb >> 8 & 255) / 255f;
                    vertices[color + 2] = (rgb & 255) / 255f;
                }
                surface[next++] = led ? 4 : 0;
                surface[next++] = roughness;
                surface[next++] = layer;
            }
        }
        return surface;
    }

    // Worker-local buffers never escape. Each MeshData owns trimmed copies.
    private static final class Scratch {
        final FloatBuilder vertices = new FloatBuilder();
        final IntBuilder indices = new IntBuilder();
        boolean detailed, countOnly;
        Chunk chunk;
        Consumer<MeshData> sink;
        int pageQuads;
        long emitted, maxBytes = DetailedMeshScheduler.MAX_RESULT_BYTES;

        int beginQuad() {
            if (sink != null && indices.count == pageQuads * 6) flush();
            if (vertices.count + 4L * VERTEX_FLOATS > FloatBuilder.MAX_ELEMENTS)
                throw new BudgetExceeded(Limit.VERTEX);
            if (indices.count + 6L > IntBuilder.MAX_ELEMENTS)
                throw new BudgetExceeded(Limit.INDEX);
            if (emitted + QUAD_BYTES > maxBytes) throw new BudgetExceeded(Limit.PAYLOAD);
            emitted += QUAD_BYTES;
            return vertices.count / VERTEX_FLOATS;
        }

        MeshData page(Chunk source) {
            float[] copy = vertices.array();
            return new MeshData(copy, indices.array(), buildSurface(source, copy));
        }

        void flush() {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            sink.accept(page(chunk));
            vertices.count = indices.count = 0;
        }

        final int[] types = new int[4096];
        final StripMask stripMask = new StripMask();
        final int[] mask = new int[SIDE * SIDE];
        final float[] origin = new float[3];
        final float[] scale = new float[3];

        void reset() {
            emitted = 0;
            vertices.reset();
            indices.reset();
        }
    }

    private static final int INITIAL_CAPACITY = 1024;
    private static final int RETAINED_CAPACITY = 262144;

    private static final class FloatBuilder {
        private static final int MAX_ELEMENTS = 6_000_000;
        private float[] data = new float[INITIAL_CAPACITY];
        private int count;

        void reset() {
            count = 0;
            if (data.length > RETAINED_CAPACITY) data = new float[INITIAL_CAPACITY];
        }

        void add(float value) {
            if (count == MAX_ELEMENTS)
                throw new BudgetExceeded(Limit.VERTEX);
            if (count == data.length)
                data = Arrays.copyOf(data, Math.min(MAX_ELEMENTS, data.length * 2));
            data[count++] = value;
        }

        float[] array() {
            return Arrays.copyOf(data, count);
        }
    }

    private static final class IntBuilder {
        private static final int MAX_ELEMENTS = 2_000_000;
        private int[] data = new int[INITIAL_CAPACITY];
        private int count;

        void reset() {
            count = 0;
            if (data.length > RETAINED_CAPACITY) data = new int[INITIAL_CAPACITY];
        }

        void add(int value) {
            if (count == MAX_ELEMENTS)
                throw new BudgetExceeded(Limit.INDEX);
            if (count == data.length)
                data = Arrays.copyOf(data, Math.min(MAX_ELEMENTS, data.length * 2));
            data[count++] = value;
        }

        int[] array() {
            return Arrays.copyOf(data, count);
        }
    }
}
