package dev.jayms.physics;

/** Conservative bounded cellular water, shallow-water transport, heat and gas on a regular grid. */
public final class FluidGrid {
    public final int nx,ny,nz;
    public final float[] water,heat,fuel,smoke,pressure;
    public final boolean[] solid;
    private final float[] next;
    public FluidGrid(int nx,int ny,int nz) {
        if(nx<1||ny<1||nz<1||(long)nx*ny*nz>1_000_000) throw new IllegalArgumentException("Invalid grid size");
        this.nx=nx;this.ny=ny;this.nz=nz;int n=nx*ny*nz;
        water=new float[n];heat=new float[n];fuel=new float[n];smoke=new float[n];pressure=new float[n];solid=new boolean[n];
        next=new float[n];
    }
    public int index(int x,int y,int z) {if(x<0||y<0||z<0||x>=nx||y>=ny||z>=nz) throw new IndexOutOfBoundsException();return (y*nz+z)*nx+x;}
    private void flow(int a,int b,float fraction,boolean down,WaterCoupler hull,float difference) {
        if(solid[a]||solid[b]) return;
        if (hull!=null && (hull.capacity(a)==0 || hull.sealed(a,b))) return;
        float room=Math.max(0,(hull==null ? 1 : hull.capacity(b))-water[b]);
        float amount=down ? Math.min(water[a],room) :
                Math.max(0,difference*.5f);
        amount=Math.min(amount*fraction,Math.min(water[a],room));
        water[a]-=amount;water[b]+=amount;
    }
    private void lateral(int a,int b,float fraction,WaterCoupler hull) {
        float left=head(a,hull),right=head(b,hull);
        if(left>=right) flow(a,b,fraction,false,hull,left-right);
        else flow(b,a,fraction,false,hull,right-left);
    }
    private float head(int i, WaterCoupler hull) {
        return hull==null ? water[i] : hull.height(i,water[i]);
    }
    public void step(float dt) { step(dt,null); }
    void step(float dt, WaterCoupler hull) {
        if(!Float.isFinite(dt)||dt<0) throw new IllegalArgumentException("Invalid fluid time");
        int steps=Math.max(1,(int)Math.ceil(Math.min(dt,.25f)/.02f));float h=Math.min(dt,.25f)/steps;
        for(int s=0;s<steps;s++) {
            float fraction=Math.min(1,h*12);
            int plane=nx*nz;
            for(int i=plane;i<water.length;i++) flow(i,i-plane,fraction,true,hull,0);
            for(int y=0;y<ny;y++)for(int z=0;z<nz;z++)for(int x=0;x<nx;x++) {
                int a=(y*nz+z)*nx+x;
                if(x+1<nx) lateral(a,a+1,fraction,hull);
                if(z+1<nz) lateral(a,a+nx,fraction,hull);
            }
            if (inactive()) {
                java.util.Arrays.fill(pressure,0);
                continue;
            }
            diffuse(heat,h*.8f);diffuse(smoke,h*.3f);
            for(int y=0;y<ny;y++)for(int z=0;z<nz;z++)for(int x=0;x<nx;x++) {
                int i=index(x,y,z);
                if(heat[i]>1&&fuel[i]>0&&!solid[i]&&water[i]<.4f) {
                    float burn=Math.min(fuel[i],h*(heat[i]-1));fuel[i]-=burn;heat[i]+=burn*3;smoke[i]+=burn;
                }
                heat[i]*=(float)Math.exp(-h*(.05f+water[i]*5));
                if(y+1<ny&&!solid[index(x,y+1,z)]) {
                    float rise=smoke[i]*Math.min(1,h*2);smoke[i]-=rise;smoke[index(x,y+1,z)]+=rise;
                }
                pressure[i]=smoke[i]*Math.max(.1f,1+heat[i]);
            }
        }
    }
    // Public fields can change between steps. Only positive zero is a no-op
    // for both diffusion passes, cooling, combustion and smoke transport.
    private boolean inactive() {
        for (int i=0;i<heat.length;i++) {
            if (Float.floatToRawIntBits(heat[i]) != 0 || Float.floatToRawIntBits(smoke[i]) != 0
                    || !(water[i]>=0)) return false;
        }
        return true;
    }
    private void diffuse(float[] field,float rate) {
        System.arraycopy(field,0,next,0,field.length);
        float fraction=Math.min(rate,1f/6);
        for(int y=0;y<ny;y++)for(int z=0;z<nz;z++)for(int x=0;x<nx;x++) {
            int a=(y*nz+z)*nx+x;
            if(x+1<nx) diffuseFace(field,a,a+1,fraction);
            if(y+1<ny) diffuseFace(field,a,a+nx*nz,fraction);
            if(z+1<nz) diffuseFace(field,a,a+nx,fraction);
        }
        System.arraycopy(next,0,field,0,field.length);
    }
    private void diffuseFace(float[] field,int a,int b,float fraction) {
        if(solid[a]||solid[b]) return;
        float change=(field[a]-field[b])*fraction;
        next[a]-=change;
        next[b]+=change;
    }
    /** Height-field hydraulic erosion and talus relaxation. Boundary sediment stays in the basin. */
    public static void erode(float[] terrain,float[] depth,float[] sediment,int width,float dt,float talus) {
        if(width<1||terrain.length%width!=0||depth.length!=terrain.length||sediment.length!=terrain.length||dt<0)throw new IllegalArgumentException("Invalid erosion grid");
        int height=terrain.length/width;
        for(int z=0;z<height;z++)for(int x=0;x<width;x++) {
            int a=z*width+x;
            for(int b:new int[]{x+1<width?a+1:-1,z+1<height?a+width:-1}) if(b>=0) {
                int high=terrain[a]>terrain[b]?a:b,low=high==a?b:a;
                float slide=Math.max(0,terrain[high]-terrain[low]-talus)*Math.min(.25f,dt);
                terrain[high]-=slide;terrain[low]+=slide;
                float flow=Math.max(0,terrain[high]+depth[high]-terrain[low]-depth[low])*Math.min(.25f,dt);
                flow=Math.min(flow,depth[high]);depth[high]-=flow;depth[low]+=flow;
                float cut=Math.min(Math.max(0,terrain[high]),flow*.05f);terrain[high]-=cut;sediment[low]+=cut;
            }
            float deposit=sediment[a]*Math.min(1,dt*.1f);sediment[a]-=deposit;terrain[a]+=deposit;
        }
    }
}
