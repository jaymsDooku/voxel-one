"""From the FT-003 repo root, supply a scratch output directory, then compile its RenderPipeline.java against the client jar and prepend the compiled directory to the classpath for an untimed fixed replay with clouds and reference capture enabled."""
from pathlib import Path
import sys
s=Path('voxel-core/src/main/java/dev/jayms/render/RenderPipeline.java').read_text()
s=s.replace('    private boolean skyPending;', '''    private boolean skyPending;
    private float[] originalSky;
    private int parityFrame;
    private float[] readSky(int mode, int count) {
        float[] data=new float[targets.width*targets.height*count];
        glReadPixels(0,0,targets.width,targets.height,mode,GL_FLOAT,data);
        return data;
    }''')
s=s.replace('        if (!skyPending) {','''        if (skyPending) {
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_CULL_FACE);
            draw();
            originalSky=readSky(GL_RGBA,4);
            glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
        }
        if (!skyPending) {''',1)
s=s.replace('            glDepthRange(1,1);\n            drawSky();','''            glDepthRange(1,1);
            float[] before=readSky(GL_RGBA,4), z=readSky(GL_DEPTH_COMPONENT,1);
            drawSky();
            float[] result=readSky(GL_RGBA,4), newZ=readSky(GL_DEPTH_COMPONENT,1);
            int open=0, diff=0, depthDiff=0;
            for (int i=0;i<z.length;i++) {
                if (z[i]!=newZ[i]) depthDiff++;
                float[] expected=(z[i]==1f ? originalSky : before);
                if(z[i]==1f)open++;
                for(int c=i*4;c<i*4+4;c++)
                    if(Float.compare(expected[c],result[c])!=0)diff++;
            }
            if (glGetError()!=GL_NO_ERROR) throw new AssertionError("GL");
            System.out.printf("PARITY,%d,%d,%d,%d,%d%n",++parityFrame,open,z.length-open,diff,depthDiff);''')
assert 'PARITY,' in s and 'originalSky=readSky' in s
(Path(sys.argv[1])/'RenderPipeline.java').write_text(s)
