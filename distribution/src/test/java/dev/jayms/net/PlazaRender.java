package dev.jayms.net;

import dev.jayms.recording.ScreenRecorder;
import java.nio.file.Path;
import java.util.*;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;
import static dev.jayms.net.BaselineRender.*;
import static dev.jayms.net.AdmissionStage.check;
import static java.lang.System.nanoTime;

final class PlazaRender implements AutoCloseable {
    final View view;
    final PlazaMetrics stats=new PlazaMetrics();
    ScreenRecorder recorder;
    int pixels;
    long previous;

    PlazaRender(MultiplayerClient client){
        glfwInitHint(GLFW_PLATFORM, GLFW_PLATFORM_X11);
        check(glfwInit(),"GLFW unavailable");
        view=new View(client);
    }
    void frame(Plaza trial,int tick,boolean measured){
        long begin=nanoTime();
        glViewport(0,0,W,H);
        glClearColor(0,0,0,1);
        glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
        view.shader.bind();
        var client=trial.desktop[Plaza.OBSERVER];
        var eye=Plaza.pose(Plaza.OBSERVER,client.id,tick+1);
        float angle=recorder==null?0:tick*.018f;
        view.shader.setMatrix4("uView",new Matrix4f().lookAt(
                eye.x()+17*(float)Math.sin(angle),Plaza.HEIGHT+11,eye.z()+17*(float)Math.cos(angle),
                eye.x(),Plaza.HEIGHT+1,eye.z(),0,1,0));
        var crowd=CrowdView.draw(client,eye,begin,p->false,view.rig,view.shader,view.models);
        if(tick==60 && recorder==null){
            var data=BufferUtils.createByteBuffer(W*H*3);
            glReadPixels(0,0,W,H,GL_RGB,GL_UNSIGNED_BYTE,data);
            for(int i=0;i<W*H;i++)if((data.get(i*3)|data.get(i*3+1)|data.get(i*3+2))!=0)pixels++;
            check(pixels>0,"blank");
        }
        if(recorder!=null)recorder.capture(W,H);
        glfwSwapBuffers(view.handle);
        glFinish();
        long end=nanoTime();
        check(glGetError()==GL_NO_ERROR,"GL error");
        if(measured){
            stats.add("drawNs",end-begin);
            stats.add("intervalNs",end-previous);
            trial.glView.desktop(trial,crowd,end);
        }
        previous=end;
        glfwPollEvents();
    }
    Map<String,Object> report(){
        var result=stats.end();
        result.put("renderer",glGetString(GL_RENDERER));
        result.put("width",W);result.put("height",H);result.put("pixels",pixels);
        return result;
    }
    void capture(Plaza trial)throws Exception{
        String path=System.getenv("PLAZA_CAPTURE");
        if(path==null)return;
        try(var video=new ScreenRecorder(Path.of(path))){
            recorder=video;
            video.toggle(W,H);
            check(video.active(),"capture");
            long start=nanoTime();
            for(int tick=0;tick<100;tick++){
                MixedTrial.until(start+tick*50_000_000L);
                trial.drain(trial.n);
                frame(trial,tick,false);
            }
            video.toggle(W,H);
        }
    }
    public void close(){view.close();glfwTerminate();}
}
