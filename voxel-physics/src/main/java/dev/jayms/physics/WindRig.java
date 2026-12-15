package dev.jayms.physics;

import java.util.ArrayList;
import java.util.List;
import org.joml.Vector3f;

/** Lab wind probes share an immutable weather frame and independent mechanical constraints. */
public final class WindRig {
    public final Deformable cloth=Deformable.cloth(8,6,.5f,new Vector3f(2,6,4),.0001f);
    public final Deformable cable=new Deformable(), plants=new Deformable();
    private final List<Vector3f> rest=new ArrayList<>();

    public WindRig() {
        for (int i=0;i<=16;i++) {
            float t=i/16f;
            var p=new Vector3f(7+7*t,6-5*t*(1-t),3);
            cable.particles.add(new Deformable.Particle(p,i==0 || i==16 ? 0 : 1));
            if (i>0) cable.connect(i-1,i,.00001f);
        }
        for (int stem=0;stem<5;stem++) for (int k=0;k<7;k++) {
            var p=new Vector3f(5+2*stem,1+k*(.42f+.04f*(stem%3)),10+stem%2);
            rest.add(p);
            int i=plants.particles.size();
            plants.particles.add(new Deformable.Particle(p,k<2 ? 0 : 1));
            if (k>0) plants.connect(i-1,i,.00002f);
            if (k>1) plants.connect(i-2,i,.0002f);
        }
    }

    public void step(float dt,boolean xpbd,RegionalWeather.Frame frame,Vector3f backgroundWind) {
        var gravity=new Vector3f(0,-9.81f,0);
        if (frame==null && backgroundWind!=null) gravity.add(backgroundWind);
        cloth.step(dt,gravity,8,1,xpbd,frame,2.4f);
        cable.step(dt,new Vector3f(0,-9.81f,0),8,1,xpbd,frame,1.2f);
        // The roots constrain direction. Elastic recovery pulls each stem back upright.
        for (int i=0;i<rest.size();i++) {
            var p=plants.particles.get(i);
            if (p.inverseMass>0)
                p.velocity.mul((float)Math.exp(-3*dt)).fma(25*dt,new Vector3f(rest.get(i)).sub(p.position));
        }
        plants.step(dt,new Vector3f(),8,1,xpbd,frame,2);
    }
}
