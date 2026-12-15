from pathlib import Path
s=Path('voxel-core/src/main/java/dev/jayms/render/RenderPipeline.java').read_text()
ix=s.index('    public void detail(')
end=s.index(' {',ix)
header=s[ix:end]
s=s[:ix]+'''
    private int validationFrame,backFbo, colorRb, depthRb;
    private float[] currentBuffer(int w,int h){
        float[] a=new float[w*h*5], d=new float[w*h];
        glReadPixels(0,0,w,h,GL_RGBA,GL_FLOAT,a);
        glReadPixels(0,0,w,h,GL_DEPTH_COMPONENT,GL_FLOAT,d);
        System.arraycopy(d,0,a,4*w*h,w*h);
        return a;
    }
'''+header+''' {
        int orig=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int w=targets.width,h=targets.height;
        validationFrame++;
        if (backFbo==0){
           backFbo=glGenFramebuffers(); glBindFramebuffer(GL_FRAMEBUFFER,backFbo);
           colorRb=glGenRenderbuffers();depthRb=glGenRenderbuffers();
           glBindRenderbuffer(GL_RENDERBUFFER,colorRb);
           glRenderbufferStorage(GL_RENDERBUFFER,GL_RGBA16F,w,h);
           glFramebufferRenderbuffer(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_RENDERBUFFER,colorRb);
           glBindRenderbuffer(GL_RENDERBUFFER,depthRb);
           glRenderbufferStorage(GL_RENDERBUFFER,GL_DEPTH_COMPONENT24,w,h);
           glFramebufferRenderbuffer(GL_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,GL_RENDERBUFFER,depthRb);
           if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new AssertionError();
        }
        glBindFramebuffer(GL_READ_FRAMEBUFFER,orig);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER,backFbo);
        glBlitFramebuffer(0,0,w,h,0,0,w,h,GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT,GL_NEAREST);
        glBindFramebuffer(GL_FRAMEBUFFER,backFbo);
        testDraw(world,detailed,frustum,voxel,c->{},false);
        float[] old=currentBuffer(w,h);
        glBindFramebuffer(GL_FRAMEBUFFER,orig);
        visibleChunks=occludedChunks=0;submittedDetailQuads=submittedDetailBytes=0;
        testDraw(world,detailed,frustum,voxel,scenery,true);
        float[] now=currentBuffer(w,h);
        int diff=0;
        for(int j=0;j<now.length;j++)if(Float.compare(old[j],now[j])!=0)diff++;
        if(glGetError()!=GL_NO_ERROR)throw new AssertionError("GL");
        System.out.println("Parity frame="+validationFrame+" channels="+now.length+" different="+diff+" opaque="+opaqueDetailQuads);
    }
'''+header.replace('public void detail','private void testDraw')[:-1]+', boolean trial)'+s[end:].replace('opaqueDetail != null && c.opaqueDetail()', 'trial && opaqueDetail != null && c.opaqueDetail()')
Path('/workspace/build-tools/ft-parity/RenderPipeline.java').write_text(s)
