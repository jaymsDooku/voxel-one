package dev.jayms;

import static dev.jayms.MeshData.SURFACE_FLOATS;
import static dev.jayms.MeshData.VERTEX_FLOATS;

import static org.lwjgl.opengl.GL11.GL_BYTE;
import static org.lwjgl.opengl.GL11.GL_FLOAT;
import static org.lwjgl.opengl.GL11.GL_NO_ERROR;
import static org.lwjgl.opengl.GL11.glGetError;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.glEnableVertexAttribArray;
import static org.lwjgl.opengl.GL20.glVertexAttrib3f;
import static org.lwjgl.opengl.GL20.glVertexAttribPointer;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL31.*;
import static org.lwjgl.opengl.GL33.glVertexAttribDivisor;
import static org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER;
import static org.lwjgl.opengl.GL40.glDrawElementsIndirect;

import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/** Owns a vertex array and its buffers on the OpenGL context thread. */
public final class Mesh implements AutoCloseable {

    private static final int SURFACE_ATTRIBUTE = 4;
    private static final int BOX_FLOATS = 9;
    private static long residentBytes, peakResidentBytes, drawCalls, triangles;

    private enum UploadMode {
        IMMEDIATE,
        STAGED
    }

    private final int vao;
    private final int vbo;
    private final int ebo;
    private int surfaceBuffer;

    private final int indexCount;
    private final long bytes;
    private long instanceBytes;
    private int instances;
    private FloatBuffer instanceData;
    private boolean closed;

    public static void beginFrame() {
        drawCalls = triangles = 0;
    }

    public static long drawCalls() {
        return drawCalls;
    }

    public static long triangles() {
        return triangles;
    }

    public static long estimatedResidentBytes() {
        return residentBytes;
    }

    private static void account(long bytes) {
        residentBytes += bytes;
        peakResidentBytes = Math.max(peakResidentBytes, residentBytes);
    }

    /** Process high water, including overlapping old and staged buffers. */
    public static long peakResidentBytes() { return peakResidentBytes; }

    public Mesh(MeshData data) {
        this(data, UploadMode.IMMEDIATE);
    }

    private Mesh(MeshData data, UploadMode mode) {
        if (mode == UploadMode.IMMEDIATE
                && data.surface() != null
                && data.surface().length
                        != data.vertices().length / VERTEX_FLOATS * SURFACE_FLOATS) {
            throw new IllegalArgumentException("Surface attribute count");
        }
        indexCount = data.indices().length;
        bytes = DetailedMeshScheduler.bytes(data);
        vao = glGenVertexArrays();
        vbo = glGenBuffers();
        ebo = glGenBuffers();
        glBindVertexArray(vao);

        // Both paths use the same VAO layout. Staged uploads reserve storage now and
        // fill it incrementally in Upload.pump on the context thread.
        if (mode == UploadMode.STAGED) {
            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferData(
                    GL_ARRAY_BUFFER, (long) data.vertices().length * Float.BYTES, GL_STATIC_DRAW);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ebo);
            glBufferData(
                    GL_ELEMENT_ARRAY_BUFFER, (long) indexCount * Integer.BYTES, GL_STATIC_DRAW);
        } else {
            uploadVertices(data.vertices());
            uploadIndices(data.indices());
        }
        int stride = VERTEX_FLOATS * Float.BYTES;
        bindTriple(0, stride, 0); // position
        bindTriple(1, stride, 3L * Float.BYTES); // normal
        bindTriple(2, stride, 6L * Float.BYTES); // colour

        if (data.surface() != null) {
            surfaceBuffer = glGenBuffers();
            glBindBuffer(GL_ARRAY_BUFFER, surfaceBuffer);
            if (mode == UploadMode.STAGED) {
                glBufferData(
                        GL_ARRAY_BUFFER,
                        (long) data.surface().length * Float.BYTES,
                        GL_STATIC_DRAW);
            } else {
                glBufferData(GL_ARRAY_BUFFER, data.surface(), GL_STATIC_DRAW);
            }
            bindTriple(SURFACE_ATTRIBUTE, SURFACE_FLOATS * Float.BYTES, 0);
        } else if (data.coarseLayers()!=null) {
            surfaceBuffer = glGenBuffers();
            glBindBuffer(GL_ARRAY_BUFFER,surfaceBuffer);
            byte[] layers = data.coarseLayers();
            if (mode==UploadMode.STAGED) glBufferData(GL_ARRAY_BUFFER,layers.length,GL_STATIC_DRAW);
            else {
                ByteBuffer buffer = MemoryUtil.memAlloc(layers.length);
                try {
                    glBufferData(GL_ARRAY_BUFFER,buffer.put(layers).flip(),GL_STATIC_DRAW);
                } finally {
                    MemoryUtil.memFree(buffer);
                }
            }
            glVertexAttribPointer(SURFACE_ATTRIBUTE,1,GL_BYTE,false,1,0L);
            glEnableVertexAttribArray(SURFACE_ATTRIBUTE);
        }
        glBindVertexArray(0);
        account(bytes);
    }

    private static void bindTriple(int location, int stride, long offset) {
        glVertexAttribPointer(location, 3, GL_FLOAT, false, stride, offset);
        glEnableVertexAttribArray(location);
    }

    /** One upload in flight. Buffer copies are split into bounded slices on the GL thread. */
    public static final class Upload implements AutoCloseable {
        private static final int SCRATCH_BYTES = 256 * 1024;
        // Each upload unit is a float, an index or four signed layer bytes.
        private static final int ELEMENT_BYTES = Float.BYTES;
        private static final int VERTICES = 0;
        private static final int INDICES = 1;
        private static final int SURFACE = 2;
        private final Mesh mesh;
        private final MeshData data;
        private final ByteBuffer scratch;
        private int buffer = VERTICES;
        private int elementOffset;
        private boolean taken, closed;

        public Upload(MeshData data) {
            int trace = OwnerTrace.begin("mesh.allocate");
            try {
                this.data = data;
                mesh = new Mesh(data, UploadMode.STAGED);
                try {
                    if (glGetError() != GL_NO_ERROR)
                        throw new IllegalStateException("Mesh buffer allocation failed");
                    scratch = MemoryUtil.memAlloc(SCRATCH_BYTES);
                } catch (RuntimeException e) {
                    mesh.close();
                    throw e;
                }
            } finally {
                OwnerTrace.end(trace, DetailedMeshScheduler.bytes(data));
            }
        }

        public int pump(int byteBudget, long deadline) {
            int trace = OwnerTrace.begin("mesh.upload");
            try {
                int uploaded = 0;
                while (!ready() && uploaded < byteBudget && System.nanoTime() < deadline) {
                    int remaining = elementCount() - elementOffset;
                    if (remaining == 0) {
                        buffer++;
                        elementOffset = 0;
                        continue;
                    }
                    int available = Math.min(scratch.capacity(), byteBudget - uploaded);
                    int count = Math.min(remaining, available / ELEMENT_BYTES);
                    if (count == 0) break;
                    uploadSlice(count);
                    elementOffset += count;
                    uploaded += count * ELEMENT_BYTES;
                }
                glBindBuffer(GL_COPY_WRITE_BUFFER, 0);
                if (glGetError() != GL_NO_ERROR)
                    throw new IllegalStateException("Mesh buffer upload failed");
                return uploaded;
            } finally {
                OwnerTrace.end(trace, byteBudget);
            }
        }

        private int elementCount() {
            return switch (buffer) {
                case VERTICES -> data.vertices().length;
                case INDICES -> data.indices().length;
                case SURFACE -> data.coarseLayers()==null ? data.surface().length : data.coarseLayers().length/4;
                default -> throw new IllegalStateException("No remaining buffer");
            };
        }

        private void uploadSlice(int count) {
            scratch.clear();
            int target;
            if (buffer == INDICES) {
                scratch.asIntBuffer().put(data.indices(), elementOffset, count);
                target = mesh.ebo;
            } else if (buffer==SURFACE && data.coarseLayers()!=null) {
                scratch.put(data.coarseLayers(),elementOffset*4,count*4).flip();
                target = mesh.surfaceBuffer;
            } else {
                float[] values = buffer == VERTICES ? data.vertices() : data.surface();
                scratch.asFloatBuffer().put(values, elementOffset, count);
                target = buffer == VERTICES ? mesh.vbo : mesh.surfaceBuffer;
            }
            scratch.limit(count * ELEMENT_BYTES);
            // COPY_WRITE_BUFFER keeps the active VAO's element binding intact.
            glBindBuffer(GL_COPY_WRITE_BUFFER, target);
            glBufferSubData(GL_COPY_WRITE_BUFFER, (long) elementOffset * ELEMENT_BYTES, scratch);
        }

        public boolean ready() {
            return buffer > SURFACE || (buffer == SURFACE && mesh.surfaceBuffer == 0);
        }

        /** Transfer ownership to the caller. Closing an abandoned upload frees its mesh. */
        public Mesh take() {
            if (!ready()) throw new IllegalStateException("Upload incomplete");
            taken = true;
            return mesh;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            MemoryUtil.memFree(scratch);
            if (!taken) mesh.close();
        }
    }

    private void uploadVertices(float[] vertices) {
        FloatBuffer buffer = MemoryUtil.memAllocFloat(vertices.length);

        try {
            buffer.put(vertices).flip();

            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferData(GL_ARRAY_BUFFER, buffer, GL_STATIC_DRAW);
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    private void uploadIndices(int[] indices) {
        IntBuffer buffer = MemoryUtil.memAllocInt(indices.length);

        try {
            buffer.put(indices).flip();

            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ebo);
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, buffer, GL_STATIC_DRAW);
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    private void bindWithSurface(int count) {
        bindForDraw(count);
        if (surfaceBuffer == 0) glVertexAttrib3f(SURFACE_ATTRIBUTE, 0, .85f, -1);
    }

    private void bindForDraw(int instanceCount) {
        drawCalls++;
        triangles += (long) indexCount / 3 * instanceCount;
        glBindVertexArray(vao);
    }

    public void render() { renderPrefix(indexCount); }

    void renderPrefix(int count) {
        if (count < 0 || count > indexCount) throw new IllegalArgumentException("Invalid mesh range");
        bindWithSurface(1);
        triangles -= (indexCount-count)/3;
        glDrawElements(GL_TRIANGLES, count, GL_UNSIGNED_INT, 0L);
        glBindVertexArray(0);
    }

    public long byteSize() {
        return bytes;
    }

    public int indexCount() {
        return indexCount;
    }

    public void renderIndirect(int command) { renderIndirect(command, 0L); }

    public void renderIndirect(int command, long offset) {
        bindWithSurface(1);
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER, command);
        glDrawElementsIndirect(GL_TRIANGLES, GL_UNSIGNED_INT, offset);
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER, 0);
        glBindVertexArray(0);
    }

    public void renderInstanced(float[] positions) {
        renderInstanced(positions,positions.length/3);
    }

    void renderInstanced(float[] positions, int count) {
        if (count == 0) return;
        bindWithSurface(count);
        long positionBytes = (long) count*3 * Float.BYTES;
        account(positionBytes - instanceBytes);
        instanceBytes = positionBytes;

        if (instances == 0) {
            instances = glGenBuffers();
            glBindBuffer(GL_ARRAY_BUFFER, instances);
            bindTriple(3, 3 * Float.BYTES, 0);
            glVertexAttribDivisor(3, 1);
        }
        if (instanceData == null || instanceData.capacity() < positions.length) {
            if (instanceData != null) MemoryUtil.memFree(instanceData);
            instanceData = MemoryUtil.memAllocFloat(Math.max(64, positions.length));
        }
        instanceData.clear().put(positions,0,count*3).flip();
        glBindBuffer(GL_ARRAY_BUFFER, instances);
        glBufferData(GL_ARRAY_BUFFER, instanceData, GL_STREAM_DRAW);
        glDrawElementsInstanced(
                GL_TRIANGLES, indexCount, GL_UNSIGNED_INT, 0L, count);
        glBindVertexArray(0);
    }

    /** Packed center, scale and color triples; one bounded streaming buffer for music boxes. */
    public void renderColoredBoxes(float[] boxes, int count) {
        if (count == 0) return;
        bindForDraw(count);
        if (instances == 0) {
            instances = glGenBuffers();
            glBindBuffer(GL_ARRAY_BUFFER, instances);
            for (int i = 0; i < 3; i++) {
                bindTriple(5 + i, BOX_FLOATS * Float.BYTES, i * 3L * Float.BYTES);
                glVertexAttribDivisor(5 + i, 1);
            }
        }
        if (instanceData == null) {
            instanceData = MemoryUtil.memAllocFloat(boxes.length);
            instanceBytes = (long) boxes.length * Float.BYTES;
            account(instanceBytes);
            glBindBuffer(GL_ARRAY_BUFFER, instances);
            glBufferData(GL_ARRAY_BUFFER, instanceBytes, GL_STREAM_DRAW);
        }
        if (count * BOX_FLOATS > instanceData.capacity())
            throw new IllegalArgumentException("Music box capacity");
        instanceData.clear().put(boxes, 0, count * BOX_FLOATS).flip();
        glBindBuffer(GL_ARRAY_BUFFER, instances);
        glBufferSubData(GL_ARRAY_BUFFER, 0, instanceData);
        glDrawElementsInstanced(GL_TRIANGLES, indexCount, GL_UNSIGNED_INT, 0L, count);
        glBindVertexArray(0);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        residentBytes -= bytes + instanceBytes;
        if (instances != 0) glDeleteBuffers(instances);
        if (instanceData != null) MemoryUtil.memFree(instanceData);
        if (surfaceBuffer != 0) glDeleteBuffers(surfaceBuffer);
        glDeleteBuffers(ebo);
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
    }
}
