import dev.jayms.net.*;
import dev.jayms.render.TransportField;
import java.nio.file.*;
import java.util.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;
import org.lwjgl.opengl.GL;

/** Executes the production fragment helper against actual transport textures. */
public final class RenderingLedShadowSmoke {
    static int alphaPath,signPath,vao,radiance,distance;
    static final int LIMIT=64;
    static final List<String> results=new ArrayList<>();
    static int shader(int type,String source){int id=glCreateShader(type);glShaderSource(id,source);glCompileShader(id);if(glGetShaderi(id,GL_COMPILE_STATUS)==0)throw new AssertionError(glGetShaderInfoLog(id));return id;}
    private static int compile(int vs,String helper,boolean optimized) {
        String loop="for(int i=0;i<64;i++){";
        if (!helper.contains(loop)) throw new AssertionError("Missing production traversal loop");
        // One pixel per iteration. Record the cell before any early exit, including ties
        // and the terminating cell. A shorter traversal leaves a distinctive sentinel.
        String traced=helper.replace(loop,loop+"if(i==int(gl_FragCoord.x))visit=vec3(cell);");
        String fragment="#version 330 core\n"+(optimized?"#define SHADOW_SIGN 1\n":"")+"""
                uniform vec3 uVolumeOrigin,uVolumeSize,uOrigin,uTarget;
                uniform sampler3D uVoxelRadiance,uDistanceField;
                out vec4 color;
                vec3 visit;
                """+traced+"""
                void main() {
                    visit=vec3(-999);
                    float visible=pointShadow(uOrigin,uTarget);
                    color=vec4(visible,visit);
                }
                """;
        int fs=shader(GL_FRAGMENT_SHADER,fragment);
        int program=glCreateProgram();
        glAttachShader(program,vs);
        glAttachShader(program,fs);
        glLinkProgram(program);
        glDeleteShader(fs);
        if(glGetProgrami(program,GL_LINK_STATUS)==0)throw new AssertionError(glGetProgramInfoLog(program));
        glUseProgram(program);
        glUniform3f(glGetUniformLocation(program,"uVolumeOrigin"),0,0,0);
        glUniform3f(glGetUniformLocation(program,"uVolumeSize"),16,8,8);
        glUniform1i(glGetUniformLocation(program,"uVoxelRadiance"),0);
        glUniform1i(glGetUniformLocation(program,"uDistanceField"),1);
        return program;
    }

    private static float[] trace(int program,float[] p,float[] target) {
        glUseProgram(program);
        glUniform3f(glGetUniformLocation(program,"uOrigin"),p[0],p[1],p[2]);
        glUniform3f(glGetUniformLocation(program,"uTarget"),target[0],target[1],target[2]);
        glDrawArrays(GL_TRIANGLES,0,3);
        float[] pixels=new float[LIMIT*4];
        glReadPixels(0,0,LIMIT,1,GL_RGBA,GL_FLOAT,pixels);
        return pixels;
    }

    private static float compare(String name,float[] p,float[] target) {
        float[] expected=trace(alphaPath,p,target),actual=trace(signPath,p,target);
        int mismatch=Arrays.mismatch(expected,actual);
        if(mismatch>=0)throw new AssertionError(name+" mismatch at step "+mismatch/4);
        if(!Float.isFinite(actual[0]))throw new AssertionError(name+" visibility");
        return actual[0];
    }

    static float check(String name,float[] p,float[] target,int[][] blocks,float expected){
        int[] material=new int[16*8*8];
        for(int[] b:blocks)material[b[0]+16*(b[1]+8*b[2])]=WorldVoxels.encode(b[3]);
        var field=new TransportField(16,8,8,material,new byte[material.length*4]);
        glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_3D,radiance);glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA16F,16,8,8,0,GL_RGBA,GL_FLOAT,field.radiance);
        glActiveTexture(GL_TEXTURE1);glBindTexture(GL_TEXTURE_3D,distance);glTexImage3D(GL_TEXTURE_3D,0,GL_R16F,16,8,8,0,GL_RED,GL_FLOAT,field.distance);
        float actual=compare(name,p,target);
        if(actual!=expected)throw new AssertionError(name+" expected="+expected+" observed="+actual);
        results.add(name+": expected="+expected+", observed="+actual);
        return actual;
    }
    public static void main(String[] args)throws Exception{
        glfwInitHint(GLFW_PLATFORM,GLFW_PLATFORM_X11);if(!glfwInit())throw new AssertionError("GLFW init");
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,3);glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(64,64,"LED segment GPU checks",0,0);if(window==0)throw new AssertionError("Window");glfwMakeContextCurrent(window);GL.createCapabilities();
        String source=Files.readString(Path.of("voxel-core/src/main/resources/shaders/voxel.frag"));String helper=source.substring(source.indexOf("bool volumeInside"),source.indexOf("vec3 cone"));
        int vs=shader(GL_VERTEX_SHADER,"#version 330 core\nvoid main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.-1.,0,1);}");
        alphaPath=compile(vs,helper,false);
        signPath=compile(vs,helper,true);
        radiance=glGenTextures();distance=glGenTextures();for(int id:new int[]{radiance,distance}){glBindTexture(GL_TEXTURE_3D,id);glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);}
        int fbo=glGenFramebuffers(),color=glGenTextures();glBindTexture(GL_TEXTURE_2D,color);glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA32F,LIMIT,1,0,GL_RGBA,GL_FLOAT,(java.nio.ByteBuffer)null);glBindFramebuffer(GL_FRAMEBUFFER,fbo);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,color,0);if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new AssertionError("Float framebuffer");
        vao=glGenVertexArrays();glBindVertexArray(vao);glViewport(0,0,LIMIT,1);
        float[] origin={.5f,3.5f,3.5f},target={6.5f,3.5f,3.5f};int[] led={6,3,3,Blocks.LED};
        check("empty segment",origin,target,new int[][]{},1);
        check("target LED excludes self-occlusion",origin,target,new int[][]{led},1);
        check("wall before LED",origin,target,new int[][]{led,{3,3,3,Blocks.STONE}},0);
        check("wall adjacent before LED",origin,target,new int[][]{led,{5,3,3,Blocks.STONE}},0);
        check("wall beyond LED",origin,target,new int[][]{led,{8,3,3,Blocks.STONE}},1);
        check("beyond empty endpoint",origin,target,new int[][]{{8,3,3,Blocks.STONE}},1);
        check("near emitter",new float[]{5.9f,3.5f,3.5f},target,new int[][]{led},1);
        check("fractional emitter endpoint",origin,new float[]{6.125f,3.125f,3.125f},new int[][]{led},1);
        check("inside emitter",target,target,new int[][]{led},1);
        check("reverse ray beyond light",new float[]{9.5f,3.5f,3.5f},new float[]{3.5f,3.5f,3.5f},new int[][]{{3,3,3,Blocks.LED},{2,3,3,Blocks.STONE}},1);
        check("reverse ray before light",new float[]{9.5f,3.5f,3.5f},new float[]{3.5f,3.5f,3.5f},new int[][]{{3,3,3,Blocks.LED},{5,3,3,Blocks.STONE}},0);
        check("diagonal emitter",new float[]{.5f,.5f,.5f},new float[]{6.5f,6.5f,6.5f},new int[][]{{6,6,6,Blocks.LED}},1);
        check("diagonal blocker",new float[]{.5f,.5f,.5f},new float[]{6.5f,6.5f,6.5f},new int[][]{{6,6,6,Blocks.LED},{3,3,3,Blocks.STONE}},0);
        check("corner-only contact is clear",new float[]{.5f,.5f,.5f},new float[]{6.5f,6.5f,6.5f},new int[][]{{6,6,6,Blocks.LED},{3,2,3,Blocks.STONE}},1);
        check("zero length on blocker",origin,origin,new int[][]{{0,3,3,Blocks.STONE}},1);
        check("near-zero length",origin,new float[]{.50005f,3.5f,3.5f},new int[][]{{0,3,3,Blocks.STONE}},1);
        check("negative origin outside",new float[]{-.01f,3.5f,3.5f},target,new int[][]{{1,3,3,Blocks.STONE}},1);
        check("positive exit",origin,new float[]{19,3.5f,3.5f},new int[][]{},1);
        check("negative exit",target,new float[]{-1,3.5f,3.5f},new int[][]{},1);
        check("negative direction on edge",new float[]{3,3,3},origin,new int[][]{{2,3,3,Blocks.STONE}},0);
        check("two-axis tie",origin,new float[]{4.5f,7.5f,3.5f},new int[][]{{1,3,3,Blocks.STONE}},1);
        check("inside tie tolerance",origin,new float[]{4.5f,7.49999f,3.5f},new int[][]{{1,3,3,Blocks.STONE}},1);
        check("outside tie tolerance",origin,new float[]{4.5f,7.499f,3.5f},new int[][]{{1,3,3,Blocks.STONE}},0);
        check("grazing from below",new float[]{.5f,3.999999f,3},new float[]{8,4.000001f,3},
                new int[][]{{6,4,3,Blocks.STONE}},1);
        check("grazing crossing",new float[]{.5f,3.99999f,3},new float[]{8,4.00001f,3},
                new int[][]{{6,4,3,Blocks.STONE}},0);
        check("start in emitter cell",new float[]{6.01f,3.9f,3.01f},target,new int[][]{led},1);
        var random=new Random(748291);
        for(int i=0;i<512;i++) {
            float[] from={16*random.nextFloat(),8*random.nextFloat(),8*random.nextFloat()};
            float[] to={18*random.nextFloat()-1,10*random.nextFloat()-1,10*random.nextFloat()-1};
            compare("moving light "+i,from,to);
        }
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_3D,radiance);
        glTexImage3D(GL_TEXTURE_3D,0,GL_RGBA16F,80,1,1,0,GL_RGBA,GL_FLOAT,new float[80*4]);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_3D,distance);
        float[] emptyDistance=new float[80];
        Arrays.fill(emptyDistance,80f/1.7320508f-.5f);
        glTexImage3D(GL_TEXTURE_3D,0,GL_R16F,80,1,1,0,GL_RED,GL_FLOAT,emptyDistance);
        if(compare("conservative cap",new float[]{.5f,.5f,.5f},new float[]{77,.5f,.5f})!=0)
            throw new AssertionError("64-step cap");
        var cap=trace(signPath,new float[]{.5f,.5f,.5f},new float[]{77,.5f,.5f});
        for(int i=0;i<LIMIT;i++)
            if(cap[4*i+1]!=i || cap[4*i+2]!=0 || cap[4*i+3]!=0)
                throw new AssertionError("Missing visit at cap step "+i);
        results.add("512 moving rays and conservative 64-step cap matched all visited cells");
        if(glGetError()!=GL_NO_ERROR)throw new AssertionError("GL errors");
        Files.writeString(Path.of(args[0]),"Playtest: PASS. Production pointShadow GLSL helper; real worker TransportField textures; inherited assigned X11; synthetic cells; "+glGetString(GL_VERSION)+"; "+glGetString(GL_RENDERER)+".\n"+String.join("\n",results)+"\n");
        glDeleteProgram(alphaPath);glDeleteProgram(signPath);glDeleteShader(vs);glDeleteVertexArrays(vao);glDeleteFramebuffers(fbo);glDeleteTextures(color);glDeleteTextures(radiance);glDeleteTextures(distance);glfwDestroyWindow(window);glfwTerminate();System.out.println("PASS: "+(results.size()-1)+" GPU segments plus 512 moving rays and step cap");
    }
}
