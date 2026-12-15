package dev.jayms.render;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Locale;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Paired full/simple post passes in one GL context. Synchronous checks stay outside the game. */
public final class SimplePostSmoke {
    private static final int W=83,H=59;
    private static final Vector3f SUN=new Vector3f(.3f,.8f,.2f).normalize(),EYE=new Vector3f();
    private static final Matrix4f VIEW=new Matrix4f(),PROJECTION=new Matrix4f().perspective(1,1.5f,.1f,128);
    private static final Field HISTORY=field("history"),CLOCK=field("lastTime");

    private static Field field(String name) {
        try {
            var f=TemporalPost.class.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,Boolean.getBoolean("voxel.gl33")?3:4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(640,360,"Post comparison",0,0);
        check(window!=0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            var s=new RenderSettings();
            s.ao=s.contactShadows=s.reflections=s.screenGi=s.taa=s.bloom=s.autoExposure=false;
            try (var full=create(s,false); var fast=create(s,true); var scene=scene(W,H)) {
                check(field("simple").get(full)==null,"Default compiled the optional shader");
                exercise(s,full,fast,scene);
                System.out.println("PASS exact history RGBA16F/R32F and final pixels frames="+fast.historyFrames()
                        +" renderer="+glGetString(GL_RENDERER)+" GL="+glGetString(GL_VERSION));
                if (!Boolean.getBoolean("skipTiming")) benchmark(full,fast);
            }
            check(glGetError()==GL_NO_ERROR,"GL error");
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static TemporalPost create(RenderSettings settings,boolean enabled) {
        if (enabled) System.setProperty("voxel.simplePost","true");
        else System.clearProperty("voxel.simplePost");
        var post=new TemporalPost(settings);
        post.atmosphereComposed=true;
        return post;
    }

    private static TextureTarget scene(int w,int h) {
        var target=TextureTarget.resolved(w,h);
        float[] color=new float[w*h*4],depth=new float[w*h];
        for (int i=0;i<w*h;i++) {
            color[i*4]=(i%11-3)*.25f;
            color[i*4+1]=i%17==0?12:.125f;
            color[i*4+2]=(i%7)*.125f;
            color[i*4+3]=.25f;
            depth[i]=i%w<w/2?.35f:i%3==0?.9f:1;
        }
        glBindTexture(GL_TEXTURE_2D,target.color);
        glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,h,GL_RGBA,GL_FLOAT,color);
        glBindTexture(GL_TEXTURE_2D,target.depth);
        glTexSubImage2D(GL_TEXTURE_2D,0,0,0,w,h,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
        return target;
    }

    private static void exercise(RenderSettings s,TemporalPost full,TemporalPost fast,TextureTarget scene)
            throws Exception {
        compare(full,fast,scene,W,H,true);
        int w=127,h=93;
        compare(full,fast,scene,w,h,true);
        for (String option:new String[]{"ao","contactShadows","reflections","screenGi"}) {
            Field effect=RenderSettings.class.getField(option);
            effect.setBoolean(s,true);
            compare(full,fast,scene,w,h,false);
            effect.setBoolean(s,false);
            compare(full,fast,scene,w,h,true);
        }
        full.atmosphereComposed=fast.atmosphereComposed=false;
        compare(full,fast,scene,w,h,false);
        s.volumetrics=false;
        compare(full,fast,scene,w,h,true);
        full.atmosphereComposed=fast.atmosphereComposed=true;
        var decal=new Decal(new Vector3f(),new Vector3f(0,0,1),1,1,new Vector3f(1,0,0),.5f);
        full.addDecal(decal);
        fast.addDecal(decal);
        compare(full,fast,scene,w,h,false);
        full.clearDecals();
        fast.clearDecals();
        compare(full,fast,scene,w,h,true);
        s.taa=true;
        compare(full,fast,scene,w,h,false);
        full.reset();
        fast.reset();
        compare(full,fast,scene,w,h,true);
        compare(full,fast,scene,w,h,false);
        compare(full,fast,scene,W,H,true);
        compare(full,fast,scene,W,H,false);
        s.taa=false;
        s.bloom=s.autoExposure=true;
        for (int i=0;i<6;i++) compare(full,fast,scene,W,H,true);
        check(fast.exposure()!=1,"Exposure did not adapt");
        s.bloom=s.autoExposure=false;
    }

    private static void compare(TemporalPost full,TemporalPost fast,TextureTarget scene,int w,int h,
                                boolean expected) throws Exception {
        var baseline=read(full,scene,w,h);
        var actual=read(fast,scene,w,h);
        int frame=fast.historyFrames();
        check(!full.simplePost() && fast.simplePost()==expected,"Selection frame "+frame);
        check(full.historyFrames()==frame && full.exposure()==fast.exposure(),"History/exposure frame "+frame);
        for (int i=0;i<actual.length;i++) {
            int mismatch=Arrays.mismatch(baseline[i],actual[i]);
            check(mismatch<0,"Frame "+frame+" target "+i+" mismatch at "+mismatch);
        }
        if (frame==1) check(actual[0][0]==0 && actual[0][1]>11.9f && actual[0][3]==1
                && actual[1][0]<.5f && actual[1][w-1]==1,"Expected clamp, HDR, alpha and depth edges");
        check(glGetError()==GL_NO_ERROR,"GL error frame "+frame);
    }

    private static float[][] read(TemporalPost post,TextureTarget scene,int w,int h) throws Exception {
        // Give both exposure controllers the same 1/60 second update interval.
        CLOCK.setLong(post,0);
        post.begin(PROJECTION,VIEW,EYE,W,H,w,h);
        post.finish(scene.color,scene.depth,SUN,1,.5f);
        var color=new float[4*w*h];
        var depth=new float[w*h];
        var screen=new float[color.length];
        glReadPixels(0,0,w,h,GL_RGBA,GL_FLOAT,screen);
        glBindFramebuffer(GL_READ_FRAMEBUFFER,((TextureTarget)HISTORY.get(post)).framebuffer);
        glReadBuffer(GL_COLOR_ATTACHMENT0);
        glReadPixels(0,0,w,h,GL_RGBA,GL_FLOAT,color);
        glReadBuffer(GL_COLOR_ATTACHMENT1);
        glReadPixels(0,0,w,h,GL_RED,GL_FLOAT,depth);
        glBindFramebuffer(GL_READ_FRAMEBUFFER,0);
        return new float[][]{color,depth,screen};
    }

    private static void benchmark(TemporalPost full,TemporalPost fast) {
        final int runs=16,batch=4,w=640,h=360;
        double[][] timings=new double[2][runs];
        try (var input=scene(w,h)) {
            for (int i=-4;i<runs;i++) for (int step=0;step<2;step++) {
                int path=(i+step)&1;
                var post=path==0?full:fast;
                glFinish();
                long start=System.nanoTime();
                for (int j=0;j<batch;j++) {
                    post.begin(PROJECTION,VIEW,EYE,w,h,w,h);
                    post.finish(input.color,input.depth,SUN,1,.5f);
                }
                glFinish();
                double ms=(System.nanoTime()-start)/(batch*1e6);
                if (i>=0) timings[path][i]=ms;
                check(post.simplePost()==(path==1),"Timing path");
            }
        }
        for (int i=0;i<2;i++) {
            Arrays.sort(timings[i]);
            System.out.printf(Locale.ROOT,"%s 640x360 isolated post wall ms/frame, 16 alternating batches of 4, p50 %.4f p95 %.4f%n",
                    i==0?"full":"simple",timings[i][7],timings[i][15]);
        }
    }
}
