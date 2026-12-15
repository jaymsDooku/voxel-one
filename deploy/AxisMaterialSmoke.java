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

/** Synchronous correctness only. All programs draw into the same HDR surface before post. */
public final class AxisMaterialSmoke {
    private static final int W=161,H=121,N=W*H;
    private static void check(boolean valid,String description) {
        if (!valid) throw new AssertionError(description);
    }

    public static void main(String[] args) throws Exception {
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,Boolean.getBoolean("voxel.gl33")?3:4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(W,H,"Axis material",0,0);
        check(window!=0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            exercise();
            check(glGetError()==GL_NO_ERROR,"GL error");
            System.out.println("PASS axis material HDR and depth "+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static ShaderProgram program(boolean axis,boolean opaque) {
        System.setProperty("voxel.axisMaterial",Boolean.toString(axis));
        return opaque?ShaderProgram.opaqueDetail():new ShaderProgram("shaders/voxel.vert","shaders/voxel.frag");
    }

    // Instrument a separate test program only. Red marks the single-read arm, green the blend.
    private static ShaderProgram coverage() throws Exception {
        var read=ShaderProgram.class.getDeclaredMethod("readFile",String.class);
        read.setAccessible(true);
        String vertex=(String)read.invoke(null,"shaders/voxel.vert");
        String fragment=((String)read.invoke(null,"shaders/voxel.frag"))
                .replace("tex=texture(uMaterials,vec3(uv,", "fragColor=vec4(1,0,0,1);return;tex=texture(uMaterials,vec3(uv,")
                .replace("vec3 tx=texture(", "fragColor=vec4(0,1,0,1);return;vec3 tx=texture(");
        var ctor=ShaderProgram.class.getDeclaredConstructor(String.class,String.class,String[].class);
        ctor.setAccessible(true);
        return ctor.newInstance(vertex,fragment,null);
    }

    private static void exercise() throws Exception {
        var profile=GraphicsProfile.preset(GraphicsProfile.Preset.LOW).with(GraphicsProfile.Key.AA,"OFF");
        try (var renderer=new RenderPipeline(profile); var reference=program(false,false);
             var candidate=program(true,false); var opaque=program(true,true); var marker=coverage()) {
            var eye=new Vector3f(0,0,5);
            var projection=new Matrix4f().perspective(1,(float)W/H,.1f,128);
            var view=new Matrix4f().translation(0,0,-5);
            renderer.settings.shadows=false;
            renderer.beginWorld(W,H,projection,view,eye,false,reference);
            var bind=RenderPipeline.class.getDeclaredMethod("bindVoxels",ShaderProgram.class,
                    Matrix4f.class,Matrix4f.class,Vector3f.class,float.class,float.class);
            bind.setAccessible(true);
            for (var shader:new ShaderProgram[]{candidate,opaque,marker})
                bind.invoke(renderer,shader,projection,view,eye,0f,0f);
            var field=RenderPipeline.class.getDeclaredField("materials");
            field.setAccessible(true);
            var materials=(MaterialTextures)field.get(renderer);
            int vao=glGenVertexArrays(),buffer=glGenBuffers();
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER,buffer);
            glBufferData(GL_ARRAY_BUFFER,new float[]{-1,-1,0,1,-1,0,-1,1,0,1,1,0},GL_STATIC_DRAW);
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(0,3,GL_FLOAT,false,0,0);
            glVertexAttrib3f(1,0,0,1);
            glVertexAttrib3f(2,.8f,.6f,.4f);
            glEnable(GL_DEPTH_TEST);
            int cases=0;
            for (boolean pixel:new boolean[]{false,true}) for (boolean mip:new boolean[]{false,true})
            for (int anisotropy:new int[]{1,8}) {
                materials.configure(pixel,mip,anisotropy);
                for (int i=0;i<8;i++) {
                    float halfPi=(float)Math.PI/2;
                    var basis=switch(i) {
                        case 0,1 -> new Matrix4f().rotationY(i==0?halfPi:-halfPi);
                        case 2,3 -> new Matrix4f().rotationX(i==2?halfPi:-halfPi);
                        case 4 -> new Matrix4f();
                        case 5 -> new Matrix4f().scaling(-1,1,-1);
                        case 6 -> new Matrix4f().rotationYXZ(.48f,.63f,.31f);
                        default -> new Matrix4f().rotationY(.00001f);
                    };
                    for (int type:new int[]{Blocks.STONE,Blocks.WOOD}) for (float span:new float[]{.7f,8}) {
                        var model=new Matrix4f().translation(-13.2f,-17.45f,-33.1f).mul(basis);
                        var camera=new Matrix4f(view).rotateX(.41f).mul(new Matrix4f(model).invert());
                        camera.invert(new Matrix4f()).getTranslation(eye);
                        model.scale(span,span*.52f,1);
                        var label="normal="+i+" block="+type+" span="+span+" pixel="+pixel+" mip="+mip+" aniso="+anisotropy;
                        glVertexAttrib3f(4,0,.65f,MaterialTextures.layer(type));
                        float[] marked=draw(marker,model,camera,eye);
                        check(marked[4*(N/2)+(i<6?0:1)]==1,"Wrong branch "+label);
                        float[] expected=draw(reference,model,camera,eye);
                        compare(expected,draw(candidate,model,camera,eye),label);
                        compare(expected,draw(opaque,model,camera,eye),"opaque "+label);
                        if (cases==0) {
                            glVertexAttrib3f(4,0,.65f,-1);
                            var plain=draw(reference,model,camera,eye);
                            check(!Arrays.equals(expected,plain),"No material shading");
                            compare(plain,draw(candidate,model,camera,eye),"untextured");
                        }
                        cases++;
                    }
                }
            }
            System.out.println(cases+" cases, mesh and opaque detail. EXT anisotropy "+
                    GL.getCapabilities().GL_EXT_texture_filter_anisotropic);
            glDeleteVertexArrays(vao);
            glDeleteBuffers(buffer);
            checkBatch(renderer,marker,projection);
            candidate.bind();
            renderer.completeSky(candidate);
            renderer.finish();
        }
    }

    private static void checkBatch(RenderPipeline renderer,ShaderProgram marker,Matrix4f projection) throws Exception {
        var view=new Matrix4f().translation(-8,-8,-5);
        var frustum=new FrustumIntersection(new Matrix4f(projection).mul(view));
        var pos=new ChunkPos(0,0,0);
        try (var world=new World()) {
            var chunk=new Chunk();
            world.addChunk(pos,chunk);
            for (int x=7;x<=8;x++) for (int y=7;y<=8;y++) chunk.setBlock(x,y,0,Blocks.STONE);
            chunk.checkMesh();
            marker.bind();
            marker.setInt("uFlatMaterials",0);
            marker.setMatrix4("uView",view);
            int program=glGetInteger(GL_CURRENT_PROGRAM);
            int flat=glGetUniformLocation(program,"uFlatMaterials");
            for (int pass=0;pass<2;pass++) {
                if (pass==1) {
                    // A custom surface with one flat and one varying-normal triangle.
                    // Even the flat triangle must stay on the general path.
                    var data=new MeshData(new float[36],new int[]{0,1,2,2,1,3},new float[12]);
                    for (int i=0;i<4;i++) {
                        data.vertices()[9*i]=(i%2==0?7:9);
                        data.vertices()[9*i+1]=(i<2?7:9);
                        data.vertices()[9*i+3]=i==3?.5f:0;
                        data.vertices()[9*i+5]=1;
                        data.surface()[3*i+1]=.85f;
                    }
                    check(chunk.installMesh(new Mesh(data),data,chunk.meshRevision()),"Custom mesh");
                }
                glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
                renderer.detail(world,Set.of(pos),frustum,marker,c->{});
                float[] pixel=new float[4];
                glReadPixels(W/2-4,H/2-4,1,1,GL_RGBA,GL_FLOAT,pixel);
                check(pixel[pass]==1,"Chunk branch "+pass);
                check(glGetUniformi(program,flat)==0,"Flat uniform leaked");
            }
        }
    }

    private static float[] draw(ShaderProgram shader,Matrix4f model,Matrix4f view,Vector3f eye) {
        glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
        shader.bind();
        shader.setMatrix4("uModel",model);
        shader.setMatrix4("uView",view);
        shader.setVector3("uCameraPosition",eye.x,eye.y,eye.z);
        shader.setInt("uFog",0);
        shader.setInt("uFlatMaterials",1);
        shader.setInt("uPlanetLighting",0);
        shader.setFloat("uDaylight",1);
        shader.setFloat("uAmbient",1);
        shader.setVector3("uLightDirection",-.3f,-.5f,-.8f);
        glDrawArrays(GL_TRIANGLE_STRIP,0,4);
        float[] image=new float[5*N],depth=new float[N];
        glReadPixels(0,0,W,H,GL_RGBA,GL_FLOAT,image);
        glReadPixels(0,0,W,H,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
        System.arraycopy(depth,0,image,4*N,N);
        check(depth[N/2]<1,"No centre coverage");
        return image;
    }

    private static void compare(float[] expected,float[] actual,String name) {
        int index=Arrays.mismatch(expected,actual);
        check(index<0,name+" mismatch at "+index);
        for (float value:actual) check(Float.isFinite(value),name);
    }
}
