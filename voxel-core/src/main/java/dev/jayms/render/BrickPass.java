package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;
import dev.jayms.BrickTexture;
import dev.jayms.ShaderProgram;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/** Main-camera path only. The ordinary proxy remains available to all auxiliary passes. */
final class BrickPass implements AutoCloseable {
    final ShaderProgram shader = ShaderProgram.brickTraversal();
    private final Matrix4d projection = new Matrix4d(), view = new Matrix4d();
    private final int vao = glGenVertexArrays();

    void camera(Matrix4f projection, Matrix4f view, float jitterX, float jitterY) {
        this.projection.translation(jitterX,jitterY,0).mul(new Matrix4d(projection));
        this.view.set(view);
    }

    // The perspective divide is bounded by the corners unless the box crosses the eye.
    private static void scissor(Matrix4f clip, int[] viewport, int[] prior, boolean enabled) {
        float left=1, bottom=1, right=-1, top=-1;
        var p = new Vector4f();
        for (int i=0; i<8; i++) {
            clip.transform(p.set((i&1)*16,(i&2)*8,(i&4)*4,1));
            if (p.w <= 0) return;
            left=Math.min(left,p.x/p.w); bottom=Math.min(bottom,p.y/p.w);
            right=Math.max(right,p.x/p.w); top=Math.max(top,p.y/p.w);
        }
        int x=viewport[0], y=viewport[1], w=viewport[2], h=viewport[3];
        int x0=x+(int)Math.floor((1+Math.max(-1,left))*w*.5)-1;
        int y0=y+(int)Math.floor((1+Math.max(-1,bottom))*h*.5)-1;
        int x1=x+(int)Math.ceil((1+Math.min(1,right))*w*.5)+1;
        int y1=y+(int)Math.ceil((1+Math.min(1,top))*h*.5)+1;
        if (enabled) {
            x0=Math.max(x0,prior[0]); y0=Math.max(y0,prior[1]);
            x1=Math.min(x1,prior[0]+prior[2]); y1=Math.min(y1,prior[1]+prior[3]);
        }
        glEnable(GL_SCISSOR_TEST);
        glScissor(x0,y0,Math.max(0,x1-x0),Math.max(0,y1-y0));
    }

    void draw(BrickTexture bricks, float x, float y, float z) {
        var localView = new Matrix4d(view).translate(x,y,z);
        var clip = new Matrix4f(new Matrix4d(projection).mul(localView));
        int program=glGetInteger(GL_CURRENT_PROGRAM), active=glGetInteger(GL_ACTIVE_TEXTURE);
        int array=glGetInteger(GL_VERTEX_ARRAY_BINDING);
        boolean enabled=glIsEnabled(GL_SCISSOR_TEST);
        int[] viewport=new int[4], box=new int[4];
        glGetIntegerv(GL_VIEWPORT,viewport);
        glGetIntegerv(GL_SCISSOR_BOX,box);
        glActiveTexture(GL_TEXTURE14);
        int prior=glGetInteger(GL_TEXTURE_BINDING_BUFFER);
        try {
            scissor(clip,viewport,box,enabled);
            shader.bind();
            shader.setMatrix4("uClipFromLocal",clip);
            shader.setMatrix4("uViewFromClip",new Matrix4f(new Matrix4d(projection).invert()));
            shader.setMatrix4("uLocalFromView",new Matrix4f(localView.invert()));
            shader.setVector3("uBrickOrigin",x,y,z);
            shader.setInt("uBrick",14);
            glBindTexture(GL_TEXTURE_BUFFER,bricks.id());
            glBindVertexArray(vao);
            glDrawArrays(GL_TRIANGLES,0,3);
        } finally {
            glBindVertexArray(array);
            glBindTexture(GL_TEXTURE_BUFFER,prior);
            glActiveTexture(active);
            glUseProgram(program);
            glScissor(box[0],box[1],box[2],box[3]);
            if (!enabled) glDisable(GL_SCISSOR_TEST);
        }
    }

    @Override public void close() {
        glDeleteVertexArrays(vao);
        shader.close();
    }
}
