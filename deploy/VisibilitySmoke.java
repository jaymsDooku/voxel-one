package dev.jayms.render;

import dev.jayms.*;
import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import java.util.*;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Opt-in full-image parity, primitive suppression and elapsed GPU queries. No game readback. */
public final class VisibilitySmoke {
    private static final int W=321,H=219;
    private static final ChunkPos WALL=new ChunkPos(0,0,1), REAR=new ChunkPos(0,0,0);
    private static final Vector3f EYE=new Vector3f(8,8,42);
    private static final float JX=.41f/W, JY=-.68f/H;
    private static final int WARM=8,RUNS=32;
    private final World world=new World();
    private final Chunk wall=new Chunk(), rear=new Chunk();
    private final ShaderProgram voxel=new ShaderProgram("shaders/voxel.vert","shaders/voxel.frag");
    private final VisibilityPass visibility=new VisibilityPass();
    private final Matrix4f projection=new Matrix4f(),view=new Matrix4f();
    private final Vector3f eye=new Vector3f();
    private final boolean compute=GL.getCapabilities().OpenGL43&&!Boolean.getBoolean("voxel.gl33");
    private final int primitives=glGenQueries(),timer=glGenQueries();
    private int samples=1;
    private List<Chunk> visible;
    private long pixels;

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        boolean baseline=Boolean.getBoolean("voxel.gl33");
        System.setProperty("voxel.visibility","force");
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,baseline?3:4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(W,H,"Visibility",0,0);
        check(window!=0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println("vendor="+glGetString(GL_VENDOR)+" renderer="+glGetString(GL_RENDERER)
                    +" GL="+glGetString(GL_VERSION)+" size="+W+"x"+H+" RGBA16F D24 single sample, unlit voxel materials");
            long before=Mesh.estimatedResidentBytes();
            new VisibilitySmoke().exercise();
            check(Mesh.estimatedResidentBytes()==before && glGetError()==GL_NO_ERROR,"Cleanup");
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private void exercise() throws Exception {
        try (world; voxel; visibility; var target=TextureTarget.resolved(W,H)) {
            glBindFramebuffer(GL_FRAMEBUFFER,target.framebuffer);
            glViewport(0,0,W,H);
            glEnable(GL_DEPTH_TEST);
            glEnable(GL_CULL_FACE);
            voxel.bind();
            String[] units={"uEnvironment","uShadow","uMaterials","uIrradiance","uFineRoots","uFineLight",
                    "uVoxelRadiance","uDistanceField","uCascadeProbes[0]","uCascadeProbes[1]","uCascadeProbes[2]",
                    "uClusters","uLightIndices","uLights","uReflectionProbe","uTransmittance"};
            for (int i=0;i<units.length;i++) voxel.setInt(units[i],i);
            voxel.setInt("uVertexColor",1);
            voxel.setVector3("uLightDirection",0,0,-1);
            voxel.setFloat("uJitterX",JX);
            voxel.setFloat("uJitterY",JY);
            check(visibility.available()==compute,"Capability gate");
            world.addChunk(WALL,wall);
            world.addChunk(REAR,rear);
            visible=List.of(wall,rear);
            for (int x=0;x<16;x++) for(int y=0;y<16;y++)
                wall.setBlock(x,y,8,x%5==0||y%5==0?Blocks.STONE:Blocks.BRICKS);
            checker(0,1);
            wall.generateMesh();
            rear.generateMesh();
            camera(new Vector3f(27,8,42),false);
            compare("sparse",false,true);
            benchmark("sparse");
            checker(1,20);
            rear.generateMesh();
            check(rear.meshPages().size()==8,"Expected 8 bounded mesh pages");
            camera(EYE,false);
            compare("hidden",true,true);
            benchmark("hidden");
            camera(new Vector3f(8,8,22),false);
            compare("teleport",false,true);
            camera(new Vector3f(8,8,16.04f),false);
            compare("near",false,true);
            camera(new Vector3f(8,8,14),false);
            compare("inside",false,true);
            camera(new Vector3f(8,8,-8),false);
            compare("behind",false,true);
            camera(new Vector3f(32,8,42),true);
            compare("ortho edge",false,true);
            camera(EYE,true);
            compare("ortho seam",false,true);
            // The two-pixel expansion must see beyond the silhouette.
            camera(new Vector3f(16,8,42),false);
            compare("perspective seam",false,true);
            camera(EYE,false);
            glEnable(GL_SCISSOR_TEST);
            compare("scissor",false,false);
            glDisable(GL_SCISSOR_TEST);
            glDepthRange(.1,.9);
            compare("depth range",false,false);
            glDepthRange(0,1);
            samples=4;
            compare("MSAA policy",false,false);
            samples=1;
            wall.setBlock(8,8,8,Blocks.AIR);
            compare("dirty retained",false,false);
            wall.generateMesh();
            compare("one-block opening",false,true);
            wall.setBlock(8,8,8,Blocks.GLASS);
            wall.generateMesh();
            compare("glass",false,false);
            wall.setBlock(8,8,8,Blocks.WATER);
            wall.generateMesh();
            compare("water",false,false);
            wall.setBlock(8,8,8,Blocks.STONE);
            wall.generateMesh();
            compare("closed",true,true);
            world.unloadChunk(WALL);
            rear.generateMesh();
            visible=List.of(rear);
            compare("evicted",false,false);
            world.unloadChunk(REAR);
            checker(20,28);
            world.addChunk(REAR,rear);
            rear.generateMesh();
            check(rear.coarseMesh() && !VisibilityPass.occluder(rear),"Coarse proxy must never occlude");
            System.out.println("PASS exact RGBA/depth pixels="+pixels+" compute="+compute);
        } finally {
            glDeleteQueries(primitives);
            glDeleteQueries(timer);
        }
        check(visibility.allocatedBytes()==0,"Visibility leak");
    }

    private void checker(int first,int end) {
        for(int i=first;i<end;i++) for(int j=0;j<4096;j++){
            int x=j&15,y=(j>>4)&15,z=j>>8;
            if((x+y+z)%2==0) rear.apply(new Protocol.Edit(6+i%5,6+i/5,6,
                    Blocks.piece(i%2==0?Blocks.GRASS:Blocks.WOOD,4),4,x,y,z));
        }
    }

    private void camera(Vector3f position, boolean ortho) {
        eye.set(position);
        view.setLookAt(eye,new Vector3f(eye).add(0,0,-1),new Vector3f(0,1,0));
        if (ortho) projection.setOrtho(-20,20,-14,14,.1f,128);
        else projection.setPerspective(1,(float)W/H,.1f,128);
        voxel.setMatrix4("uView",view);
        voxel.setMatrix4("uProjection",projection);
    }

    private void render(boolean assisted, boolean query) {
        glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
        if(assisted) visibility.prepare(visible,voxel,W,H,samples,projection,view,JX,JY,eye);
        for(var c:visible){
            var p=c.position();
            voxel.setMatrix4("uModel",new Matrix4f().translation(p.chunkX()*16,p.chunkY()*16,p.chunkZ()*16));
            if(query && c==rear)glBeginQuery(GL_PRIMITIVES_GENERATED,primitives);
            if(!assisted || !visibility.draw(c))for(var mesh:c.meshPages())mesh.render();
            if(query && c==rear)glEndQuery(GL_PRIMITIVES_GENERATED);
        }
        visibility.end();
    }

    private void compare(String name,boolean hidden,boolean eligible) {
        float[] before=new float[W*H*5], after=before.clone();
        render(false,true);
        int original=glGetQueryObjecti(primitives,GL_QUERY_RESULT);
        read(before);
        render(true,true);
        int actual=glGetQueryObjecti(primitives,GL_QUERY_RESULT);
        read(after);
        check(original==rear.installedQuads()*2 && original>0,name+" baseline");
        check(visibility.tested()==(eligible && compute?1:0),name+" tests="+visibility.tested());
        check(actual==(compute && hidden?0:original),name+" generated "+actual+" of "+original);
        check(Arrays.equals(before,after),name+" first differing channel "+Arrays.mismatch(before,after));
        if (name.equals("hidden") || name.equals("one-block opening") || name.equals("sparse")) {
            float[] wallOnly=new float[before.length];
            var all=visible;
            visible=List.of(wall);
            render(false,false);
            read(wallOnly);
            visible=all;
            check(hidden==Arrays.equals(before,wallOnly),name+" rear visibility");
            check(before[4*W*H+(H/2)*W+W/2]<1 || name.equals("sparse"),name+" empty centre");
        }
        check(glGetError()==GL_NO_ERROR,name+" GL error");
        pixels+=(long)W*H;
        System.out.println(name+" triangles "+original+" -> "+actual);
    }

    private static void read(float[] values) {
        glReadPixels(0,0,W,H,GL_RGBA,GL_FLOAT,values);
        var depth=new float[W*H];
        glReadPixels(0,0,W,H,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
        System.arraycopy(depth,0,values,4*W*H,depth.length);
    }

    private void benchmark(String scene) {
        if(!compute)return;
        long[][] gpu=new long[2][RUNS], wallTime=new long[2][RUNS];
        long meshBytes=rear.installedBytes()+wall.installedBytes();
        for(int i=-WARM;i<RUNS;i++) for(int step=0;step<2;step++){
            int path=(i+step)&1;
            glFinish();
            long start=System.nanoTime();
            glBeginQuery(GL_TIME_ELAPSED,timer);
            render(path==1,false);
            glEndQuery(GL_TIME_ELAPSED);
            long elapsed=glGetQueryObjecti64(timer,GL_QUERY_RESULT);
            if(i>=0){
                gpu[path][i]=elapsed;
                wallTime[path][i]=System.nanoTime()-start;
            }
        }
        for(int path=0;path<2;path++){
            Arrays.sort(gpu[path]); Arrays.sort(wallTime[path]);
            System.out.printf(Locale.ROOT,"%s %s meshBytes=%d extraBytes=%d GPU p50/p95 ms %.4f/%.4f wall ms %.4f/%.4f%n",
                    scene,path==0?"off":"force",meshBytes,path==0?0:visibility.allocatedBytes(),
                    gpu[path][15]/1e6,gpu[path][30]/1e6,wallTime[path][15]/1e6,wallTime[path][30]/1e6);
        }
    }
}
