import dev.jayms.*;
import dev.jayms.net.Blocks;
import dev.jayms.render.*;
import java.util.Arrays;
import java.util.Set;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Compare within one prepared frame. All readback and private access are test only. */
public final class DetailDepthSmoke {
    private static final int W=161,H=119,N=W*H;
    private static final Vector3f EYE=new Vector3f(8,136,12);
    private static final Matrix4f VIEW=new Matrix4f().lookAt(EYE,new Vector3f(8,136,0),new Vector3f(0,1,0));
    private static final Matrix4f PROJ=new Matrix4f().perspective(1,(float)W/H,.1f,64);
    private static final Set<ChunkPos> MASK=Set.of(new ChunkPos(0,0,0));
    private static final int BOTH=GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT;

    private static void check(boolean ok,String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,Boolean.getBoolean("voxel.gl33")?3:4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(W,H,"Detail depth",0,0);
        check(window!=0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            var profile=GraphicsProfile.preset(GraphicsProfile.Preset.LOW).with(GraphicsProfile.Key.AA,"OFF");
            try (var voxel=new ShaderProgram("shaders/voxel.vert","shaders/voxel.frag");
                 var world=new World(7);
                 var distant=new DistantTerrainRenderer(7);
                 var tie=geometry(Blocks.STONE);
                 var renderer=new RenderPipeline(profile,voxel)) {
                var near=geometry(Blocks.BRICKS);
                world.addChunk(new ChunkPos(0,8,0),near);
                world.addChunk(new ChunkPos(0,8,-1),geometry(Blocks.STONE));
                near.markDirty(); // The installed mixed page is still the colour source.
                distant.settings(512,12);
                distant.update(world,8,12);
                boolean active=Boolean.parseBoolean(System.getProperty("voxel.detailDepth","true")) && !Boolean.getBoolean("voxel.opaqueDetail");
                for (boolean ortho:new boolean[]{false,true}) {
                    renderer.settings.taa=ortho;
                    renderer.settings.clouds=ortho;
                    var projection=ortho?new Matrix4f().ortho(-4,4,-3,3,.1f,64):PROJ;
                    var frustum=new FrustumIntersection(new Matrix4f(projection).mul(VIEW));
                    for (var mask:java.util.List.of(Set.<ChunkPos>of(),MASK)) {
                        renderer.beginWorld(W,H,projection,VIEW,EYE,ortho,voxel);
                        if (renderer.lateSky) drawSky(renderer,voxel);
                        renderer.distant(distant,frustum,mask,voxel);
                        renderer.detail(world,mask,frustum,voxel,c->{});
                        var reference=read();
                        glClear(BOTH);
                        if (!renderer.lateSky) drawSky(renderer,voxel);
                        renderer.worldTerrain(distant,world,mask,frustum,voxel,c->{});
                        check(renderer.depthPages==(active&&!mask.isEmpty()?1:0),"Page count");
                        check(renderer.depthQuads==(active&&!mask.isEmpty()?near.installedQuads():0),"Quad count");
                        renderer.completeSky(voxel);
                        compare(reference);
                        renderer.finish();
                    }
                    if (active) verifySeed(renderer,world,tie,voxel,projection,frustum,ortho);
                }
                // The nearer front faces at z=7 land exactly on the far plane.
                var far=new Matrix4f().ortho(-4,4,-3,3,1,5);
                renderer.beginWorld(W,H,far,VIEW,EYE,true,voxel);
                renderer.worldTerrain(distant,world,MASK,new FrustumIntersection(new Matrix4f(far).mul(VIEW)),voxel,c->{});
                check(renderer.depthPages==(active?1:0) && read()[4*N+N/2-10]==1,"Far-depth tie");
                renderer.completeSky(voxel);
                renderer.finish();
                glDepthFunc(GL_LEQUAL);
                fallback(renderer,world,distant,voxel);
                glDepthFunc(GL_LESS);
                glColorMaski(0,false,true,true,true);
                fallback(renderer,world,distant,voxel);
                glColorMaski(0,true,true,true,true);
            }
            check(glGetError()==GL_NO_ERROR,"GL error");
            System.out.println("PASS detail depth requested="+Boolean.parseBoolean(System.getProperty("voxel.detailDepth","true"))+" "+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static Chunk geometry(int solid) {
        var c=new Chunk();
        for (int y=7;y<=8;y++) {
            c.setBlock(7,y,6,solid);
            c.setBlock(8,y,6,Blocks.WATER);
        }
        c.generateMesh();
        return c;
    }

    private static void fallback(RenderPipeline r,World w,DistantTerrainRenderer d,ShaderProgram v) {
        r.beginWorld(W,H,PROJ,VIEW,EYE,false,v);
        r.worldTerrain(d,w,MASK,new FrustumIntersection(new Matrix4f(PROJ).mul(VIEW)),v,c->{});
        check(r.depthPages==0 && r.submittedDetailQuads>0,"Unsafe state");
        r.completeSky(v);
        r.finish();
    }

    private static void verifySeed(RenderPipeline r,World w,Chunk tie,ShaderProgram v,Matrix4f projection,
                                   FrustumIntersection f,boolean ortho) throws Exception {
        r.beginWorld(W,H,projection,VIEW,EYE,ortho,v);
        var initial=read();
        v.setMatrix4("uModel",new Matrix4f().translation(0,128,0));
        tie.getMesh().render(); // Different material at exactly the same depth, drawn first.
        r.detail(w,MASK,f,v,c->{});
        var reference=read();
        glClear(BOTH);
        if (!r.lateSky) drawSky(r,v);
        int vao=glGenVertexArrays();
        glBindVertexArray(vao);
        glPolygonOffset(1,2);
        var method=RenderPipeline.class.getDeclaredMethod("seedDepth",World.class,Set.class,
                FrustumIntersection.class,ShaderProgram.class);
        method.setAccessible(true);
        method.invoke(r,w,MASK,f,v);
        check(!glIsEnabled(GL_POLYGON_OFFSET_FILL) && glGetFloat(GL_POLYGON_OFFSET_FACTOR)==1
                && glGetFloat(GL_POLYGON_OFFSET_UNITS)==2 && glGetInteger(GL_VERTEX_ARRAY_BINDING)==vao,"GL state");
        glDeleteVertexArrays(vao);
        glPolygonOffset(0,0);
        var seed=read();
        check(Arrays.equals(initial,0,4*N,seed,0,4*N),"Seed changed HDR");
        int center=4*N+N/2;
        check(reference[center-10]<seed[center-10] && seed[center-10]<1 && seed[center+10]==1,
                "Bias and water hole");
        tie.getMesh().render();
        r.detail(w,MASK,f,v,c->{});
        compare(reference);
        r.completeSky(v);
        r.finish();
    }

    private static void drawSky(RenderPipeline r,ShaderProgram voxel) throws Exception {
        // Draw the exact prepared sky, preserving cloud time and jitter across both orders.
        var field=RenderPipeline.class.getDeclaredField("sky");
        field.setAccessible(true);
        ((ShaderProgram)field.get(r)).bind();
        int vao=glGenVertexArrays();
        glBindVertexArray(vao);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        glDrawArrays(GL_TRIANGLES,0,3);
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_CULL_FACE);
        glDeleteVertexArrays(vao);
        voxel.bind();
    }

    private static void compare(float[] reference) {
        int mismatch=Arrays.mismatch(reference,read());
        check(mismatch<0,"HDR/depth mismatch at "+mismatch);
    }

    private static float[] read() {
        var data=new float[5*N];
        var depth=new float[N];
        glReadPixels(0,0,W,H,GL_RGBA,GL_FLOAT,data);
        glReadPixels(0,0,W,H,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
        System.arraycopy(depth,0,data,4*N,N);
        return data;
    }
}
