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
                for (boolean clouds:new boolean[]{false,true}) {
                    renderer.settings.clouds=clouds;
                    for (boolean ortho:new boolean[]{false,true}) {
                        renderer.settings.taa=ortho;
                        var projection=ortho?new Matrix4f().ortho(-4,4,-3,3,.1f,64):PROJ;
                        for (var mask:java.util.List.of(Set.<ChunkPos>of(),MASK)) {
                            verifyFrame(renderer,world,distant,voxel,near,active,projection,VIEW,ortho,mask,Scene.CLOSE);
                        }
                        if (active) verifySeed(renderer,world,tie,voxel,projection,
                                new FrustumIntersection(new Matrix4f(projection).mul(VIEW)),ortho);
                        // Keep the root meshes installed by update() fixed across both draws.
                        renderer.settings.taa=!ortho;
                        var wide=ortho?new Matrix4f().ortho(-54,54,-40,40,.1f,1024)
                                :new Matrix4f().perspective(1,(float)W/H,.1f,1024);
                        var view=new Matrix4f().lookAt(EYE,new Vector3f(8,134.5f,0),new Vector3f(0,1,0));
                        distant.debug(ortho?RenderDebug.LOD:RenderDebug.OFF);
                        verifyFrame(renderer,world,distant,voxel,near,active,wide,view,ortho,MASK,Scene.HORIZON);
                        distant.debug(RenderDebug.OFF);
                    }
                    // The nearer front faces at z=7 land exactly on the far plane.
                    renderer.settings.taa=false;
                    var far=new Matrix4f().ortho(-4,4,-3,3,1,5);
                    verifyFrame(renderer,world,distant,voxel,near,active,far,VIEW,true,MASK,Scene.FAR_TIE);
                }
                renderer.settings.clouds=false;
                renderer.begin(W,H,PROJ,VIEW,EYE,false,voxel);
                check(!renderer.lateSky,"Legacy begin");
                renderer.finish();
                for (int state:new int[]{GL_BLEND,GL_SCISSOR_TEST,GL_STENCIL_TEST,GL_POLYGON_OFFSET_FILL,GL_CLIP_DISTANCE0}) {
                    glEnable(state);
                    fallback(renderer,world,distant,voxel,false);
                    glDisable(state);
                }
                glDepthFunc(GL_LEQUAL);
                fallback(renderer,world,distant,voxel,false);
                glDepthFunc(GL_LESS);
                glColorMaski(0,false,true,true,true);
                fallback(renderer,world,distant,voxel,Boolean.getBoolean("voxel.lateSky"));
                glColorMaski(0,true,true,true,true);
            }
            check(glGetError()==GL_NO_ERROR,"GL error");
            System.out.println("PASS detail depth requested="+Boolean.parseBoolean(System.getProperty("voxel.detailDepth","true"))+" "+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private enum Scene { CLOSE, HORIZON, FAR_TIE }

    private static void verifyFrame(RenderPipeline r,World w,DistantTerrainRenderer d,ShaderProgram v,
                                    Chunk near,boolean active,Matrix4f projection,Matrix4f view,
                                    boolean ortho,Set<ChunkPos> mask,Scene scene) throws Exception {
        boolean wide=scene==Scene.HORIZON;
        var f=new FrustumIntersection(new Matrix4f(projection).mul(view));
        r.beginWorld(W,H,projection,view,EYE,ortho,v);
        boolean expected=Boolean.parseBoolean(System.getProperty("voxel.lateSky",
                Boolean.toString(r.settings.clouds || active)));
        check(r.lateSky==expected,"Unexpected sky order");
        int program=glGetInteger(GL_CURRENT_PROGRAM);
        boolean jitter=glGetUniformf(program,glGetUniformLocation(program,"uJitterX"))!=0
                || glGetUniformf(program,glGetUniformLocation(program,"uJitterY"))!=0;
        check(jitter==r.settings.taa,"Unexpected jitter");
        if (r.lateSky) drawSky(r,v);
        r.distant(d,f,mask,v);
        var before=read();
        r.detail(w,mask,f,v,c->{});
        var reference=read();
        int open=0,detail=0,distant=0;
        for (int i=4*N;i<5*N;i++) {
            if (reference[i]==1) open++;
            else if (reference[i]<before[i]) detail++;
            else distant++;
        }
        if (wide) {
            System.out.printf("late=%b clouds=%b ortho=%b open=%d near=%d distant=%d%n",
                    r.lateSky,r.settings.clouds,ortho,open,detail,distant);
            check(d.renderedTiles()>0 && distant>0 && detail>0 && open>0,"Missing silhouette");
        } else if (scene==Scene.FAR_TIE || mask.isEmpty()) {
            check(open==N,"Far-depth tie or empty mask");
        } else {
            check(reference[4*N+N/2-10]<1 && reference[4*N+N/2+10]==1,"Solid and water hole");
        }
        var blended=wide?blend(near,v):null;
        glClear(BOTH);
        if (!r.lateSky) drawSky(r,v);
        r.worldTerrain(d,w,mask,f,v,c->{});
        boolean seeded=active&&!mask.isEmpty();
        check(r.depthPages==(seeded?1:0),"Page count");
        check(r.depthQuads==(seeded?near.installedQuads():0),"Quad count");
        r.completeSky(v);
        compare(reference);
        if (wide) {
            check(!Arrays.equals(reference,blended),"No blend coverage");
            compare(blended,blend(near,v));
        }
        r.finish();
    }

    private static float[] blend(Chunk near,ShaderProgram v) {
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
        v.setFloat("uTransparency",.5f);
        v.setMatrix4("uModel",new Matrix4f().translation(2,128,0));
        near.getMesh().render();
        v.setFloat("uTransparency",0);
        glDisable(GL_BLEND);
        return read();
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

    private static void fallback(RenderPipeline r,World w,DistantTerrainRenderer d,ShaderProgram v,boolean expectLate) {
        r.beginWorld(W,H,PROJ,VIEW,EYE,false,v);
        r.worldTerrain(d,w,MASK,new FrustumIntersection(new Matrix4f(PROJ).mul(VIEW)),v,c->{});
        check(r.lateSky==expectLate && r.depthPages==0 && r.submittedDetailQuads>0,"Unsafe state");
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
        compare(reference,read());
    }

    private static void compare(float[] reference,float[] actual) {
        int mismatch=Arrays.mismatch(reference,actual);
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
