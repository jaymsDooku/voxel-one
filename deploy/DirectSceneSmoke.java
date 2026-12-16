package dev.jayms.render;

import java.util.Arrays;
import java.util.List;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Compare deterministic draws in one GL context. Only this test reads pixels synchronously. */
public final class DirectSceneSmoke {
    private static final int W = 83, H = 59;
    private static final Matrix4f PROJECTION = new Matrix4f().perspective(1, 1.5f, .1f, 128);
    private static final Vector3f SUN = new Vector3f(.3f,.8f,.2f).normalize();
    private static int program, vao, pairs;
    private static long values;

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        require(glfwInit(), "GLFW");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, Boolean.getBoolean("voxel.gl33") ? 3 : 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long window = glfwCreateWindow(320, 240, "Scene targets", 0, 0);
        require(window != 0, "window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            vao = glGenVertexArrays();
            program = glCreateProgram();
            shader(GL_VERTEX_SHADER, """
                    #version 330 core
                    void main() {
                        vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                        gl_Position = vec4(p*2.-1.,0.,1.);
                    }
                    """);
            shader(GL_FRAGMENT_SHADER, """
                    #version 330 core
                    uniform sampler2D opaque, depth;
                    uniform int mode;
                    out vec4 color;
                    void main() {
                        ivec2 p = ivec2(gl_FragCoord.xy);
                        if (mode == 0) {
                            color = vec4((p.x%13-2)*.125, (p.y%7)*.75, 2.125, .375);
                            gl_FragDepth = p.x%3 == 0 ? .375 : .875;
                        } else {
                            if (p.y%3 == 0) discard;
                            color = vec4(.25,.5,.625,1.);
                            if (mode == 2)
                                color += texelFetch(opaque,p,0)*texelFetch(depth,p,0).r;
                            gl_FragDepth = .5;
                        }
                    }
                    """);
            glLinkProgram(program);
            require(glGetProgrami(program,GL_LINK_STATUS)!=0,glGetProgramInfoLog(program));
            int max = glGetInteger(GL_MAX_SAMPLES);
            for (int samples : new int[]{1,2,4}) if (samples<=max) exercise(samples);
            glUseProgram(0);
            glDeleteProgram(program);
            glDeleteVertexArrays(vao);
            require(glGetError()==GL_NO_ERROR, "cleanup");
            System.out.println("PASS exact RGBA16F/D24, temporal history and final pixels pairs="+pairs
                    +" values="+values+" renderer="+glGetString(GL_RENDERER)+" GL="+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void shader(int type, String source) {
        int id = glCreateShader(type);
        glShaderSource(id,source);
        glCompileShader(id);
        require(glGetShaderi(id,GL_COMPILE_STATUS)!=0,glGetShaderInfoLog(id));
        glAttachShader(program,id);
        glDeleteShader(id);
    }

    private static void exercise(int samples) throws Exception {
        var settings = new RenderSettings();
        settings.autoExposure = settings.bloom = settings.taa = false;
        try (var base = new TemporalPost(settings); var trial = new TemporalPost(settings);
             var particles = new GpuParticles()) {
            for (int width : new int[]{W, 61}) {
                TextureTarget resolved, scratch = null;
                try (var a = new SceneTargets(width,H,samples,false);
                     var b = new SceneTargets(width,H,samples,true)) {
                    resolved = b.resolved;
                    require(!a.direct && b.direct==(samples==1),"selection");
                    checkStorage(a);
                    checkStorage(b);
                    base.reset();
                    trial.reset();
                    for (int mode : new int[]{0,1,2,2,1,0}) {
                        settings.taa = mode!=0;
                        var left = read(a,base,particles,mode);
                        var right = read(b,trial,particles,mode);
                        for (int i=0; i<left.length; i++) compare(left[i],right[i],"target "+i);
                        pairs++;
                        require(base.historyFrames()==trial.historyFrames(),"history advance");
                        require(glGetError()==GL_NO_ERROR,"frame GL error");
                    }
                    if (b.direct) {
                        scratch = (TextureTarget)field(b,"water");
                        require(scratch!=null && b.estimatedBytes()==24L*width*H,"retained snapshot");
                    }
                    System.out.printf("samples=%d direct=%b width=%d legacy_bytes=%d retained_bytes=%d%n",
                            samples,b.direct,width,a.estimatedBytes(),b.estimatedBytes());
                }
                deleted(resolved);
                if (scratch!=null) deleted(scratch);
            }
        }
    }

    private static void checkStorage(SceneTargets target) {
        target.bind();
        int type = target.direct ? GL_TEXTURE : GL_RENDERBUFFER;
        for (int attachment : new int[]{GL_COLOR_ATTACHMENT0, GL_DEPTH_ATTACHMENT}) {
            int actual = glGetFramebufferAttachmentParameteri(GL_FRAMEBUFFER,attachment,
                    GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
            require(actual==type,"attachment type");
            if (target.direct) {
                int id = glGetFramebufferAttachmentParameteri(GL_FRAMEBUFFER,attachment,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
                require(id==(attachment==GL_DEPTH_ATTACHMENT ? target.resolved.depth : target.resolved.color),
                        "sampleable attachment");
            }
        }
        int stored = target.direct ? 0 : Math.max(1, glGetInteger(GL_SAMPLES));
        require(target.estimatedBytes()==12L*target.width*target.height*(stored+1),"storage");
    }

    private static Object field(Object object, String name) throws Exception {
        var f = object.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(object);
    }

    private static void deleted(TextureTarget t) {
        require(!glIsFramebuffer(t.framebuffer) && !glIsTexture(t.color) && !glIsTexture(t.depth),"leak");
    }

    private static void compare(float[] a, float[] b, String label) {
        int mismatch = Arrays.mismatch(a,b);
        require(mismatch<0,label+" mismatch at "+mismatch);
        for (float v : a) require(Float.isFinite(v),"invalid "+label);
        values+=a.length;
    }

    private static void draw(int mode, TextureTarget inputs) {
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program,"mode"),mode);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D,inputs==null ? 0 : inputs.depth);
        glUniform1i(glGetUniformLocation(program,"depth"),1);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D,inputs==null ? 0 : inputs.color);
        glUniform1i(glGetUniformLocation(program,"opaque"),0);
        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES,0,3);
    }

    private static float[] pixels(int w, int format) {
        var data = new float[w*H*(format==GL_RGBA ? 4 : 1)];
        glReadPixels(0,0,w,H,format,GL_FLOAT,data);
        return data;
    }

    private static float[][] read(SceneTargets scene, TemporalPost post, GpuParticles particles, int mode)
            throws Exception {
        int w = scene.width;
        post.begin(PROJECTION,new Matrix4f(),new Vector3f(),w,H,W,H);
        require(post.historyBytes()==24L*W*H,"scaled history storage");
        scene.bind();
        glEnable(GL_DEPTH_TEST);
        glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
        draw(0,null);
        TextureTarget snapshot = null;
        float[] frozenColor = null, frozenDepth = null;
        if (mode==2) {
            // Simulate the reflection pass leaving a different framebuffer and viewport.
            glBindFramebuffer(GL_FRAMEBUFFER,0);
            glViewport(0,0,11,13);
            glActiveTexture(GL_TEXTURE5);
            glBindTexture(GL_TEXTURE_2D,scene.resolved.color);
            snapshot = scene.snapshotForWater();
            require(glGetInteger(GL_ACTIVE_TEXTURE)==GL_TEXTURE5
                    && glGetInteger(GL_TEXTURE_BINDING_2D)==scene.resolved.color,"snapshot binding");
            glBindTexture(GL_TEXTURE_2D,0);
            glBindFramebuffer(GL_READ_FRAMEBUFFER,snapshot.framebuffer);
            frozenColor = pixels(w,GL_RGBA);
            frozenDepth = pixels(w,GL_DEPTH_COMPONENT);
            require(frozenColor[2]==2.125f && frozenDepth[1]>.8f,"opaque inputs");
        }
        scene.bind();
        if (snapshot!=null) require(snapshot.framebuffer!=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING),"feedback");
        if (mode!=0) draw(mode,snapshot);
        if (snapshot!=null) {
            glBindFramebuffer(GL_READ_FRAMEBUFFER,snapshot.framebuffer);
            compare(frozenColor,pixels(w,GL_RGBA),"frozen color");
            compare(frozenDepth,pixels(w,GL_DEPTH_COMPONENT),"frozen depth");
            scene.bind();
        }
        // Force the production particle simulation to take its deterministic capped step.
        particles.emitters(List.of(new ClusteredLights.Light(new Vector3f(0,0,-.8f),new Vector3f(9,1,2),1)));
        var time = GpuParticles.class.getDeclaredField("time");
        time.setAccessible(true);
        time.setLong(particles,System.nanoTime()-1_000_000_000L);
        particles.render(new Matrix4f(),H);
        require(scene.finishScene()!=scene.direct,"finish blit");
        glBindFramebuffer(GL_READ_FRAMEBUFFER,scene.resolved.framebuffer);
        float[] color = pixels(w,GL_RGBA), depth = pixels(w,GL_DEPTH_COMPONENT);
        require(color[4*(w*(H/2+1)+w/2)]>2,"particle contribution");
        require(Math.abs(depth[w+1]-(mode==0?.875:.5))<1e-6,"water depth");
        post.finish(scene.resolved.color,scene.resolved.depth,SUN,1,.5f);
        float[] screen = pixels(W,GL_RGBA);
        var history = (TextureTarget)field(post,"history");
        glBindFramebuffer(GL_READ_FRAMEBUFFER,history.framebuffer);
        glReadBuffer(GL_COLOR_ATTACHMENT0);
        float[] hdr = pixels(W,GL_RGBA);
        glReadBuffer(GL_COLOR_ATTACHMENT1);
        float[] historyDepth = pixels(W,GL_RED);
        glBindFramebuffer(GL_READ_FRAMEBUFFER,0);
        return new float[][]{color,depth,hdr,historyDepth,screen};
    }
}
