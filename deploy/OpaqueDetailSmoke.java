import dev.jayms.*;
import dev.jayms.render.*;
import java.util.Arrays;
import java.util.Set;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Compare both colour and depth in the same lit main pass, before post-processing. */
public final class OpaqueDetailSmoke {
    private static final int W=320,H=240;
    private static final ChunkPos REAR=new ChunkPos(0,0,0), FRONT=new ChunkPos(0,0,1);

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("voxel.opaqueDetail","true");
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,Boolean.getBoolean("voxel.gl33")?3:4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(W,H,"Opaque detail",0,0);
        check(window!=0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            long bytes=Mesh.estimatedResidentBytes();
            exercise();
            check(glGetError()==GL_NO_ERROR && bytes==Mesh.estimatedResidentBytes(),"Cleanup");
            System.out.println("PASS exact HDR and depth, coplanar ties, water and dirty fallback "+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void exercise() throws Exception {
        var profile=GraphicsProfile.preset(GraphicsProfile.Preset.LOW).with(GraphicsProfile.Key.AA,"OFF");
        try (var world=new World();
             var voxel=new ShaderProgram("shaders/voxel.vert","shaders/voxel.frag");
             var renderer=new RenderPipeline(profile,voxel)) {
            var rear=new Chunk();
            var front=new Chunk();
            world.addChunk(REAR,rear);
            world.addChunk(FRONT,front);
            install(rear,false);
            install(front,true);
            check(rear.opaqueDetail() && !front.opaqueDetail() && Float.isNaN(front.waterHeight()),"Water side");
            var eye=new Vector3f(8,8,40);
            var projection=new Matrix4f().ortho(-12,12,-9,9,.1f,64);
            var view=new Matrix4f().lookAt(eye,new Vector3f(8,8,16),new Vector3f(0,1,0));
            renderer.begin(W,H,projection,view,eye,true,voxel);
            int program=glGetInteger(GL_CURRENT_PROGRAM);
            float[] first=null;
            for (int func:new int[]{GL_LESS,GL_LEQUAL,GL_LESS}) {
                if (first!=null && func==GL_LESS) rear.markDirty();
                glDepthFunc(func);
                glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
                for (var entry:world.getLoadedChunks().entrySet()) {
                    voxel.setMatrix4("uModel",new Matrix4f().translation(0,0,entry.getKey().chunkZ()*16));
                    for (var mesh:entry.getValue().meshPages()) mesh.render();
                }
                float[] expected=read();
                if (first==null) first=expected;
                else check(Arrays.equals(first,expected)==(func==GL_LESS),"Tie must choose different materials");
                glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
                int before=renderer.opaqueDetailChunks;
                renderer.detail(world,Set.of(REAR,FRONT),new FrustumIntersection(new Matrix4f(projection).mul(view)),
                        voxel,c->{});
                check(renderer.opaqueDetailChunks-before==(rear.dirty()?0:1),"Wrong program selection");
                check(glGetInteger(GL_CURRENT_PROGRAM)==program,"Main program restore");
                float[] actual=read();
                check(Arrays.equals(expected,actual),"Mismatch at channel "+Arrays.mismatch(expected,actual));
                check(glGetError()==GL_NO_ERROR,"GL error");
            }
            renderer.finish();
        }
    }

    // Two adjacent quads per chunk. Red and green coincide at world z=16.
    // The front right quad is a nearer vertical water face, which must leave a hole.
    private static void install(Chunk chunk,boolean front) {
        var data=new MeshData(new float[72],new int[]{0,1,2,2,3,0,4,5,6,6,7,4},new float[24]);
        for (int i=0;i<8;i++) {
            boolean water=front && i>=4;
            int v=i*9;
            data.vertices()[v]=(i/4+(i%4==1 || i%4==2?1:0))*8;
            data.vertices()[v+1]=i%4>=2?16:0;
            data.vertices()[v+2]=front?(water?1:0):16;
            data.vertices()[v+5]=1;
            data.vertices()[v+(front?7:6)]=1;
            data.surface()[i*3]=1;
            data.surface()[i*3+1]=.85f;
            data.surface()[i*3+2]=water?-2:-1;
        }
        check(chunk.installMesh(new Mesh(data),data,chunk.meshRevision()),"Mesh installation");
    }

    private static float[] read() {
        float[] values=new float[W*H*5];
        glReadPixels(0,0,W,H,GL_RGBA,GL_FLOAT,values);
        float[] depth=new float[W*H];
        glReadPixels(0,0,W,H,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
        check(depth[H/2*W+W/2+40]<1,"No rear surface through water");
        System.arraycopy(depth,0,values,4*W*H,depth.length);
        return values;
    }
}
