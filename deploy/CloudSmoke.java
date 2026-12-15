import dev.jayms.ShaderProgram;
import dev.jayms.render.PlanetAtmosphere;
import java.util.Arrays;
import java.util.Locale;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Compare production sky programs on the same HDR/D24 target. All instrumentation is test only. */
public final class CloudSmoke {
    private static final boolean STRESS=Boolean.getBoolean("stress");
    private static final int W=STRESS?131:97,H=STRESS?79:65,N=W*H;
    private static final float[] COVERAGE={0,.45f,1};
    private static final float[] TIMES=STRESS?new float[]{9.5f,75,238.125f,1178,7612,9999}
            :new float[]{31.25f,514.75f};
    private static final int BOTH=GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT;

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,Boolean.getBoolean("voxel.gl33")?3:4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(W,H,"Cloud parity",0,0);
        check(window!=0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            int fbo=glGenFramebuffers(),vao=glGenVertexArrays();
            glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            int color=attach(GL_COLOR_ATTACHMENT0,GL_RGBA16F);
            int depth=attach(GL_DEPTH_ATTACHMENT,GL_DEPTH_COMPONENT24);
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE,"Framebuffer");
            glBindVertexArray(vao);
            glViewport(0,0,W,H);
            try (var atmosphere=new PlanetAtmosphere();
                 var original=ShaderProgram.sky(false);
                 var optimized=ShaderProgram.sky(true);
                 var counts=countProgram();
                 var silhouette=program("""
                         #version 330 core
                         void main(){
                             vec2 p[3]=vec2[3](vec2(-.9,-1),vec2(.2,-1),vec2(-.3,.8));
                             gl_Position=vec4(p[gl_VertexID],0,1);
                         }
                         ""","""
                         #version 330 core
                         out vec4 fragColor;
                         void main(){fragColor=vec4(2,.5,.25,1);}
                         """)) {
                exercise(atmosphere,original,optimized,counts,silhouette);
            }
            glDeleteRenderbuffers(depth);
            glDeleteRenderbuffers(color);
            glDeleteFramebuffers(fbo);
            glDeleteVertexArrays(vao);
            check(glGetError()==GL_NO_ERROR,"GL error");
            System.out.println("PASS exact cloud HDR/depth "+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static int attach(int point,int format) {
        int rb=glGenRenderbuffers();
        glBindRenderbuffer(GL_RENDERBUFFER,rb);
        glRenderbufferStorage(GL_RENDERBUFFER,format,W,H);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER,point,GL_RENDERBUFFER,rb);
        return rb;
    }

    private static void exercise(PlanetAtmosphere atmosphere,ShaderProgram original,ShaderProgram optimized,
                                 ShaderProgram counts,ShaderProgram silhouette) {
        Work[] work={new Work(),new Work(),new Work()};
        int comparisons=0;
        for (boolean ortho:new boolean[]{false,true}) {
            for (float altitude:new float[]{32,208,245}) {
                var eye=new Vector3f(8,altitude,12);
                var view=new Matrix4f().lookAt(eye,new Vector3f(8,altitude+4,0),new Vector3f(0,1,0));
                var projection=ortho?new Matrix4f().ortho(-12,12,-8,8,.1f,512)
                        :new Matrix4f().perspective(1,(float)W/H,.1f,512);
                var jittered=new Matrix4f().translation(.25f/W,-.33f/H,0).mul(projection);
                for (float elevation:new float[]{.04f,2}) {
                    var sun=new Vector3f(.45f,elevation,-.45f).normalize();
                    atmosphere.view(view,ortho);
                    int frames=0;
                    do {
                        atmosphere.update(eye,sun);
                        check(++frames<200,"Unsettled tables");
                    } while (atmosphere.rebuilding());
                    check(atmosphere.initialized(),"No tables");
                    for (var shader:new ShaderProgram[]{original,optimized,counts}) {
                        shader.bind();
                        atmosphere.bind(shader);
                        shader.setMatrix4("uInverseViewProjection",new Matrix4f(jittered).mul(view).invert());
                        shader.setMatrix4("uInverseProjection",new Matrix4f(jittered).invert());
                        shader.setMatrix4("uInverseView",new Matrix4f(view).invert());
                        shader.setVector3("uCameraPosition",eye.x,eye.y,eye.z);
                        shader.setVector3("uSunDirection",sun.x,sun.y,sun.z);
                        shader.setFloat("uDaylight",sun.y);
                        shader.setFloat("uAmbient",.5f);
                        shader.setInt("uIsometric",ortho?1:0);
                    }
                    for (boolean late:new boolean[]{false,true}) {
                        float[] clear=draw(original,silhouette,late,-1,0);
                        compare(clear,draw(optimized,silhouette,late,-1,0));
                        comparisons++;
                        for (int i=0;i<COVERAGE.length;i++) {
                            float coverage=COVERAGE[i];
                            float[] previous=null;
                            for (float time:TIMES) {
                                float[] expected=draw(original,silhouette,late,coverage,time);
                                compare(expected,draw(optimized,silhouette,late,coverage,time));
                                comparisons++;
                                if (coverage==0 || altitude>=240) compare(clear,expected);
                                if (coverage==1 && altitude<240) {
                                    check(!Arrays.equals(clear,expected),"No clouds");
                                    if (previous!=null) check(!Arrays.equals(previous,expected),"Static clouds");
                                }
                                previous=expected;
                                if (!late) work[i].add(draw(counts,null,false,coverage,time),altitude<240,ortho);
                            }
                        }
                    }
                }
            }
        }
        System.out.println("paired frames="+comparisons);
        for (int i=0;i<COVERAGE.length;i++) work[i].report(COVERAGE[i]);
    }

    // Negative coverage selects the clouds-off control. Counters use an unobstructed viewport.
    private static float[] draw(ShaderProgram sky,ShaderProgram silhouette,boolean late,float coverage,float time) {
        glClear(BOTH);
        if (late) triangle(silhouette);
        sky.bind();
        sky.setInt("uClouds",coverage<0?0:1);
        sky.setFloat("uCloudCoverage",Math.max(0,coverage));
        sky.setFloat("uTime",time);
        if (late) {
            glDepthFunc(GL_EQUAL);
            glDepthMask(false);
            glDepthRange(1,1);
        } else glDisable(GL_DEPTH_TEST);
        glDrawArrays(GL_TRIANGLES,0,3);
        glDepthRange(0,1);
        glDepthMask(true);
        glDepthFunc(GL_LESS);
        glEnable(GL_DEPTH_TEST);
        if (!late && silhouette!=null) triangle(silhouette);
        var result=new float[5*N];
        var depth=new float[N];
        glReadPixels(0,0,W,H,GL_RGBA,GL_FLOAT,result);
        glReadPixels(0,0,W,H,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
        if (silhouette!=null) check(depth[W/4]<1 && depth[N-1]==1,"Silhouette and open sky");
        System.arraycopy(depth,0,result,4*N,N);
        return result;
    }

    private static void triangle(ShaderProgram shader) {
        shader.bind();
        glDrawArrays(GL_TRIANGLES,0,3);
    }

    private static void compare(float[] expected,float[] actual) {
        for (float sample:expected) check(Float.isFinite(sample),"Non-finite HDR/depth");
        int mismatch=Arrays.mismatch(expected,actual);
        if (mismatch>=0) throw new AssertionError("Mismatch "+mismatch+" "+expected[mismatch]+" vs "+actual[mismatch]);
    }

    private static ShaderProgram program(String vertex,String fragment) throws Exception {
        var ctor=ShaderProgram.class.getDeclaredConstructor(String.class,String.class,String[].class);
        ctor.setAccessible(true);
        return ctor.newInstance(vertex,fragment,null);
    }

    // Instrument only a third copy. Counts are exact integers <=80 per RGBA16F channel.
    private static ShaderProgram countProgram() throws Exception {
        var read=ShaderProgram.class.getDeclaredMethod("readFile",String.class);
        read.setAccessible(true);
        String fragment=(String)read.invoke(null,"shaders/sky.frag");
        fragment=fragment.replace("#version 330 core","#version 330 core\n#define SKIP_EMPTY_CLOUDS 1\nvec4 work=vec4(0);")
                .replace("float cloud(vec3 p){","float cloud(vec3 p){work.w++;")
                .replace("if(q.y<=180.||q.y>=240.)continue;","if(q.y<=180.||q.y>=240.){work.z++; continue;}")
                .replace("if(attenuation==1.)continue;","work.x++; if(attenuation==1.){work.y++; continue;}");
        return program((String)read.invoke(null,"shaders/fullscreen.vert"),
                fragment.substring(0,fragment.lastIndexOf("fragColor="))+"fragColor=work;}");
    }

    private static final class Work {
        long rays,primary,unitAttenuation,zeroShape,fbm;
        void add(float[] data,boolean belowTop,boolean ortho) {
            int marching=0;
            for (int i=0;i<4*N;i+=4) {
                float p=data[i],empty=data[i+1],shape=data[i+2],noise=data[i+3];
                check(p==0 || p==16,"Primary samples");
                check(empty>=0 && empty<=p && shape>=0 && noise>=0 && noise+shape==p+4*(p-empty),"Cloud samples");
                if (p>0) marching++;
                primary+=p;
                unitAttenuation+=empty;
                zeroShape+=shape;
                fbm+=noise;
            }
            check(belowTop ? (ortho?marching==N:marching>0 && marching<N) : marching==0,"March coverage");
            rays+=marching;
        }
        void report(float coverage) {
            check(primary==16*rays && primary>0,"Ray steps");
            if (coverage==0) check(unitAttenuation==primary,"Empty coverage");
            if (coverage==.45f) check(unitAttenuation>0 && unitAttenuation<primary,"Mixed coverage");
            if (coverage==1) check(zeroShape>0 && unitAttenuation<primary,"Light outside layer");
            System.out.printf(Locale.ROOT,"coverage=%.2f rays=%d primary=%d unitAttenuation=%d zeroShape=%d fbm=%d lightingSkipped=%.2f%% fbmSkipped=%.2f%%%n",
                    coverage,rays,primary,unitAttenuation,zeroShape,fbm,100.*unitAttenuation/primary,100.-100.*fbm/(5*primary));
        }
    }
}
