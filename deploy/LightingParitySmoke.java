import dev.jayms.*;
import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import dev.jayms.render.*;
import java.util.Arrays;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Synchronous correctness only. All programs draw into the same HDR surface before post. */
public final class LightingParitySmoke {
    private static final int W=161,H=121,N=W*H;
    private static final Vector3f EYE=new Vector3f(7.5f,72.5f,15);
    private static final Matrix4f VIEW=new Matrix4f().lookAt(EYE,new Vector3f(7.5f,72.5f,0),new Vector3f(0,1,0));
    private static final Matrix4f PROJECTION=new Matrix4f().ortho(-5,5,-4,4,.1f,128);

    private static void check(boolean valid,String description) {
        if (!valid) throw new AssertionError(description);
    }

    public static void main(String[] args) throws Exception {
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,Boolean.getBoolean("voxel.gl33")?3:4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(W,H,"Lighting parity",0,0);
        check(window!=0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            exercise();
            check(glGetError()==GL_NO_ERROR,"GL error");
            System.out.println("PASS same-frame lighting HDR and depth "+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static ShaderProgram program(boolean skipZero,boolean signPath) {
        System.setProperty("voxel.coarseLight","false");
        System.setProperty("voxel.skipZeroLight",Boolean.toString(skipZero));
        System.setProperty("voxel.shadowSign",Boolean.toString(signPath));
        return new ShaderProgram("shaders/voxel.vert","shaders/voxel.frag");
    }

    private static ShaderProgram coarseLight() {
        System.setProperty("voxel.coarseLight","true");
        System.setProperty("voxel.skipZeroLight","true");
        System.setProperty("voxel.shadowSign","false");
        return new ShaderProgram("shaders/voxel.vert","shaders/voxel.frag");
    }

    // Force the one-ULP dot-product overshoot observed on district frame 93.
    // Run both production Fresnel expressions even where reflection would mask a NaN.
    private static ShaderProgram probe(boolean skipDark) throws Exception {
        System.setProperty("voxel.skipDarkSun",Boolean.toString(skipDark));
        var read=ShaderProgram.class.getDeclaredMethod("readFile",String.class);
        read.setAccessible(true);
        String vertex=(String)read.invoke(null,"shaders/voxel.vert");
        String shader=(String)read.invoke(null,"shaders/voxel.frag");
        String fragment=shader.substring(0,shader.indexOf("void main(){"))+"""
                uniform float uCosine;
                uniform vec3 uPoint;
                void main(){
                    vec3 N=vec3(uCosine,0,0),V=vec3(1,0,0),H=N;
                """+shader.lines().filter(line->line.contains("vec3 F=")||line.contains("vec3 Fs="))
                    .collect(java.util.stream.Collectors.joining("\n"))+"""
                    if(uCosine>=0.)fragColor=vec4(F.r,Fs.r,0,1);
                    else fragColor=vec4(atmosphereSunlight(uPoint,uAtmosphereSun),1);
                }
                """;
        var ctor=ShaderProgram.class.getDeclaredConstructor(String.class,String.class,String[].class);
        ctor.setAccessible(true);
        return ctor.newInstance(vertex,fragment,null);
    }

    private static void boundaries(ShaderProgram original,ShaderProgram fast,Chunk receiver) {
        var model=new Matrix4f().translation(0,64,0);
        for (float cosine:new float[]{0,.5f,1,Math.nextUp(1f)}) {
            fast.bind();
            fast.setFloat("uCosine",cosine);
            float[] image=draw(fast,receiver,model,false);
            double expected=.04+.96*Math.pow(1-Math.min(1,cosine),5);
            for (int channel=0;channel<2;channel++)
                check(Math.abs(image[4*(N/2)+channel]-expected)<.0005,"Schlick "+cosine+" channel "+channel);
        }
        int id=glGetInteger(GL_CURRENT_PROGRAM);
        float radius=glGetUniformf(id,glGetUniformLocation(id,"uPlanetRadius"));
        float top=radius+glGetUniformf(id,glGetUniformLocation(id,"uAtmosphereHeight"));
        check(top>radius && radius>0,"Planet uniforms");
        for (int air:new int[]{0,1}) for (float r:new float[]{radius-.002f,Math.nextDown(radius),radius,
                Math.nextUp(radius),top-1,top-.5f,top,top+1}) {
            for (float y:new float[]{-1,-.00001f,0,.00001f,1}) {
                for (var shader:new ShaderProgram[]{original,fast}) {
                    shader.bind();
                    shader.setFloat("uCosine",-1);
                    shader.setInt("uAtmosphereEnabled",air);
                    shader.setVector3("uPoint",0,r,0);
                    shader.setVector3("uAtmosphereSun",(float)Math.sqrt(1-y*y),y,0);
                }
                compare(draw(original,receiver,model,false),draw(fast,receiver,model,false),
                        "Sunlight air="+air+" radius="+r+" y="+y);
            }
        }
    }

    private static void directCases(Chunk receiver,ShaderProgram reference,ShaderProgram trial) {
        var model=new Matrix4f().translation(0,64,3);
        float[] lit=null;
        for (String mode:new String[]{"lit","back","grazing","no sky","contact","held","unlit"}) {
            for (var shader:new ShaderProgram[]{reference,trial}) {
                shader.bind();
                shader.setInt("uLightingEnabled",mode.equals("unlit")?0:1);
                shader.setInt("uHeld",mode.equals("held")?1:0);
                shader.setInt("uContactTransport",mode.equals("contact")?1:0);
                shader.setInt("uPlanetLighting",mode.equals("no sky")?1:0);
                shader.setInt("uHasIrradiance",0);
                shader.setInt("uSkyColumns",0);
                shader.setInt("uFog",0);
                shader.setFloat("uDaylight",1);
                shader.setFloat("uModelEmission",.2f);
                shader.setVector3("uLightDirection",mode.equals("grazing")?1:0,0,
                        mode.equals("back")?1:mode.equals("grazing")?0:-1);
            }
            float[] expected=draw(reference,receiver,model,false);
            compare(expected,draw(trial,receiver,model,false),mode);
            if (mode.equals("lit")) lit=expected;
            if (mode.equals("back")) check(!Arrays.equals(lit,expected),"No direct sun");
        }
    }

    private static void exercise() throws Exception {
        var profile=GraphicsProfile.preset(GraphicsProfile.Preset.LOW)
                .with(GraphicsProfile.Key.AA,"OFF").with(GraphicsProfile.Key.SHADOWS,"LOW");
        System.setProperty("voxel.skipDarkSun","false");
        try (var baseline=program(false,false); var reference=program(true,false);
             var candidate=program(true,true); var coarse=coarseLight();
             var original=probe(false); var fast=probe(true);
             var sun=program(true,false);
             var world=new World(7); var models=new VoxelModelRenderer(world.models());
             var renderer=new RenderPipeline(profile); var receiver=new Chunk()) {
            // The receiver can move independently of the fixed shadow casters and light volume.
            var scene=new Chunk();
            for (int x=2;x<14;x++) {
                for (int y=4;y<13;y++) receiver.setBlock(x,y,0,Blocks.STONE);
                for (int z=0;z<16;z++) {
                    scene.setBlock(x,3,z,Blocks.STONE);
                    if (x<8) scene.setBlock(x,13,z,Blocks.STONE);
                }
            }
            receiver.checkMesh();
            world.addChunk(new ChunkPos(0,4,0),scene);
            world.apply(new Protocol.Edit(7,72,12,Blocks.LED).withColor(0xff3020));
            world.apply(new Protocol.Edit(7,72,7,Blocks.STONE));
            world.apply(new Protocol.Edit(8,72,6,Blocks.piece(Blocks.STONE,1),1,0,0,0));
            scene.checkMesh();
            long deadline=System.nanoTime()+30_000_000_000L;
            while (!renderer.lightingReady() && System.nanoTime()<deadline) {
                renderer.update(world,EYE.x,EYE.z);
                Thread.sleep(10);
            }
            check(renderer.lightingReady(),"Lighting timeout");
            renderer.renderShadows(world,models,EYE);
            var bind=RenderPipeline.class.getDeclaredMethod("bindVoxels",ShaderProgram.class,
                    Matrix4f.class,Matrix4f.class,Vector3f.class,float.class,float.class);
            bind.setAccessible(true);
            float[] noShadows=null;
            for (boolean shadows:new boolean[]{false,true}) {
                renderer.settings.shadows=shadows;
                renderer.beginWorld(W,H,PROJECTION,VIEW,EYE,true,reference);
                for (var shader:new ShaderProgram[]{original,fast,sun})
                    bind.invoke(renderer,shader,PROJECTION,VIEW,EYE,0f,0f);
                if (!shadows) boundaries(original,fast,receiver);
                bind.invoke(renderer,baseline,PROJECTION,VIEW,EYE,0f,0f);
                bind.invoke(renderer,coarse,PROJECTION,VIEW,EYE,0f,0f);
                bind.invoke(renderer,candidate,PROJECTION,VIEW,EYE,0f,0f);
                int id=glGetInteger(GL_CURRENT_PROGRAM);
                for (String key:new String[]{"uHasIrradiance","uTransportReady","uClusterReady","uAtmosphereEnabled"})
                    check(glGetUniformi(id,glGetUniformLocation(id,key))==1,key);
                // Viewed along -Z. The LED is at z=12.5 with radius 12. Sweep the receiver
                // across the radius, behind the blocker, in front of it and across grazing.
                for (float face:new float[]{.25f,.5f,.75f,4,10,12.49f,12.5f,12.51f}) {
                    var transform=new Matrix4f().translation(0,64,face-1);
                    float[] expected=draw(reference,receiver,transform,true);
                    compare(expected,draw(baseline,receiver,transform,true),"Zero-light guard z="+face);
                    compare(expected,draw(coarse,receiver,transform,true),"Coarse light z="+face);
                    compare(expected,draw(candidate,receiver,transform,true),"z="+face+" shadows="+shadows);
                    compare(expected,draw(sun,receiver,transform,true),"Sun z="+face+" shadows="+shadows);
                    if (face==4 || face==10) {
                        float[] dark=draw(reference,receiver,transform,false);
                        check(!Arrays.equals(expected,dark),"No active lights");
                        boolean lit=expected[(N/2)*4]>dark[(N/2)*4];
                        check(lit==(face==10),"Blocked and unblocked centre");
                    }
                }
                var transform=new Matrix4f().translation(0,64,0);
                float[] terrain=draw(reference,scene,transform,true);
                compare(terrain,draw(baseline,scene,transform,true),"Zero-light guard terrain");
                compare(terrain,draw(coarse,scene,transform,true),"Coarse light terrain");
                compare(terrain,draw(candidate,scene,transform,true),"Fractional and open");
                compare(terrain,draw(sun,scene,transform,true),"Sun fractional");
                if (shadows) check(!Arrays.equals(noShadows,terrain),"Sun shadows had no effect");
                else noShadows=terrain;
                if (!shadows) directCases(receiver,reference,sun);
                candidate.bind();
                renderer.completeSky(candidate);
                renderer.finish();
            }
        }
    }

    private static float[] draw(ShaderProgram shader,Chunk chunk,Matrix4f model,boolean lights) {
        glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
        shader.bind();
        shader.setInt("uClusterReady",lights?1:0);
        shader.setMatrix4("uModel",model);
        for (var page:chunk.meshPages()) page.render();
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
