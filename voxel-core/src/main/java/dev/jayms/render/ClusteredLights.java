package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.ShaderProgram;
import dev.jayms.World;
import dev.jayms.net.Protocol;

import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.*;

/** Local, sliced light capture/build/upload. All world and GL access stays on the owner. */
public final class ClusteredLights implements AutoCloseable {
    public record Light(Vector3f position, Vector3f color, float radius) {}

    private static final int STEPS_PER_UPDATE = 512;
    private static final int FIRST_CHUNK_Y = Math.floorDiv(LightGrid.CAPTURE_MIN_Y, Chunk.HEIGHT);
    private static final int LAST_CHUNK_Y = Math.floorDiv(LightGrid.CAPTURE_MAX_Y, Chunk.HEIGHT);

    private enum Stage {
        IDLE,
        CAPTURE,
        BUILD_CELLS,
        UPLOAD_GRID,
        UPLOAD_INDICES,
        UPLOAD_LIGHTS
    }

    private static final class Stores {
        final int cluster = glGenTextures(), indices = glGenTextures(), lights = glGenTextures();
        final int indexBuffer = glGenBuffers(), lightBuffer = glGenBuffers();
        long fence;

        Stores(LightGrid grid) {
            glActiveTexture(GL_TEXTURE11);
            glBindTexture(GL_TEXTURE_3D, cluster);
            glTexImage3D(
                    GL_TEXTURE_3D,
                    0,
                    GL_RG32I,
                    LightGrid.WIDTH,
                    LightGrid.HEIGHT,
                    LightGrid.DEPTH,
                    0,
                    GL_RG_INTEGER,
                    GL_INT,
                    (IntBuffer) null);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glBindBuffer(GL_TEXTURE_BUFFER, indexBuffer);
            glBufferData(
                    GL_TEXTURE_BUFFER, (long) grid.indices.length * Integer.BYTES, GL_DYNAMIC_DRAW);
            glBindTexture(GL_TEXTURE_BUFFER, indices);
            glTexBuffer(GL_TEXTURE_BUFFER, GL_R32I, indexBuffer);
            glBindBuffer(GL_TEXTURE_BUFFER, lightBuffer);
            glBufferData(
                    GL_TEXTURE_BUFFER, (long) grid.lightData.length * Float.BYTES, GL_DYNAMIC_DRAW);
            glBindTexture(GL_TEXTURE_BUFFER, lights);
            glTexBuffer(GL_TEXTURE_BUFFER, GL_RGBA32F, lightBuffer);
            glBindBuffer(GL_TEXTURE_BUFFER, 0);
            glActiveTexture(GL_TEXTURE0);
        }

        void retire() {
            if (fence == 0) fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        }

        boolean available() {
            if (fence == 0) return true;
            int s = glClientWaitSync(fence, 0, 0);
            if (s == GL_WAIT_FAILED)
                throw new IllegalStateException("Light cluster retirement fence failed");
            if (s != GL_ALREADY_SIGNALED && s != GL_CONDITION_SATISFIED) return false;
            glDeleteSync(fence);
            fence = 0;
            return true;
        }

        void close() {
            if (fence != 0) glDeleteSync(fence);
            glDeleteTextures(cluster);
            glDeleteTextures(indices);
            glDeleteTextures(lights);
            glDeleteBuffers(indexBuffer);
            glDeleteBuffers(lightBuffer);
        }
    }

    private final LightGrid grid = new LightGrid();
    private final Stores[] stores = {new Stores(grid), new Stores(grid)};
    private int active;
    private final IntBuffer scratch = MemoryUtil.memAllocInt(16 * 1024);
    // The upload stages are sequential, so they can share one native allocation.
    private final FloatBuffer floatScratch =
            MemoryUtil.memFloatBuffer(MemoryUtil.memAddress(scratch), grid.lightData.length);

    private List<Light> emitters = List.of();
    private final Vector3f origin = new Vector3f();
    private World acceptedWorld, pendingWorld;
    private long revision = Long.MIN_VALUE, pendingRevision;
    private int centerX, centerZ, pendingX, pendingY, pendingZ;
    private Stage stage = Stage.IDLE;
    private int minChunkX, minChunkZ, columnsWide, columnCount;
    private int column, chunkY, cell, uploadOffset;
    private Iterator<Protocol.Edit> edits = Collections.emptyIterator();
    private boolean closed;

    public List<Light> emitters() {
        return emitters;
    }

    public boolean update(World world, float x, float z) {
        return update(world, x, z, System.nanoTime() + FrameBudget.STREAMING_CPU_NANOS);
    }

    /**
     * Advance bounded work on the owner thread. Only complete grids become visible to draw calls.
     */
    public boolean update(World world, float x, float z, long deadline) {
        if (closed || System.nanoTime() >= deadline) return false;
        int tx = Math.floorDiv((int) Math.floor(x), Chunk.WIDTH) * Chunk.WIDTH;
        int tz = Math.floorDiv((int) Math.floor(z), Chunk.LENGTH) * Chunk.LENGTH;
        int radius = LightGrid.CAPTURE_RADIUS;
        long current =
                world.localRevision(tx - radius, tx + radius - 1, tz - radius, tz + radius - 1);
        if (acceptedWorld == world && revision == current && centerX == tx && centerZ == tz
                && origin.y == world.lightingBase())
            return false;
        if (stage == Stage.IDLE
                || pendingWorld != world
                || pendingY != world.lightingBase()
                || pendingX != tx
                || pendingZ != tz
                || pendingRevision != current) restart(world, tx, tz, current);

        try {
            Stores next = stores[active ^ 1];
            for (int step = 0; step < STEPS_PER_UPDATE && System.nanoTime() < deadline; step++) {
                switch (stage) {
                    case CAPTURE -> captureStep();
                    case BUILD_CELLS -> {
                        if (cell < LightGrid.CELL_COUNT) {
                            grid.buildCell(cell++);
                        } else if (grid.empty() && emitters.isEmpty() && acceptedWorld == world) {
                            // The currently bound grid already contains no references.
                            commit();
                            return true;
                        } else stage = Stage.UPLOAD_GRID;
                    }
                    case UPLOAD_GRID -> {
                        if (!next.available()) return false;
                        uploadGrid(next);
                        stage = Stage.UPLOAD_INDICES;
                    }
                    case UPLOAD_INDICES -> {
                        uploadIndices(next);
                        if (uploadOffset == grid.indexCount()) stage = Stage.UPLOAD_LIGHTS;
                    }
                    case UPLOAD_LIGHTS -> {
                        uploadLights(next);
                        stores[active].retire();
                        active ^= 1;
                        commit();
                        return true;
                    }
                    case IDLE -> throw new IllegalStateException("No pending light grid");
                }
            }
            return false;
        } finally {
            glBindBuffer(GL_TEXTURE_BUFFER, 0);
            glActiveTexture(GL_TEXTURE0);
        }
    }

    private void restart(World world, int x, int z, long stamp) {
        // A discarded upload may still be writing the inactive store.
        if (stage == Stage.UPLOAD_INDICES || stage == Stage.UPLOAD_LIGHTS)
            stores[active ^ 1].retire();
        pendingWorld = world;
        pendingRevision = stamp;
        pendingX = x;
        pendingY = world.lightingBase();
        pendingZ = z;
        int radius = LightGrid.CAPTURE_RADIUS;
        minChunkX = Math.floorDiv(x - radius, Chunk.WIDTH);
        minChunkZ = Math.floorDiv(z - radius, Chunk.LENGTH);
        columnsWide = Math.floorDiv(x + radius - 1, Chunk.WIDTH) - minChunkX + 1;
        columnCount = columnsWide * (Math.floorDiv(z + radius - 1, Chunk.LENGTH) - minChunkZ + 1);
        column = cell = uploadOffset = 0;
        chunkY = FIRST_CHUNK_Y;
        edits = Collections.emptyIterator();
        grid.reset(x, z, pendingY);
        stage = Stage.CAPTURE;
    }

    private void captureStep() {
        if (grid.full()) {
            stage = Stage.BUILD_CELLS;
        } else if (edits.hasNext()) {
            grid.capture(edits.next());
        } else if (column == columnCount) {
            stage = Stage.BUILD_CELLS;
        } else {
            int x = minChunkX + column % columnsWide;
            int z = minChunkZ + column / columnsWide;
            edits = pendingWorld.editsInChunk(new ChunkPos(x, chunkY + (pendingY - LightGrid.MIN_Y) / Chunk.HEIGHT, z)).iterator();
            if (++chunkY > LAST_CHUNK_Y) {
                chunkY = FIRST_CHUNK_Y;
                column++;
            }
        }
    }

    private void uploadGrid(Stores next) {
        glActiveTexture(GL_TEXTURE11);
        glBindTexture(GL_TEXTURE_3D, next.cluster);
        scratch.clear().put(grid.ranges).flip();
        glTexSubImage3D(
                GL_TEXTURE_3D,
                0,
                0,
                0,
                0,
                LightGrid.WIDTH,
                LightGrid.HEIGHT,
                LightGrid.DEPTH,
                GL_RG_INTEGER,
                GL_INT,
                scratch);
    }

    private void uploadIndices(Stores next) {
        int count = Math.min(scratch.capacity(), grid.indexCount() - uploadOffset);
        if (count == 0) return;
        scratch.clear().put(grid.indices, uploadOffset, count).flip();
        glBindBuffer(GL_TEXTURE_BUFFER, next.indexBuffer);
        glBufferSubData(GL_TEXTURE_BUFFER, (long) uploadOffset * Integer.BYTES, scratch);
        uploadOffset += count;
    }

    private void uploadLights(Stores next) {
        floatScratch.clear().put(grid.lightData, 0, grid.uploadFloats()).flip();
        glBindBuffer(GL_TEXTURE_BUFFER, next.lightBuffer);
        glBufferSubData(GL_TEXTURE_BUFFER, 0, floatScratch);
    }

    private void commit() {
        acceptedWorld = pendingWorld;
        centerX = pendingX;
        centerZ = pendingZ;
        revision = pendingRevision;
        origin.set(centerX - LightGrid.HALF_WIDTH, pendingY, centerZ - LightGrid.HALF_WIDTH);
        emitters = grid.snapshot();
        stage = Stage.IDLE;
        edits = Collections.emptyIterator();
    }

    public void bind(ShaderProgram shader) {
        var s = stores[active];
        shader.setVector3("uClusterOrigin", origin.x, origin.y, origin.z);
        glActiveTexture(GL_TEXTURE11);
        glBindTexture(GL_TEXTURE_3D, s.cluster);
        shader.setInt("uClusters", 11);
        glActiveTexture(GL_TEXTURE12);
        glBindTexture(GL_TEXTURE_BUFFER, s.indices);
        shader.setInt("uLightIndices", 12);
        glActiveTexture(GL_TEXTURE13);
        glBindTexture(GL_TEXTURE_BUFFER, s.lights);
        shader.setInt("uLights", 13);
        shader.setInt(
                "uClusterReady",
                acceptedWorld == pendingWorld && revision != Long.MIN_VALUE ? 1 : 0);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        for (var s : stores) s.close();
        MemoryUtil.memFree(scratch);
        grid.reset(0, 0);
        emitters = List.of();
        pendingWorld = acceptedWorld = null;
        edits = Collections.emptyIterator();
    }
}
