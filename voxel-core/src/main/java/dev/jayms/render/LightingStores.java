package dev.jayms.render;

import dev.jayms.OwnerTrace;
import java.nio.*;
import java.util.*;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.opengl.GL33.*;

/** Context-owned stores. Two generations per role suffice for active and pending lighting.
 * Released stores and scratch memory are reused; sky depth/buffer capacity grow geometrically.
 */
final class LightingStores implements AutoCloseable {
    private record Shape(int internal, int width, int height, int depth) {
        boolean fits(int format, int w, int h, int d, boolean growDepth) {
            if (internal != format || width != w || height != h) return false;
            return growDepth ? depth >= d : depth == d;
        }

        long bytes() {
            int bytesPerTexel = switch (internal) {
                case GL_RGBA16F -> 8;
                case GL_R16F -> 2;
                default -> 4;
            };
            return (long) width * height * depth * bytesPerTexel;
        }
    }

    private static final int GENERATIONS = 2;

    private abstract static class Store {
        final int id;
        boolean borrowed;
        long fence;

        Store(int id) {
            this.id = id;
        }

        boolean reusable() {
            if (borrowed) return false;
            if (fence == 0) return true;

            int status = glClientWaitSync(fence, 0, 0);
            if (status == GL_WAIT_FAILED) throw new IllegalStateException("Lighting retirement fence failed");
            if (status != GL_ALREADY_SIGNALED && status != GL_CONDITION_SATISFIED) return false;
            glDeleteSync(fence);
            fence = 0;
            return true;
        }

        int borrow() {
            borrowed = true;
            return id;
        }

        void release(String kind) {
            if (!borrowed) throw new IllegalStateException("Lighting " + kind + " released twice");
            borrowed = false;
            fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        }
    }

    private static final class Texture extends Store {
        final String role;
        final Map<Integer, Shape> levels = new HashMap<>();

        Texture(String role) {
            super(glGenTextures());
            this.role = role;
        }
    }

    private static final class Buffer extends Store {
        long capacity;

        Buffer() {
            super(glGenBuffers());
        }
    }

    private static final String[] VOLUME_ROLES = {
        "sky", "irradiance", "fine", "radiance", "distance", "probe0", "probe1", "probe2"
    };
    private static final String[] SKY_ROLES = {"sky"};
    private final Map<Integer, Texture> textures = new HashMap<>();
    private final Map<Integer, Buffer> buffers = new HashMap<>();
    private boolean closed;

    final IntBuffer integers = MemoryUtil.memAllocInt(512 * 1024);
    final ByteBuffer pixels = MemoryUtil.memAlloc(2 * 1024 * 1024);
    static final int PIXEL_UNIT_BYTES = 256 * 1024;
    static final int PIXEL_SLOTS = 64;
    final boolean directPixels;
    final int[] pixelBuffers = new int[PIXEL_SLOTS];
    private final long[] pixelFences = new long[PIXEL_SLOTS];
    private final ByteBuffer[] pixelMappings = new ByteBuffer[PIXEL_SLOTS];
    private int pixelCursor;
    private boolean pixelFlushPending;

    long allocations, allocationNanos;
    long directCopies, mappedCopies;
    int largestPixelCopy;

    LightingStores() {
        this(softwareRenderer());
    }

    private static boolean softwareRenderer() {
        String renderer = glGetString(GL_RENDERER);
        if (renderer == null) return false;
        String name = renderer.toLowerCase(Locale.ROOT);
        return name.contains("llvmpipe") || name.contains("softpipe");
    }

    LightingStores(boolean directPixels) {
        this.directPixels = directPixels;
        int prior = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        try {
            for (int slot = 0; slot < PIXEL_SLOTS; slot++) allocatePixelBuffer(slot);
        } catch (RuntimeException failure) {
            close();
            throw failure;
        } finally {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, prior);
        }
    }

    private void allocatePixelBuffer(int slot) {
        // Record ownership before allocating storage so close() can clean up a partial ring.
        pixelBuffers[slot] = glGenBuffers();
        if (pixelBuffers[slot] == 0) throw new IllegalStateException("Pixel staging buffer unavailable");
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, pixelBuffers[slot]);
        long start = System.nanoTime();
        glBufferData(GL_PIXEL_UNPACK_BUFFER, PIXEL_UNIT_BYTES, GL_STREAM_DRAW);
        allocationNanos += System.nanoTime() - start;
        allocations++;
    }

    /** Return false without waiting if every staging slot still has a copy in flight. */
    boolean pixels3D(
            int level, int x, int y, int z, int w, int h, int d,
            int format, int type, java.nio.Buffer data, int bytes) {
        int trace = OwnerTrace.begin("gl.pixels3D");
        try {
            if (closed) throw new IllegalStateException("Lighting stores closed");
            validatePixelRange(data, bytes);
            int slot = directPixels ? -1 : nextPixelSlot();
            if (!directPixels && slot < 0) return false;

            int prior = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, directPixels ? 0 : pixelBuffers[slot]);
            try {
                if (directPixels) {
                    // Software renderers can copy directly from client memory.
                    uploadDirect(level, x, y, z, w, h, d, format, type, data);
                    directCopies++;
                } else {
                    stagePixels(slot, data, bytes);
                    glTexSubImage3D(GL_TEXTURE_3D, level, x, y, z, w, h, d, format, type, 0L);
                    fencePixelSlot(slot);
                    mappedCopies++;
                }
                largestPixelCopy = Math.max(largestPixelCopy, bytes);
                return true;
            } finally {
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, prior);
            }
        } finally {
            OwnerTrace.end(trace, bytes);
        }
    }

    private static void validatePixelRange(java.nio.Buffer data, int bytes) {
        int stride = data instanceof ByteBuffer ? 1 : data instanceof ShortBuffer ? 2 : 4;
        if (!data.isDirect() || bytes < 0 || bytes > PIXEL_UNIT_BYTES
                || data.remaining() * (long) stride != bytes)
            throw new IllegalArgumentException("Pixel staging byte range");
    }

    private static void uploadDirect(
            int level, int x, int y, int z, int w, int h, int d,
            int format, int type, java.nio.Buffer data) {
        if (data instanceof ByteBuffer b)
            glTexSubImage3D(GL_TEXTURE_3D, level, x, y, z, w, h, d, format, type, b);
        else if (data instanceof ShortBuffer b)
            glTexSubImage3D(GL_TEXTURE_3D, level, x, y, z, w, h, d, format, type, b);
        else if (data instanceof IntBuffer b)
            glTexSubImage3D(GL_TEXTURE_3D, level, x, y, z, w, h, d, format, type, b);
        else if (data instanceof FloatBuffer b)
            glTexSubImage3D(GL_TEXTURE_3D, level, x, y, z, w, h, d, format, type, b);
        else throw new IllegalArgumentException("Pixel staging buffer type");
    }

    private int nextPixelSlot() {
        for (int i = 0; i < PIXEL_SLOTS; i++) {
            int slot = (pixelCursor + i) % PIXEL_SLOTS;
            long fence = pixelFences[slot];
            if (fence != 0) {
                int state = glClientWaitSync(fence, 0, 0);
                if (state == GL_WAIT_FAILED) throw new IllegalStateException("Pixel staging fence failed");
                if (state != GL_ALREADY_SIGNALED && state != GL_CONDITION_SATISFIED) continue;
                glDeleteSync(fence);
                pixelFences[slot] = 0;
            }
            pixelCursor = (slot + 1) % PIXEL_SLOTS;
            return slot;
        }
        return -1;
    }

    private void stagePixels(int slot, java.nio.Buffer data, int bytes) {
        long address;
        if (data instanceof ByteBuffer b) address = MemoryUtil.memAddress(b);
        else if (data instanceof ShortBuffer b) address = MemoryUtil.memAddress(b);
        else if (data instanceof IntBuffer b) address = MemoryUtil.memAddress(b);
        else if (data instanceof FloatBuffer b) address = MemoryUtil.memAddress(b);
        else throw new IllegalArgumentException("Pixel staging buffer type");

        // The slot fence has signaled, so the previous copy cannot race this write.
        ByteBuffer mapped = glMapBufferRange(GL_PIXEL_UNPACK_BUFFER, 0, PIXEL_UNIT_BYTES,
                GL_MAP_WRITE_BIT | GL_MAP_UNSYNCHRONIZED_BIT, pixelMappings[slot]);
        if (mapped == null) throw new IllegalStateException("Pixel staging mapping unavailable");
        pixelMappings[slot] = mapped;
        try {
            MemoryUtil.memCopy(address, MemoryUtil.memAddress(mapped), bytes);
        } finally {
            if (!glUnmapBuffer(GL_PIXEL_UNPACK_BUFFER))
                throw new IllegalStateException("Pixel staging mapping invalidated");
        }
    }

    private void fencePixelSlot(int slot) {
        pixelFences[slot] = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        if (pixelFences[slot] == 0) throw new IllegalStateException("Pixel staging fence unavailable");
        pixelFlushPending = true;
    }

    void flushPixels() {
        int trace = OwnerTrace.begin("gl.flush");
        try {
            if (!pixelFlushPending) return;
            glFlush();
            pixelFlushPending = false;
        } finally {
            OwnerTrace.end(trace, 0);
        }
    }

    int texture(String role) {
        if (closed) throw new IllegalStateException("Lighting stores closed");
        int count = 0;
        for (Texture texture : textures.values()) {
            if (!texture.role.equals(role)) continue;
            if (texture.reusable()) return texture.borrow();
            count++;
        }
        if (count >= GENERATIONS)
            throw new IllegalStateException("Lighting texture generations exceeded: " + role);
        Texture texture = new Texture(role);
        textures.put(texture.id, texture);
        return texture.borrow();
    }

    int buffer() {
        if (closed) throw new IllegalStateException("Lighting stores closed");
        for (Buffer buffer : buffers.values())
            if (buffer.reusable()) return buffer.borrow();
        if (buffers.size() >= GENERATIONS)
            throw new IllegalStateException("Lighting buffer generations exceeded");
        Buffer buffer = new Buffer();
        buffers.put(buffer.id, buffer);
        return buffer.borrow();
    }

    /** Poll only. Never wait on a store still referenced by queued GPU reads. */
    boolean available(boolean volume) {
        return available(volume, true);
    }

    boolean available(boolean volume, boolean atlas) {
        for (String role : volume ? VOLUME_ROLES : SKY_ROLES) {
            if (!atlas && role.equals("sky")) continue;
            if (!textureAvailable(role)) return false;
        }
        return !volume || bufferAvailable();
    }

    private boolean textureAvailable(String role) {
        int count = 0;
        boolean free = false;
        for (Texture texture : textures.values()) {
            if (!texture.role.equals(role)) continue;
            count++;
            // Poll every matching fence so completed retirements are cleaned up together.
            if (texture.reusable()) free = true;
        }
        return free || count < GENERATIONS;
    }

    private boolean bufferAvailable() {
        boolean free = false;
        for (Buffer buffer : buffers.values())
            if (buffer.reusable()) free = true;
        return free || buffers.size() < GENERATIONS;
    }

    void texture3D(
            int id, int level, int internal, int width, int height, int depth,
            int format, boolean growDepth) {
        Texture texture = textures.get(id);
        Shape existing = texture.levels.get(level);
        if (existing != null && existing.fits(internal, width, height, depth, growDepth)) return;

        int capacity = growDepth ? atlasDepth(depth) : depth;
        int type = internal == GL_R32I ? GL_INT : GL_FLOAT;
        long start = System.nanoTime();
        glTexImage3D(GL_TEXTURE_3D, level, internal, width, height, capacity, 0, format, type, (FloatBuffer) null);
        allocationNanos += System.nanoTime() - start;
        allocations++;
        texture.levels.put(level, new Shape(internal, width, height, capacity));
    }

    // Round up to a power of two, limiting spare layers to the GPU's texture depth.
    private static int atlasDepth(int required) {
        int limit = glGetInteger(GL_MAX_3D_TEXTURE_SIZE);
        int rounded = Integer.highestOneBit(Math.max(1, required - 1)) << 1;
        return Math.max(required, Math.min(limit, rounded));
    }

    void bufferData(int id, long bytes) {
        Buffer buffer = buffers.get(id);
        if (buffer.capacity >= bytes) return;

        long rounded = Long.highestOneBit(Math.max(1, bytes - 1)) << 1;
        long capacity = Math.max(64 * 1024, rounded);
        long start = System.nanoTime();
        glBufferData(GL_TEXTURE_BUFFER, capacity, GL_DYNAMIC_DRAW);
        allocationNanos += System.nanoTime() - start;
        allocations++;
        buffer.capacity = capacity;
    }

    void releaseTexture(int id) {
        if (id == 0) return;
        Texture texture = textures.get(id);
        if (texture == null) glDeleteTextures(id);
        else texture.release("texture");
    }

    void releaseBuffer(int id) {
        if (id == 0) return;
        Buffer buffer = buffers.get(id);
        if (buffer == null) glDeleteBuffers(id);
        else buffer.release("buffer");
    }

    private static final int WIDTH = 96, HEIGHT = 128, DEPTH = 96;
    private static final int FINE_NODE_CAPACITY = 1_048_576;

    static int skyLayers(int entries, int width, int height) {
        int layerSize = width * height;
        return (entries + layerSize - 1) / layerSize;
    }

    record AtlasShape(int width, int height) {
        int reservedDepth() {
            return DEPTH + skyLayers(WorldSkyVisibility.MAX_INTS, width, height);
        }
    }

    private static final AtlasShape DEFAULT_ATLAS = new AtlasShape(WIDTH, HEIGHT);
    private static final AtlasShape WIDE_ATLAS = new AtlasShape(256, 256);

    static AtlasShape atlasShape(int maxDepth) {
        return DEFAULT_ATLAS.reservedDepth() <= maxDepth ? DEFAULT_ATLAS : WIDE_ATLAS;
    }

    /** Keep both generations borrowed until all allocations are complete. */
    void warmDefaults() {
        var borrowed = new ArrayList<Integer>();
        var borrowedBuffers = new ArrayList<Integer>();
        AtlasShape atlas = atlasShape(glGetInteger(GL_MAX_3D_TEXTURE_SIZE));
        for (int generation = 0; generation < GENERATIONS; generation++) {
            int sky = bindVolume("sky", borrowed);
            texture3D(sky, 0, GL_R32I, atlas.width, atlas.height, atlas.reservedDepth(), GL_RED_INTEGER, true);
            int irradiance = bindVolume("irradiance", borrowed);
            texture3D(irradiance, 0, GL_RGBA8, WIDTH, HEIGHT, DEPTH, GL_RGBA, false);
            warmFineLighting(borrowed, borrowedBuffers);
            warmRadiance(bindVolume("radiance", borrowed));
            int distance = bindVolume("distance", borrowed);
            texture3D(distance, 0, GL_R16F, WIDTH, HEIGHT, DEPTH, GL_RED, false);
            warmProbes(borrowed);
        }
        for (int id : borrowed) releaseTexture(id);
        for (int id : borrowedBuffers) releaseBuffer(id);
        glBindBuffer(GL_TEXTURE_BUFFER, 0);
        glActiveTexture(GL_TEXTURE0);
    }

    private int bindVolume(String role, List<Integer> borrowed) {
        int id = texture(role);
        borrowed.add(id);
        glBindTexture(GL_TEXTURE_3D, id);
        return id;
    }

    private void warmFineLighting(List<Integer> borrowed, List<Integer> borrowedBuffers) {
        int fine = texture("fine");
        borrowed.add(fine);
        int buffer = buffer();
        borrowedBuffers.add(buffer);
        glBindBuffer(GL_TEXTURE_BUFFER, buffer);
        int entries = FINE_NODE_CAPACITY + WIDTH * HEIGHT * DEPTH;
        bufferData(buffer, (long) Integer.BYTES * Math.min(entries, glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE)));
        glBindTexture(GL_TEXTURE_BUFFER, fine);
        glTexBuffer(GL_TEXTURE_BUFFER, GL_R32I, buffer);
    }

    private void warmRadiance(int id) {
        int width = WIDTH, height = HEIGHT, depth = DEPTH;
        for (int level = 0; ; level++) {
            texture3D(id, level, GL_RGBA16F, width, height, depth, GL_RGBA, false);
            if (width == 1 && height == 1 && depth == 1) return;
            width = Math.max(1, width / 2);
            height = Math.max(1, height / 2);
            depth = Math.max(1, depth / 2);
        }
    }

    private void warmProbes(List<Integer> borrowed) {
        for (int cascade = 0; cascade < 3; cascade++) {
            int spacing = 8 << cascade;
            int angles = 16 << (2 * cascade);
            int width = (WIDTH + spacing - 1) / spacing;
            int height = (HEIGHT + spacing - 1) / spacing;
            int depth = (DEPTH + spacing - 1) / spacing;
            int probe = bindVolume("probe" + cascade, borrowed);
            texture3D(probe, 0, GL_RGBA16F, width, height, depth * angles, GL_RGBA, false);
        }
    }


    long retainedBytes() {
        long bytes = (long) PIXEL_SLOTS * PIXEL_UNIT_BYTES;
        for (Texture texture : textures.values())
            for (Shape level : texture.levels.values()) bytes += level.bytes();
        for (Buffer buffer : buffers.values()) bytes += buffer.capacity;
        return bytes;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        deletePixelBuffers();
        deletePooledStores();
        MemoryUtil.memFree(integers);
        MemoryUtil.memFree(pixels);
    }

    private void deletePixelBuffers() {
        for (int slot = 0; slot < PIXEL_SLOTS; slot++) {
            if (pixelFences[slot] != 0) glDeleteSync(pixelFences[slot]);
            if (pixelBuffers[slot] != 0) glDeleteBuffers(pixelBuffers[slot]);
            pixelFences[slot] = 0;
            pixelBuffers[slot] = 0;
        }
    }

    private void deletePooledStores() {
        for (Texture texture : textures.values()) {
            if (texture.fence != 0) glDeleteSync(texture.fence);
            glDeleteTextures(texture.id);
        }
        for (Buffer buffer : buffers.values()) {
            if (buffer.fence != 0) glDeleteSync(buffer.fence);
            glDeleteBuffers(buffer.id);
        }
        textures.clear();
        buffers.clear();
    }
}
