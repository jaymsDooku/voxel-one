package dev.jayms.render;

import dev.jayms.*;
import dev.jayms.net.*;
import java.util.*;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Read the production GLSL hit (normal.xyz, material ID, fragment depth) on a real context. */
public final class BrickTraversalSmoke {
    private static final ChunkPos POS = new ChunkPos(0,0,0);
    private static final FrustumIntersection FRUSTUM = new FrustumIntersection(new Matrix4f());
    private static int comparisons;

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("voxel.brickTraversal","true");
        check(glfwInit(),"GLFW");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long window = glfwCreateWindow(64,64,"Brick hits",0,0);
        check(window != 0,"Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            int fbo=glGenFramebuffers(), color=glGenRenderbuffers(), depth=glGenRenderbuffers();
            glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            attach(color,GL_RGBA32F,GL_COLOR_ATTACHMENT0);
            attach(depth,GL_DEPTH_COMPONENT32F,GL_DEPTH_ATTACHMENT);
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE,"FBO");
            glViewport(0,0,1,1);
            glEnable(GL_DEPTH_TEST);
            glEnable(GL_CULL_FACE);
            long before=Mesh.estimatedResidentBytes();
            exercise();
            glBindFramebuffer(GL_FRAMEBUFFER,0);
            glDeleteFramebuffers(fbo);
            glDeleteRenderbuffers(color);
            glDeleteRenderbuffers(depth);
            check(Mesh.estimatedResidentBytes()==before && BrickTexture.residentBytes()==0,"Resident leak");
            check(glGetError()==GL_NO_ERROR,"GL error");
            System.out.println("PASS "+comparisons+" ray comparisons, depth, lighting, picking, edits, fallback, cleanup on "+glGetString(GL_VERSION));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void attach(int id, int format, int attachment) {
        glBindRenderbuffer(GL_RENDERBUFFER,id);
        glRenderbufferStorage(GL_RENDERBUFFER,format,1,1);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER,attachment,GL_RENDERBUFFER,id);
    }

    private static void pump(World world, DetailedMeshScheduler scheduler, Chunk chunk, boolean partial) throws Exception {
        long until=System.nanoTime()+10_000_000_000L;
        long resident=BrickTexture.residentBytes();
        while (chunk.dirty() && System.nanoTime()<until) {
            scheduler.update(world,0,0,FRUSTUM,32,32,10_000_000,8192);
            check(scheduler.uploadBytes<=8192,"Upload budget");
            if (partial && BrickTexture.residentBytes()>resident) return;
            Thread.sleep(1);
        }
        check(!partial && !chunk.dirty(),"No result: "+scheduler.error);
    }

    private static void exercise() throws Exception {
        try (var pass = new BrickPass(); var world=new World(); var jobs=new DetailedMeshScheduler()) {
            pass.shader.bind();
            String[] uniforms={"uEnvironment","uShadow","uMaterials","uIrradiance","uFineRoots","uFineLight",
                    "uVoxelRadiance","uDistanceField","uCascadeProbes[0]","uCascadeProbes[1]","uCascadeProbes[2]",
                    "uClusters","uLightIndices","uLights","uBrick","uTransmittance"};
            for (int i=0;i<uniforms.length;i++) pass.shader.setInt(uniforms[i],i);
            pass.shader.setInt("uBrickDiagnostic",1);
            glUseProgram(0);
            var c=new Chunk();
            for (int i=0;i<28;i++) for (int j=0;j<4096;j++) {
                int x=j&15,y=(j>>4)&15,z=j>>8;
                if ((x+y+z)%2==0)
                    c.apply(new Protocol.Edit(i%7,i/7,0,Blocks.piece(Blocks.BRICKS,4),4,x,y,z));
            }
            c.setBlock(8,8,8,Blocks.STONE);
            c.setBlock(15,7,7,Blocks.SAND);
            c.apply(BrickEdits.fine(179,136,136,Blocks.piece(Blocks.WOOD,4),0));
            world.addChunk(POS,c);
            var water=new Chunk();
            water.setBlock(0,7,7,Blocks.WATER);
            world.addChunk(new ChunkPos(1,0,0),water);
            pump(world,jobs,c,false);
            check(c.brickTexture()!=null && c.getMesh()!=null,"Missing traversal or auxiliary mesh");
            check(DensityStats.loaded(world,jobs).coarse()==0,"Proxy counted as a coarse fallback");
            check(jobs.failures().budget()==1,"Expected budget switch");
            for (int axis=0;axis<3;axis++) for (int sign : new int[]{1,-1}) {
                var d=new Vector3f().setComponent(axis,sign);
                ray(pass,c,new Vector3f(8.5f).fma(-2,d),d,.05f,false);
                ray(pass,c,new Vector3f(8.5f),d,.05f,true);
            }
            ray(pass,c,new Vector3f(-1,7.5f,7.5f),new Vector3f(1,0,0),.1f,true);
            ray(pass,c,new Vector3f(19,7.5f,7.5f),new Vector3f(-1,0,0),.1f,false);
            ray(pass,c,new Vector3f(7,8.5f,8.5f),new Vector3f(1,0,0),1.25f,false);
            ray(pass,c,new Vector3f(6),new Vector3f(1).normalize(),.1f,false);
            ray(pass,c,new Vector3f(5,14,7),new Vector3f(0,0,-1),.05f,false);
            ray(pass,c,new Vector3f(0,.03125f,2),new Vector3f(0,0,-1),.05f,true);
            ray(pass,c,new Vector3f(1,.03125f,2),new Vector3f(0,0,-1),.05f,true);
            // The Z block boundary and an interior X or Y plane coincide. Along a
            // checkerboard diagonal the ray either misses every cell or hits at entry.
            for (boolean ortho : new boolean[]{true,false}) {
                for (int axis=0;axis<2;axis++) for (int sign : new int[]{-1,1}) {
                    for (int k=1;k<=16;k++) for (int parity=0;parity<2;parity++) {
                        var d=new Vector3f(0,0,-1).setComponent(axis,sign).normalize();
                        var eye=new Vector3f(.03125f,.03125f,2);
                        float edge=sign<0 ? k/16f : 1-k/16f;
                        eye.setComponent(axis,edge-sign).setComponent(1-axis,.03125f+parity/16f);
                        // At the outer edge and across two contiguous mixed bricks.
                        for (int offset : new int[]{0,2}) {
                            var from=new Vector3f(eye).setComponent(axis,eye.get(axis)+offset);
                            ray(pass,c,from,d,.05f,ortho);
                            var reverse=new Vector3f(from).setComponent(axis,from.get(axis)+3*sign);
                            reverse.z-=3;
                            ray(pass,c,reverse,new Vector3f(d).negate(),.05f,ortho);
                        }
                    }
                }
            }
            var random=new Random(748291);
            for (int i=0;i<8192;i++) {
                var eye=new Vector3f(random.nextFloat()*7,random.nextFloat()*4,2+random.nextFloat()*5);
                var target=new Vector3f(random.nextFloat()*7,random.nextFloat()*4,0);
                ray(pass,c,eye,target.sub(eye).normalize(),.05f,i%2==0);
            }
            var start=new Vector3f(10,8.53125f,8.53125f);
            var direction=new Vector3f(1,0,0);
            ray(pass,c,start,direction,.05f,false);
            var hit=BlockRaycaster.cast(world,start,direction,4);
            check(hit!=null && hit.normalX()==-1 && Math.abs(hit.distance()-1.1875f)<1e-5,"Picking");
            check(pixel(pass,c,.01f)[3]==0,"Foreground overwritten");
            pass.shader.bind();
            pass.shader.setInt("uBrickDiagnostic",0);
            pass.shader.setInt("uVertexColor",1);
            pass.shader.setInt("uLightingEnabled",1);
            pass.shader.setVector3("uCameraPosition",start.x,start.y,start.z);
            pass.shader.setVector3("uLightDirection",1,0,0);
            glActiveTexture(GL_TEXTURE2);
            try (var materials=new MaterialTextures()) {
                pass.shader.setFloat("uDaylight",1);
                float lit=pixel(pass,c,1)[0];
                pass.shader.setFloat("uDaylight",.1f);
                float dim=pixel(pass,c,1)[0];
                check(lit>dim && dim>0,"Lighting unchanged "+lit+" "+dim);
            }
            pass.shader.setInt("uBrickDiagnostic",1);
            glUseProgram(0);
            int old=c.brickTexture().id();
            c.setBlock(11,8,8,Blocks.SNOW);
            pump(world,jobs,c,true);
            check(c.brickTexture().id()==old,"Partial replacement escaped");
            c.setBlock(11,8,8,Blocks.DIRT);
            pump(world,jobs,c,false);
            check(jobs.rejected>0 && !glIsTexture(old),"Stale texture or missing rejection");
            ray(pass,c,start,direction,.05f,false);
            old=c.brickTexture().id();
            world.unloadChunk(POS);
            check(!glIsTexture(old) && BrickTexture.residentBytes()==0,"Eviction leak");
            c.setBlock(4,8,8,Blocks.GLASS);
            world.addChunk(POS,c);
            pump(world,jobs,c,false);
            check(c.brickTexture()==null && c.coarseMesh(),"Mixed transparency fallback");
        }
    }

    private static float[] pixel(BrickPass pass, Chunk c, float depth) {
        glClearDepth(depth);
        glClear(GL_DEPTH_BUFFER_BIT|GL_COLOR_BUFFER_BIT);
        int program=glGetInteger(GL_CURRENT_PROGRAM);
        glActiveTexture(GL_TEXTURE3);
        pass.draw(c.brickTexture(),0,0,0);
        check(glGetInteger(GL_CURRENT_PROGRAM)==program && glGetInteger(GL_ACTIVE_TEXTURE)==GL_TEXTURE3
                && !glIsEnabled(GL_SCISSOR_TEST),"Leaked draw state");
        float[] rgba=new float[4];
        glReadPixels(0,0,1,1,GL_RGBA,GL_FLOAT,rgba);
        check(glGetError()==GL_NO_ERROR,"Draw GL error");
        return rgba;
    }

    // Independent CPU oracle: sort all fine plane intersections, sample each open interval.
    private static void ray(BrickPass pass, Chunk c, Vector3f eye, Vector3f d, float near, boolean ortho) {
        var up=Math.abs(d.y)>.99f?new Vector3f(1,0,0):new Vector3f(0,1,0);
        var view=new Matrix4f().lookAt(eye,new Vector3f(eye).add(d),up);
        var projection=ortho?new Matrix4f().ortho(-1,1,-1,1,near,64):new Matrix4f().perspective(1,1,near,64);
        // Shift the projection centre, then compensate with temporal jitter.
        float jx=.0078125f,jy=-.015625f;
        var shifted=new Matrix4f().translation(-jx,-jy,0).mul(projection);
        pass.camera(shifted,view,jx,jy);
        float[] rgba=pixel(pass,c,1);
        float[] depth=new float[1];
        glReadPixels(0,0,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
        var cuts=new TreeMap<Float,Integer>();
        cuts.put(near,-1);
        cuts.put(64f,-1);
        for(int axis=0;axis<3;axis++) if(d.get(axis)!=0)
            for(int i=0;i<=256;i++){
                float t=(i/16f-eye.get(axis))/d.get(axis);
                if(t>near && t<64) cuts.putIfAbsent(t,axis);
            }
        int previous=-1, type=0;
        float z=1;
        var normal=new Vector3f();
        for (var entry:cuts.entrySet()) {
            float t=entry.getKey();
            if(t==64)break;
            var p=new Vector3f(eye).fma((t+cuts.higherKey(t))*.5f,d).mul(16);
            int value=p.x>=0 && p.y>=0 && p.z>=0 && p.x<256 && p.y<256 && p.z<256
                    ?c.material((int)p.x,(int)p.y,(int)p.z):0;
            if(previous>=0 && (previous==0)!=(value==0)){
                type=value!=0?value:previous;
                int axis=entry.getValue();
                normal.setComponent(axis,Math.signum(d.get(axis))*(value!=0?-1:1));
                z=projection.transformProject(new Vector3f(0,0,-t)).z*.5f+.5f;
                break;
            }
            previous=value;
        }
        check(type==rgba[3] && normal.distanceSquared(new Vector3f(rgba))==0 && Math.abs(depth[0]-z)<.0001,
                "Eye "+eye+" ray "+d+" expected "+normal+" "+type+" depth "+z+" got "+Arrays.toString(rgba)+" depth "+depth[0]);
        comparisons++;
    }
}
