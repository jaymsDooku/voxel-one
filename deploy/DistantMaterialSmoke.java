import dev.jayms.*;
import dev.jayms.net.*;
import dev.jayms.render.MaterialTextures;
import java.util.*;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Headless HDR readback of production distant meshes on a negative-coordinate flat patch. */
public final class DistantMaterialSmoke {
    static final int N=64;
    static void check(boolean ok,String message) { if (!ok) throw new AssertionError(message); }

    public static void main(String[] args) {
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(N,N,"Distant materials",0,0);
        check(window!=0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            exercise();
            check(glGetError()==GL_NO_ERROR,"GL error");
            System.out.println("PASS distant material HDR "+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    static void exercise() {
        int fbo=glGenFramebuffers(), color=glGenRenderbuffers();
        glBindFramebuffer(GL_FRAMEBUFFER,fbo);
        glBindRenderbuffer(GL_RENDERBUFFER,color);
        glRenderbufferStorage(GL_RENDERBUFFER,GL_RGBA32F,N,N);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_RENDERBUFFER,color);
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE,"HDR framebuffer");
        glViewport(0,0,N,N);
        try (var shader=new ShaderProgram("shaders/voxel.vert","shaders/distant.frag");
             var textures=new MaterialTextures()) {
            shader.bind();
            shader.setInt("uMaterials",0);
            shader.setInt("uDistantShadow",1);
            shader.setInt("uEnvironment",2);
            shader.setInt("uTransmittance",3);
            shader.setFloat("uLodFade",1);
            shader.setFloat("uDaylight",1);
            shader.setFloat("uAmbient",1);
            shader.setVector3("uLightDirection",0,-1,0);
            shader.setVector3("uTerrainMinimum",-4096,0,-4096);
            shader.setVector3("uTerrainMaximum",0,0,0);
            for (int layer=0;layer<12;layer++)
                shader.setFloat("uMaterialMean["+layer+"]",MaterialTextures.mean(layer));
            var terrain = new Terrain(748291,6);
            terrain.stressGrid(new Terrain.SurfaceOverlay() {
                public boolean contains(int x,int z) { return true; }
                public int grade() { return 12; }
                public int surface(int x,int z) { return Blocks.GRASS; }
            });
            var mesher = new DistantTerrainMesher(terrain,List.of());
            for (boolean mip:new boolean[]{false,true}) {
                textures.configure(false,mip,1);
                Map<Float,float[]> reference = new HashMap<>();
                for (int step:new int[]{4,8,16,32,64}) {
                    int size=step*16;
                    var data=mesher.build(new DistantTerrainPlan.Tile(-size,-size,size));
                    try (var mesh=step==8 ? staged(data) : new Mesh(data)) {
                        for (float pixel:new float[]{.125f,.5f,1.5f,3,6,12}) {
                            float[] still=draw(shader,mesh,size,pixel,0);
                            float[] moved=draw(shader,mesh,size,pixel,pixel*.125f);
                            if (step==4) reference.put(pixel,still);
                            double mean=0, square=0, motion=0, delta=0;
                            for (int i=0;i<still.length;i++) {
                                double value=still[i];
                                check(value>0 && Double.isFinite(value),"Uncovered pixel");
                                mean+=value;
                                square+=value*value;
                                motion+=Math.abs(value-moved[i]);
                                delta+=Math.abs(value-reference.get(pixel)[i]);
                            }
                            mean/=still.length;
                            double contrast=Math.sqrt(Math.max(0,square/still.length-mean*mean))/mean;
                            motion/=still.length*mean;
                            delta/=still.length*mean;
                            check(Math.abs(mean-.50237)<.02,"Repeated mean or brightness drift");
                            check(delta<.0005,"Tier handoff");
                            check(motion<.015,"Excess subpixel change");
                            if (pixel<10) check(contrast>.005,"Lost resolvable contrast");
                            else check(contrast<.0001,"Residual far shimmer");
                            System.out.printf(Locale.ROOT,"%s %2d %6.3f mean %.6f contrast %.5f shift %.5f handoff %.5f%n",
                                    mip,step,pixel,mean,contrast,motion,delta);
                        }
                        shader.setVector3("uDebugTint",.125f,.25f,.5f);
                        for (float g:draw(shader,mesh,size,.5f,0)) check(g==.25f,"LOD debug tint");
                        shader.setVector3("uDebugTint",0,0,0);
                    }
                }
            }
            terrain.stressGrid(new Terrain.SurfaceOverlay() {
                public boolean contains(int x,int z) { return true; }
                public int grade() { return 12; }
                public int surface(int x,int z) { return Blocks.WATER; }
            });
            var water=mesher.build(new DistantTerrainPlan.Tile(-128,-128,128));
            try (var mesh=new Mesh(water)) {
                float[] image=draw(shader,mesh,128,.5f,0);
                check(image[0]>0,"Missing water");
                for (float g:image) check(g==image[0],"Textured water");
            }
            ridge(shader);
        } finally {
            glDeleteRenderbuffers(color);
            glDeleteFramebuffers(fbo);
        }
    }

    // Face the winter ridge from +Z. Hold geometry and colours fixed and
    // remove only the lighting hints from the comparison draw.
    static void ridge(ShaderProgram shader) {
        var mesher=new DistantTerrainMesher(new Terrain(748291,632),List.of());
        shader.setVector3("uTerrainMaximum",1024,0,1024);
        shader.setVector3("uLightDirection",.4f,-1,.2f);
        shader.setMatrix4("uProjection",new Matrix4f().ortho(-64,64,-64,64,1,512));
        shader.setMatrix4("uView",new Matrix4f().lookAt(64,155,-256,64,155,-512,0,1,0));
        shader.setVector3("uCameraPosition",64,155,-256);
        shader.setMatrix4("uModel",new Matrix4f().translation(0,0,-512));
        var data=mesher.build(new DistantTerrainPlan.Tile(0,-512,128));
        int depth=glGenRenderbuffers();
        glBindRenderbuffer(GL_RENDERBUFFER,depth);
        glRenderbufferStorage(GL_RENDERBUFFER,GL_DEPTH_COMPONENT24,N,N);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_RENDERBUFFER,depth);
        glEnable(GL_DEPTH_TEST);
        float[][] images=new float[2][N*N];
        for (int pass=0;pass<2;pass++) {
            if (pass==1) {
                byte[] codes=data.coarseLayers();
                for (int i=0;i<codes.length;i++)
                    if (codes[i]<-1) codes[i]=(byte)(-2-(-2-codes[i])%5);
            }
            try (var mesh=new Mesh(data)) {
                glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
                mesh.render();
                glReadPixels(0,0,N,N,GL_GREEN,GL_FLOAT,images[pass]);
            }
        }
        glDisable(GL_DEPTH_TEST);
        glDeleteRenderbuffers(depth);
        double sum=0, base=0;
        int covered=0, changed=0;
        for (int i=0;i<N*N;i++) {
            float a=images[0][i], b=images[1][i];
            check(Float.isFinite(a) && (a==0)==(b==0),"Ridge coverage");
            if (a>0) covered++;
            if (Math.abs(a-b)>.01) changed++;
            sum+=a;
            base+=b;
        }
        System.out.printf(Locale.ROOT,"Ridge %d/%d changed, wall mean %.5f -> %.5f%n",
                changed,covered,base/covered,sum/covered);
        check(changed>100 && sum>base,"Unlit mountain");
    }

    static Mesh staged(MeshData data) {
        try (var upload=new Mesh.Upload(data)) {
            long bytes=0;
            while (!upload.ready()) bytes+=upload.pump(1024,Long.MAX_VALUE);
            check(bytes==DetailedMeshScheduler.bytes(data),"Upload bytes");
            return upload.take();
        }
    }

    static float[] draw(ShaderProgram shader,Mesh mesh,int size,float pixel,float shift) {
        float half=N*pixel/2, x=-1024+shift, z=-1024;
        shader.setMatrix4("uProjection",new Matrix4f().ortho(-half,half,-half,half,1,256));
        shader.setMatrix4("uView",new Matrix4f().lookAt(x,100,z,x,0,z,0,0,-1));
        shader.setVector3("uCameraPosition",x,100,z);
        glClear(GL_COLOR_BUFFER_BIT);
        for (int a=Math.floorDiv((int)Math.floor(x-half),size)*size;a<x+half;a+=size)
            for (int b=Math.floorDiv((int)Math.floor(z-half),size)*size;b<z+half;b+=size) {
                shader.setMatrix4("uModel",new Matrix4f().translation(a,0,b));
                mesh.render();
            }
        float[] image=new float[N*N];
        glReadPixels(0,0,N,N,GL_GREEN,GL_FLOAT,image);
        return image;
    }
}
