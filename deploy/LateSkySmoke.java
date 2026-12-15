import dev.jayms.*;
import dev.jayms.net.Blocks;
import dev.jayms.render.*;
import java.util.Arrays;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Synchronous correctness check only. Reuse a single sky time, jitter and atmosphere revision. */
public final class LateSkySmoke {
    private static final int W=161,H=119;
    private static final Vector3f EYE=new Vector3f(0,10,10);
    private static final Matrix4f VIEW=new Matrix4f().lookAt(EYE,new Vector3f(0,12,0),new Vector3f(0,1,0));
    private static final Matrix4f PERSPECTIVE=new Matrix4f().perspective(1,(float)W/H,.1f,128);
    private static final int BOTH=GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT;

    private static void check(boolean condition,String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,Boolean.getBoolean("voxel.gl33")?3:4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(W,H,"Late sky",0,0);
        check(window!=0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            exercise();
            check(glGetError()==GL_NO_ERROR,"Cleanup");
            System.out.println("PASS exact HDR/depth, jitter, clouds, ortho, water discard, blending, depth ties, fallback "+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void exercise() throws Exception {
        var profile=GraphicsProfile.preset(GraphicsProfile.Preset.LOW).with(GraphicsProfile.Key.AA,"OFF");
        int vao=glGenVertexArrays();
        var chunk=new Chunk();
        chunk.setBlock(0,0,0,Blocks.BRICKS);
        chunk.setBlock(1,0,0,Blocks.WATER);
        try (var voxel=new ShaderProgram("shaders/voxel.vert","shaders/voxel.frag");
             var renderer=new RenderPipeline(profile,voxel);
             var mesh=new Mesh(MeshDataGenerator.generate(chunk))) {
            var field=RenderPipeline.class.getDeclaredField("sky");
            field.setAccessible(true);
            var sky=(ShaderProgram)field.get(renderer);
            renderer.settings.clouds=true;
            renderer.settings.cloudCoverage=.7f;
            for (boolean ortho:new boolean[]{false,true}) {
                var projection=ortho?new Matrix4f().ortho(-8,8,-6,6,.1f,128):PERSPECTIVE;
                renderer.settings.taa=ortho;
                renderer.beginWorld(W,H,projection,VIEW,EYE,ortho,voxel);
                check(renderer.lateSky,"Expected late sky");
                int program=glGetInteger(GL_CURRENT_PROGRAM);
                // Reference: draw the exact prepared sky first.
                glDisable(GL_DEPTH_TEST);
                glDisable(GL_CULL_FACE);
                sky.bind();
                glBindVertexArray(vao);
                glDrawArrays(GL_TRIANGLES,0,3);
                glEnable(GL_DEPTH_TEST);
                glEnable(GL_CULL_FACE);
                voxel.bind();
                geometry(voxel,mesh);
                float[] eager=read();
                check(eager[4*W*H+H/2*W+W/2+10]==1,"Water or clear-depth tie wrote depth");
                blend(voxel,mesh);
                float[] blended=read();
                check(!Arrays.equals(eager,blended),"No blend coverage");

                glClear(BOTH);
                geometry(voxel,mesh);
                glBindVertexArray(vao);
                glActiveTexture(GL_TEXTURE3);
                renderer.completeSky(voxel);
                double[] range=new double[2];
                glGetDoublev(GL_DEPTH_RANGE,range);
                check(range[0]==0 && range[1]==1 && glGetInteger(GL_DEPTH_FUNC)==GL_LESS
                        && glGetBoolean(GL_DEPTH_WRITEMASK) && glIsEnabled(GL_DEPTH_TEST)
                        && glIsEnabled(GL_CULL_FACE) && glGetInteger(GL_VERTEX_ARRAY_BINDING)==vao
                        && glGetInteger(GL_ACTIVE_TEXTURE)==GL_TEXTURE3
                        && glGetInteger(GL_CURRENT_PROGRAM)==program,"State restoration");
                glActiveTexture(GL_TEXTURE0);
                compare(eager,read());
                blend(voxel,mesh);
                compare(blended,read());
                renderer.finish();
            }
            renderer.begin(W,H,PERSPECTIVE,VIEW,EYE,false,voxel);
            check(!renderer.lateSky,"Public begin must remain eager");
            renderer.finish();
            glDepthFunc(GL_LEQUAL);
            fallback(renderer,voxel);
            glDepthFunc(GL_LESS);
            glDepthRange(.1,.9);
            fallback(renderer,voxel);
            glDepthRange(0,1);
            glClearDepth(.9);
            fallback(renderer,voxel);
            glClearDepth(1);
            glDepthMask(false);
            fallback(renderer,voxel);
            glDepthMask(true);
            for (int state:new int[]{GL_BLEND,GL_SCISSOR_TEST,GL_STENCIL_TEST,GL_POLYGON_OFFSET_FILL}) {
                glEnable(state);
                fallback(renderer,voxel);
                glDisable(state);
            }
            check(glGetError()==GL_NO_ERROR,"GL error");
        } finally {
            glDeleteVertexArrays(vao);
        }
    }

    private static void fallback(RenderPipeline renderer,ShaderProgram voxel) {
        renderer.beginWorld(W,H,PERSPECTIVE,VIEW,EYE,false,voxel);
        check(!renderer.lateSky,"Unsafe state");
        renderer.completeSky(voxel);
        renderer.finish();
    }

    private static void geometry(ShaderProgram voxel,Mesh mesh) {
        // A brick at clear depth must lose, including over the nearer water cutout.
        glDepthRange(1,1);
        voxel.setMatrix4("uModel",new Matrix4f().translation(0,10,0).scale(4));
        mesh.render();
        glDepthRange(0,1);
        voxel.setMatrix4("uModel",new Matrix4f().translation(-4,10,0).scale(4));
        mesh.render();
    }

    private static void blend(ShaderProgram voxel,Mesh mesh) {
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
        voxel.setFloat("uTransparency",.5f);
        voxel.setMatrix4("uModel",new Matrix4f().translation(0,10,0).scale(3));
        mesh.render();
        voxel.setFloat("uTransparency",0);
        glDisable(GL_BLEND);
    }

    private static void compare(float[] expected,float[] actual) {
        int mismatch=Arrays.mismatch(expected,actual);
        check(mismatch<0,"HDR/depth mismatch at "+mismatch);
    }

    private static float[] read() {
        var values=new float[W*H*5];
        var depth=new float[W*H];
        glReadPixels(0,0,W,H,GL_RGBA,GL_FLOAT,values);
        glReadPixels(0,0,W,H,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
        check(depth[H/2*W+W/2-10]<1 && depth[0]==1,"Opaque and open samples");
        System.arraycopy(depth,0,values,4*W*H,depth.length);
        return values;
    }
}
