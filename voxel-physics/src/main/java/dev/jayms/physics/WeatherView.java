package dev.jayms.physics;

import dev.jayms.Mesh;
import dev.jayms.ShaderProgram;
import dev.jayms.ui.Overlay;
import java.util.Locale;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Scene 4. Geometry follows the simulated nodes. Snowflakes are a tick-driven visual cue. */
final class WeatherView {
    private final ShaderProgram shader;
    private final Mesh cube;
    private final PhysicsScene scene;

    WeatherView(PhysicsScene scene,ShaderProgram shader,Mesh cube) {
        this.scene=scene;
        this.shader=shader;
        this.cube=cube;
    }

    private void draw(Matrix4f model,int rgb) {
        shader.setVector3("uColor",((rgb>>16)&255)/255f,((rgb>>8)&255)/255f,(rgb&255)/255f);
        shader.setMatrix4("uModel",model.translate(-.5f,-.5f,-.5f));
        cube.render();
    }

    private void box(Vector3f p,float x,float y,float z,int rgb) {
        draw(new Matrix4f().translation(p).scale(x,y,z),rgb);
    }

    private void line(Vector3f a,Vector3f b,float size,int rgb) {
        var delta=new Vector3f(b).sub(a);
        if (delta.lengthSquared()<1e-8f) return;
        draw(new Matrix4f().translation(new Vector3f(a).lerp(b,.5f))
                .rotateTowards(delta,Math.abs(delta.y)>.95f*delta.length() ? new Vector3f(1,0,0) : new Vector3f(0,1,0))
                .scale(size,size,delta.length()+.02f),rgb);
    }

    private void cloth() {
        var nodes=scene.cloth.particles;
        for(int i=0;i<40;i++) {
            if (i%8==7) continue;
            var a=nodes.get(i).position;
            var b=nodes.get(i+1).position;
            var c=nodes.get(i+8).position;
            var d=nodes.get(i+9).position;
            var x=new Vector3f(b).sub(a).add(d).sub(c).mul(.51f);
            var y=new Vector3f(c).sub(a).add(d).sub(b).mul(.51f);
            var z=new Vector3f(x).cross(y);
            if(z.lengthSquared()<1e-8f) continue;
            z.normalize(.05f);
            var p=new Vector3f(a).add(b).add(c).add(d).mul(.25f);
            draw(new Matrix4f(x.x,x.y,x.z,0,y.x,y.y,y.z,0,z.x,z.y,z.z,0,p.x,p.y,p.z,1),
                    i/8==2 ? 0xffdc7e : (i+i/8)%2==0 ? 0xd94421 : 0xf86326);
        }
    }

    static int cover(int base,RegionalWeather.Surface surface) {
        int colour=0;
        for (int bit=0;bit<=16;bit+=8) {
            int dry=(base>>bit)&255, snow=(0xe1eef7>>bit)&255, ice=(0x62bfdc>>bit)&255;
            float snowy=dry+(snow-dry)*surface.snow();
            colour|=Math.round(snowy+(ice-snowy)*surface.ice())<<bit;
        }
        return colour;
    }

    void render() {
        var frame=scene.front;
        box(new Vector3f(8,.48f,8),16,.96f,16,0x35414e);
        for(int i=0;i<64;i++) {
            var p=new Vector3f(1+2*(i%8),.98f,1+2*(i/8));
            box(p,1.98f,.04f,1.98f,frame==null ? 0x496051 : cover(0x496051,frame.surface(p.x,p.z)));
        }
        for(float x:new float[]{2,5.5f,7,14}) {
            float z=x<6 ? 4 : 3;
            box(new Vector3f(x,3.5f,z),.14f,5,.14f,0x9eacbe);
            box(new Vector3f(x,6,z),.22f,.26f,.22f,0xffbf34);
        }
        line(new Vector3f(2,6,4),new Vector3f(5.5f,6,4),.14f,0x17273c);
        cloth();
        var cable=scene.windRig.cable.particles;
        for(int i=1;i<cable.size();i++) {
            var p=cable.get(i).position;
            line(cable.get(i-1).position,p,.09f,0xf8c558);
            if (i%4==0 && i<16) box(p,.26f,.3f,.26f,0xff7434);
        }
        var plants=scene.windRig.plants.particles;
        for(int i=0;i<plants.size();i++) {
            int k=i%7;
            var p=plants.get(i).position;
            if(k!=0) line(plants.get(i-1).position,p,.16f,0x845b36);
            if(k>=3) {
                float size=1.6f-.18f*k;
                box(p,size,.55f,size,k==6 ? 0x86c243 : 0x288353);
            }
        }
        for(var link:scene.soft.links)
            line(scene.soft.particles.get(link.a).position,scene.soft.particles.get(link.b).position,.08f,0xf87a46);
        for (var p:scene.soft.particles) box(p.position,.25f,.25f,.25f,0xffca76);
        for (var p:scene.particles.positions) box(p,.23f,.23f,.23f,0x3098ec);
        box(new Vector3f(scene.character.position).add(0,.9f,0),.6f,1.8f,.6f,0xffc51a);
        if(frame!=null && frame.tick<240) {
            float t=frame.tick/120f;
            for (int i=0;i<160;i++) {
                float x=(i*17%157)*.1f,z=(i*23%157)*.1f;
                float fall=(i*.37f+t*.8f)%1;
                var p=new Vector3f(x,8-7*fall,z);
                p.fma(.18f*fall,frame.wind(p));
                box(p,.075f,.075f,.075f,0xf6fdff);
            }
        }
    }

    void hud(Overlay ui,int width,int height,boolean gpu) {
        var frame=scene.front;
        var point=scene.character.position;
        var surface=frame==null ? null : frame.surface(point.x,point.z);
        String status=scene.paused ? "PAUSED" : frame==null ? "CALM" :
                frame.tick==RegionalWeather.TICKS ? "THAWED" : String.format(Locale.ROOT,"%.1f / 8.5 s",frame.tick/120.);
        ui.text("W  Gust and freeze    IJKL  Walk    U  Jump    P  Solver    G  GPU    R  Reset    Space  Pause",18,71,1.2f);
        ui.text(status+"     "+(scene.xpbd ? "XPBD" : "PBD")+"     "+(gpu ? "GPU" : "CPU"),400,16,1.55f);
        ui.rectangle(0,height-67,width,67,.04f,.06f,.09f,.95f);
        ui.text(String.format(Locale.ROOT,"Wind %.1f m/s     Surface %.1f C     Snow %.0f%%     Ice %.0f%%     Grip %.0f%%",
                frame==null ? 0 : frame.wind(point).length(),surface==null ? 5 : surface.kelvin()-273.15,
                surface==null ? 0 : 100*surface.snow(),surface==null ? 0 : 100*surface.ice(),
                surface==null ? 100 : 100*surface.traction()),18,height-54,1.4f,.6f,.91f,1,1);
        ui.text("Local conditions at yellow walker     W  Start / clear    F3  Diagnostics    F10  Record",18,height-27,1.2f);
    }
}
