package dev.jayms.render;

import dev.jayms.*;
import java.nio.ByteBuffer;
import java.util.*;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL43.*;

/** Experimental current-frame visibility for large opaque detail meshes. Single render owner. */
final class VisibilityPass implements AutoCloseable {
    private static final int COMMAND_BYTES = 20, MAX_PAGES = 16;
    private static final int SMALL = 2048, MAX_OCCLUDERS = 64, MAX_TESTS = 32;
    private final VisibilityPolicy policy;
    private final int[] counts = new int[MAX_PAGES];
    private ShaderProgram compute;
    private int commands, fbo, depth, width, height;
    private boolean active, failed;
    private int tested;

    VisibilityPass() {
        policy = new VisibilityPolicy(System.getProperty("voxel.visibility","off"),
                GL.getCapabilities().OpenGL43, Boolean.getBoolean("voxel.gl33"));
    }

    boolean available() { return policy.available() && !failed; }
    int tested() { return tested; }
    long allocatedBytes() { return 4L*width*height + (commands==0 ? 0 : MAX_PAGES*COMMAND_BYTES); }

    static boolean occluder(Chunk chunk) {
        return chunk.opaqueDetail() && chunk.installedQuads() <= SMALL;
    }

    private static boolean candidate(Chunk chunk) {
        return chunk.opaqueDetail() && chunk.installedQuads() > SMALL && chunk.meshPages().size() <= MAX_PAGES;
    }

    private static boolean compatible(int w, int h, int samples) {
        if (samples > 1 || w<=0 || h<=0 || (long)w*h>4_000_000L) return false;
        if (glGetInteger(GL_SAMPLE_BUFFERS)!=0 || !glIsEnabled(GL_DEPTH_TEST) || !glGetBoolean(GL_DEPTH_WRITEMASK)
                || glIsEnabled(GL_SCISSOR_TEST) || glIsEnabled(GL_BLEND) || glIsEnabled(GL_STENCIL_TEST)
                || glIsEnabled(GL_POLYGON_OFFSET_FILL) || glIsEnabled(GL_CLIP_DISTANCE0)
                || glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING)!=0
                || glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,0)!=0) return false;
        int func=glGetInteger(GL_DEPTH_FUNC);
        if (func!=GL_LESS && func!=GL_LEQUAL) return false;
        if ((GL.getCapabilities().OpenGL45 || GL.getCapabilities().GL_ARB_clip_control)
                && (glGetInteger(org.lwjgl.opengl.GL45.GL_CLIP_ORIGIN)!=GL_LOWER_LEFT
                || glGetInteger(org.lwjgl.opengl.GL45.GL_CLIP_DEPTH_MODE)!=org.lwjgl.opengl.GL45.GL_NEGATIVE_ONE_TO_ONE))
            return false;
        int[] viewport=new int[4];
        float[] range=new float[2];
        glGetIntegerv(GL_VIEWPORT,viewport);
        glGetFloatv(GL_DEPTH_RANGE,range);
        return viewport[0]==0 && viewport[1]==0 && viewport[2]==w && viewport[3]==h
                && range[0]==0 && range[1]==1;
    }

    // Only the draw owner calls prepare, draw and end, in one uninterrupted camera pass.
    // The list is already filtered by the main frustum and detail mask.
    void prepare(List<Chunk> visible, ShaderProgram voxel, int w, int h, int samples,
                 Matrix4f projection, Matrix4f view, float jitterX, float jitterY, Vector3f eye) {
        active=false;
        tested=0;
        if (!available()) return;
        long quads=0;
        int pages=0;
        var small=new ArrayList<Chunk>();
        for (var chunk : visible) {
            if (occluder(chunk)) small.add(chunk);
            if (candidate(chunk)) {
                quads+=chunk.installedQuads();
                pages+=chunk.meshPages().size();
            }
        }
        if (!policy.select(compatible(w,h,samples),quads,pages) || pages==0 || small.isEmpty()) return;
        small.sort(Comparator.comparingDouble(c -> {
            var p=c.position();
            return eye.distanceSquared(p.chunkX()*16+8,p.chunkY()*16+8,p.chunkZ()*16+8);
        }));
        int priorDraw=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING),priorRead=glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int priorArray=glGetInteger(GL_VERTEX_ARRAY_BINDING),priorTexture=glGetInteger(GL_TEXTURE_BINDING_2D);
        int priorIndirect=glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING),priorProgram=glGetInteger(GL_CURRENT_PROGRAM);
        int model=-1;
        float[] priorModel=new float[16];
        try {
            allocate(w,h);
            compute.bind();
            compute.setMatrix4("uProjection",projection);
            compute.setMatrix4("uView",view);
            compute.setVector3("uJitter",jitterX,jitterY,0);
            compute.setInt("uDepth",0);
            glBindTexture(GL_TEXTURE_2D,priorTexture);
            glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            glClearBufferfv(GL_DEPTH,0,new float[]{1});
            // Same program, vertex transform, jitter and raster state as colour.
            // Never sample the scene target or the previous frame.
            voxel.bind();
            int program=glGetInteger(GL_CURRENT_PROGRAM);
            model=glGetUniformLocation(program,"uModel");
            if (model<0) throw new IllegalStateException("Missing chunk transform");
            glGetUniformfv(program,model,priorModel);
            for (int i=0; i<Math.min(MAX_OCCLUDERS,small.size()); i++) {
                var chunk=small.get(i);
                var p=chunk.position();
                voxel.setMatrix4("uModel",new Matrix4f().translation(p.chunkX()*16,p.chunkY()*16,p.chunkZ()*16));
                for (var mesh : chunk.meshPages()) mesh.render();
            }
            if (glGetError()!=GL_NO_ERROR) throw new IllegalStateException("Depth prepass failed");
            active=true;
        } catch (RuntimeException failure) {
            disable(failure);
        } finally {
            if (model>=0) glUniformMatrix4fv(model,false,priorModel);
            glBindTexture(GL_TEXTURE_2D,priorTexture);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER,priorDraw);
            glBindFramebuffer(GL_READ_FRAMEBUFFER,priorRead);
            glBindVertexArray(priorArray);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,priorIndirect);
            glUseProgram(priorProgram);
        }
    }

    private void allocate(int w,int h) {
        if (compute==null) {
            compute=ShaderProgram.compute("shaders/visibility.comp");
            commands=glGenBuffers();
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,commands);
            glBufferData(GL_DRAW_INDIRECT_BUFFER,MAX_PAGES*COMMAND_BYTES,GL_DYNAMIC_DRAW);
            fbo=glGenFramebuffers();
            depth=glGenTextures();
            if (fbo==0 || depth==0 || commands==0) throw new IllegalStateException("Missing GL resource");
        }
        if (w==width && h==height) return;
        glBindTexture(GL_TEXTURE_2D,depth);
        glTexImage2D(GL_TEXTURE_2D,0,GL_DEPTH_COMPONENT24,w,h,0,GL_DEPTH_COMPONENT,GL_UNSIGNED_INT,(ByteBuffer)null);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glDrawBuffer(GL_NONE);
        glReadBuffer(GL_NONE);
        glFramebufferTexture2D(GL_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_TEXTURE_2D,depth,0);
        TextureTarget.checkComplete("visibility");
        width=w;
        height=h;
    }

    /** False always asks the caller to issue its original draws. */
    boolean draw(Chunk chunk) {
        if (!active || tested>=MAX_TESTS || !candidate(chunk)) return false;
        int program=glGetInteger(GL_CURRENT_PROGRAM),textureUnit=glGetInteger(GL_ACTIVE_TEXTURE);
        int array=glGetInteger(GL_VERTEX_ARRAY_BINDING),indirect=glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING);
        int storage=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        glActiveTexture(GL_TEXTURE0);
        int texture=glGetInteger(GL_TEXTURE_BINDING_2D),sampler=glGetInteger(GL_SAMPLER_BINDING);
        try {
            glBindTexture(GL_TEXTURE_2D,depth);
            glBindSampler(0,0);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,commands);
            compute.bind();
            var p=chunk.position();
            compute.setVector3("uMin",p.chunkX()*16,p.chunkY()*16,p.chunkZ()*16);
            var meshes=chunk.meshPages();
            for (int i=0;i<meshes.size();i++) counts[i]=meshes.get(i).indexCount();
            compute.setInts("uCounts[0]",counts);
            compute.setInt("uPages",meshes.size());
            glDispatchCompute(1,1,1);
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
            if (glGetError()!=GL_NO_ERROR) throw new IllegalStateException("Visibility dispatch failed");
        } catch (RuntimeException failure) {
            disable(failure);
            return false;
        } finally {
            glUseProgram(program);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,0);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER,storage);
            glBindTexture(GL_TEXTURE_2D,texture);
            glBindSampler(0,sampler);
            glActiveTexture(textureUnit);
        }
        tested++;
        try {
            int page=0;
            for (var mesh : chunk.meshPages()) mesh.renderIndirect(commands,(long)COMMAND_BYTES*page++);
        } finally {
            glBindVertexArray(array);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,indirect);
        }
        return true;
    }

    void end() { active=false; }

    private void disable(RuntimeException failure) {
        failed=true;
        close();
        System.err.println("GPU visibility disabled: "+failure.getMessage());
    }

    @Override public void close() {
        active=false;
        if (compute!=null) compute.close();
        if (commands!=0) glDeleteBuffers(commands);
        if (depth!=0) glDeleteTextures(depth);
        if (fbo!=0) glDeleteFramebuffers(fbo);
        compute=null;
        width=height=depth=fbo=commands=0;
    }
}
