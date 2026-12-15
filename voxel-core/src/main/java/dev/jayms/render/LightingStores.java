package dev.jayms.render;

import java.nio.*;
import java.util.*;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.opengl.GL33.*;

/** Context-owned stores. Two generations per role suffice for active and pending lighting.
 * Released stores and scratch memory are reused; sky depth/buffer capacity grow geometrically.
 */
final class LightingStores implements AutoCloseable {
    private record Shape(int internal,int width,int height,int depth) {}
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

    private static final String[] VOLUME_ROLES={"sky","irradiance","fine","radiance","distance","probe0","probe1","probe2"},SKY_ROLES={"sky"};
    private final Map<Integer,Texture> textures=new HashMap<>();
    private final Map<Integer,Buffer> buffers=new HashMap<>();
    final IntBuffer integers=MemoryUtil.memAllocInt(512*1024);
    final ByteBuffer pixels=MemoryUtil.memAlloc(2*1024*1024);
    long allocations,allocationNanos;
    private boolean closed;
    final boolean directPixels;
    long directCopies,mappedCopies;int largestPixelCopy;
    static final int PIXEL_UNIT_BYTES=256*1024,PIXEL_SLOTS=64;
    final int[] pixelBuffers=new int[PIXEL_SLOTS];
    private final long[] pixelFences=new long[PIXEL_SLOTS];
    private final ByteBuffer[] pixelMappings=new ByteBuffer[PIXEL_SLOTS];
    private int pixelCursor;private boolean pixelFlush;
    LightingStores(){this(softwareRenderer());}
    private static boolean softwareRenderer(){String renderer=glGetString(GL_RENDERER);return renderer!=null&&(renderer.toLowerCase(java.util.Locale.ROOT).contains("llvmpipe")||renderer.toLowerCase(java.util.Locale.ROOT).contains("softpipe"));}
    LightingStores(boolean directPixels){
        this.directPixels=directPixels;
        int prior=glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        try{for(int i=0;i<PIXEL_SLOTS;i++){
            pixelBuffers[i]=glGenBuffers();if(pixelBuffers[i]==0)throw new IllegalStateException("Pixel staging buffer unavailable");
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER,pixelBuffers[i]);long start=System.nanoTime();glBufferData(GL_PIXEL_UNPACK_BUFFER,PIXEL_UNIT_BYTES,GL_STREAM_DRAW);allocationNanos+=System.nanoTime()-start;allocations++;
        }}catch(RuntimeException failure){close();throw failure;}finally{glBindBuffer(GL_PIXEL_UNPACK_BUFFER,prior);}
    }
    /** Return false without waiting if every staging slot still has a copy in flight. */
    boolean pixels3D(
            int level, int x, int y, int z, int w, int h, int d,
            int format, int type, java.nio.Buffer data, int bytes) {
        int trace = dev.jayms.OwnerTrace.begin("gl.pixels3D");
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
            dev.jayms.OwnerTrace.end(trace, bytes);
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
        pixelFlush = true;
    }

    void flushPixels(){
        int trace=dev.jayms.OwnerTrace.begin("gl.flush");try{if(pixelFlush){glFlush();pixelFlush=false;}
        }finally{dev.jayms.OwnerTrace.end(trace,0);}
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

    void texture3D(int id,int level,int internal,int w,int h,int d,int format,boolean growDepth){
        var texture=textures.get(id);var old=texture.levels.get(level);
        if(old!=null&&old.internal==internal&&old.width==w&&old.height==h&&(growDepth?old.depth>=d:old.depth==d))return;
        int capacity=d;
        if(growDepth){int limit=glGetInteger(GL_MAX_3D_TEXTURE_SIZE);capacity=Math.min(limit,Integer.highestOneBit(Math.max(1,d-1))<<1);capacity=Math.max(d,capacity);}
        long start=System.nanoTime();glTexImage3D(GL_TEXTURE_3D,level,internal,w,h,capacity,0,format,internal==GL_R32I?GL_INT:GL_FLOAT,(FloatBuffer)null);
        allocationNanos+=System.nanoTime()-start;allocations++;
        texture.levels.put(level,new Shape(internal,w,h,capacity));
    }
    void bufferData(int id,long bytes){
        var b=buffers.get(id);if(b.capacity>=bytes)return;
        long capacity=Math.max(65536,Long.highestOneBit(Math.max(1,bytes-1))<<1);
        long start=System.nanoTime();glBufferData(GL_TEXTURE_BUFFER,capacity,GL_DYNAMIC_DRAW);allocationNanos+=System.nanoTime()-start;allocations++;b.capacity=capacity;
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

    /** Explicit startup preparation: no full store allocations for normal terrain arrivals. */
    void warmDefaults(){
        var borrowed=new ArrayList<Integer>();var borrowedBuffers=new ArrayList<Integer>();
        for(int generation=0;generation<GENERATIONS;generation++){
            int atlas=texture("sky");borrowed.add(atlas);glBindTexture(GL_TEXTURE_3D,atlas);
            int aw=96,ah=128;if(96+(WorldSkyVisibility.MAX_INTS+aw*ah-1)/(aw*ah)>glGetInteger(GL_MAX_3D_TEXTURE_SIZE)){aw=ah=256;}texture3D(atlas,0,GL_R32I,aw,ah,96+(WorldSkyVisibility.MAX_INTS+aw*ah-1)/(aw*ah),GL_RED_INTEGER,true);
            int irradiance=texture("irradiance");borrowed.add(irradiance);glBindTexture(GL_TEXTURE_3D,irradiance);texture3D(irradiance,0,GL_RGBA8,96,128,96,GL_RGBA,false);
            int fine=texture("fine");borrowed.add(fine);int buffer=buffer();borrowedBuffers.add(buffer);glBindBuffer(GL_TEXTURE_BUFFER,buffer);bufferData(buffer,4L*Math.min(1_048_576+96*128*96,glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE)));glBindTexture(GL_TEXTURE_BUFFER,fine);glTexBuffer(GL_TEXTURE_BUFFER,GL_R32I,buffer);
            int radiance=texture("radiance");borrowed.add(radiance);glBindTexture(GL_TEXTURE_3D,radiance);
            int w=96,h=128,l=96,level=0;while(true){texture3D(radiance,level++,GL_RGBA16F,w,h,l,GL_RGBA,false);if(w==1&&h==1&&l==1)break;w=Math.max(1,w/2);h=Math.max(1,h/2);l=Math.max(1,l/2);}
            int distance=texture("distance");borrowed.add(distance);glBindTexture(GL_TEXTURE_3D,distance);texture3D(distance,0,GL_R16F,96,128,96,GL_RED,false);
            for(int i=0;i<3;i++){int spacing=8<<i,angles=16<<(2*i);int probe=texture("probe"+i);borrowed.add(probe);glBindTexture(GL_TEXTURE_3D,probe);texture3D(probe,0,GL_RGBA16F,(96+spacing-1)/spacing,(128+spacing-1)/spacing,((96+spacing-1)/spacing)*angles,GL_RGBA,false);}
        }
        for(int id:borrowed)releaseTexture(id);for(int id:borrowedBuffers)releaseBuffer(id);
        glBindBuffer(GL_TEXTURE_BUFFER,0);glActiveTexture(GL_TEXTURE0);
    }
    long retainedBytes(){long bytes=(long)PIXEL_SLOTS*PIXEL_UNIT_BYTES;for(var t:textures.values())for(var s:t.levels.values()){int stride=s.internal==GL_RGBA16F?8:s.internal==GL_R16F?2:4;bytes+=(long)s.width*s.height*s.depth*stride;}for(var b:buffers.values())bytes+=b.capacity;return bytes;}
    @Override public void close(){if(closed)return;closed=true;for(int i=0;i<PIXEL_SLOTS;i++){if(pixelFences[i]!=0){glDeleteSync(pixelFences[i]);pixelFences[i]=0;}if(pixelBuffers[i]!=0){glDeleteBuffers(pixelBuffers[i]);pixelBuffers[i]=0;}}for(var t:textures.values()){if(t.fence!=0)glDeleteSync(t.fence);glDeleteTextures(t.id);}for(var b:buffers.values()){if(b.fence!=0)glDeleteSync(b.fence);glDeleteBuffers(b.id);}textures.clear();buffers.clear();MemoryUtil.memFree(integers);MemoryUtil.memFree(pixels);}
}
