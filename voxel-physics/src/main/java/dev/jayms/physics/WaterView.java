package dev.jayms.physics;

import dev.jayms.Mesh;
import dev.jayms.ShaderProgram;
import dev.jayms.ui.Overlay;
import java.util.Locale;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Scene 3 uses metres on both sides of the gate. */
final class WaterView {
    private final ShaderProgram shader;
    private final Mesh cube;
    private final PhysicsScene scene;

    WaterView(PhysicsScene scene, ShaderProgram shader, Mesh cube) {
        this.scene=scene;
        this.shader=shader;
        this.cube=cube;
    }

    Matrix4f camera(float yaw, float distance) {
        var eye = new Vector3f(16+(float)Math.sin(yaw-1.12f)*distance,16,6+(float)Math.cos(yaw-1.12f)*distance);
        return new Matrix4f().lookAt(eye,new Vector3f(16,2,6),new Vector3f(0,1,0));
    }

    void box(float x,float y,float z,float width,float height,float length,int rgb) {
        shader.setVector3("uColor",((rgb>>16)&255)/255f,((rgb>>8)&255)/255f,(rgb&255)/255f);
        shader.setMatrix4("uModel",new Matrix4f().translation(x,y,z).scale(width,height,length).translate(-.5f,-.5f,-.5f));
        cube.render();
    }

    void draw() {
        if (scene.storm!=null) {
            new StormView(this,scene.storm).draw();
            return;
        }
        var grid=scene.fluid;
        var shallow=scene.shallow;
        var basin=scene.water.basinOrigin;
        var channel=scene.water.channelOrigin;
        box(10,.5f,6,12,1,8,0x465664);
        box(7.5f,2.25f,6,1,2.5f,8,0x657584);
        for(int y=0;y<grid.ny;y++) for(int z=0;z<grid.nz;z++) for(int x=0;x<grid.nx;x++) {
            int i=grid.index(x,y,z);
            float px=x+basin.x()+.5f,py=y+basin.y(),pz=z+basin.z()+.5f;
            float h=scene.water.height(i,grid.water[i]);
            if(h>.005f) box(px,py+h/2,pz,.98f,h,.98f,0x246eb3);
        }
        for(int i=0;i<shallow.depth.length;i++) {
            float x=channel.x()+i%shallow.width+.5f,z=channel.z()+i/shallow.width+.5f;
            float bed=channel.y()+shallow.bed[i],h=shallow.depth[i];
            box(x,bed/2,z,1,bed,1,0x465664);
            if(h>.005f) box(x,bed+h/2,z,.98f,h,.98f,0x25b3d2);
        }
        for (int z : new int[]{3,9}) {
            box(16,2.5f,z,.38f,3,2,0x899ba9);
            box(16,4.55f,z<6 ? 3.85f : 8.15f,.42f,7.1f,.3f,0xffb52a);
        }
        box(16,8.1f,6,.5f,.3f,4.6f,0xffb52a);
        box(16,scene.water.open ? 6.5f : 2.5f,6,.24f,3,4,scene.water.open ? 0x37b77e : 0xd36139);
        var t=scene.thermal;
        timber(5.5f,t.dry);
        timber(14.8f,t.exposed);
        var b=scene.boat;
        box(b.position.x,b.position.y,b.position.z,1.6f,.6f,1.2f,0xffb32a);
        box(b.position.x,b.position.y+.34f,b.position.z,1.2f,.1f,.8f,0x674437);
        for(int i=0;i<scene.erosionHeight.length;i++) {
            float h=Math.max(.04f,scene.erosionHeight[i]*.5f);
            box(4.5f+i%12,h/2,11+i/12*.2f,.92f,h,.17f,0x996641);
        }
        // Enlarged sealed sample. Show the liquid and ice masses separately.
        float ice=(float)t.sample.iceKg();
        box(9,1.1f,10.8f,1.6f,.25f,1.6f,0x354052);
        if (ice<1) box(9,1.23f+.65f*(1-ice),10.8f,1.3f,1.3f*(1-ice),1.3f,0x32aee4);
        if (ice>0) box(9,2.53f-.65f*ice,10.8f,1.3f,1.3f*ice,1.3f,0xe3faff);
    }

    private void timber(float x,TimberFire fire) {
        boolean burning=fire.burning();
        for (int sign : new int[]{-1,1})
            box(x+.7f*sign,2,5.5f,.17f,2,.85f,0x94908c);
        box(x,3.17f,5.5f,2.2f,.3f,1.15f,burning ? 0x622e16 : 0xb76f34);
        plume(x,3.32f,5.5f,fire,scene.time);
    }

    void plume(float x,float y,float z,TimberFire fire,float time) {
        if (fire.burning()) for (int i=0;i<4;i++) {
            float h=.8f+.36f*(float)Math.sin(time*12+3*i);
            box(x-.75f+i*.5f,y+h/2,z,.4f,h,.5f,i%2==0 ? 0xff581d : 0xffb127);
        }
        for (int i=0;i<12;i++) {
            float phase=(time*.7f+i/12f)%1;
            double smoke=(phase<.5f ? fire.lower : fire.upper).smokeKg();
            float side=(float)Math.min(.37,Math.sqrt(smoke)*6)*(.7f+phase*.5f);
            if (side>.04f) box(x+.25f*(float)Math.sin(i+phase*7),y+.68f+phase*3.5f,
                    z+.35f*(i%3-1),side,side,side,0x939aa2);
        }
    }

    private String reading(String label,TimberFire fire) {
        return String.format(Locale.ROOT,"%s  %.0f C   %.0f%% strength   %.0f g smoke",
                label,fire.timber.kelvin()-273.15,100*fire.strengthFraction(),1000*fire.smokeKg());
    }

    void hud(Overlay ui,int width,int height) {
        if (scene.storm!=null) {
            new StormView(this,scene.storm).hud(ui,width,height,scene.paused);
            return;
        }
        var water=scene.water;
        var totals=water.totals();
        var t=scene.thermal;
        ui.text(String.format(Locale.ROOT,"%s   %.1f C   Ice %.0f%%    Heat error %+.2e J",
                t.cycle(),t.sample.kelvin()-273.15,t.sample.iceKg()*100,t.energy().errorJ()),
                364,18,1.2f,.6f,.91f,1,1);
        ui.text("S Storm   A Drained storm   V Gate   H Level   N Freeze / thaw   R Reset   Space Pause   F10 Record",18,70,1.16f);
        ui.rectangle(0,height-103,width,103,.04f,.06f,.09f,.95f);
        ui.text(reading("DRY",t.dry),18,height-90,1.23f,1,.67f,.35f,1);
        ui.text(reading("EXPOSED",t.exposed),width*.5f,height-90,1.23f,.6f,.91f,1,1);
        String mode=scene.paused ? "PAUSED" : water.open ? "OPEN" : "CLOSED";
        ui.text(String.format(Locale.ROOT,"GATE  %s     CHANNEL  %s     Into basin  %+.2f m3/s     Error  %+.6f m3",
                mode,scene.highChannel ? "HIGH" : "LOW",water.toBasin()/PhysicsClock.DT,water.error()),
                18,height-59,1.35f,1,.79f,.34f,1);
        ui.text(String.format(Locale.ROOT,"Basin  %.2f m3   Mean level  %.2f m      Channel  %.2f m3   Mean level  %.2f m      Total  %.2f m3",
                totals.basin(),1+totals.basin()/64,totals.channel(),1+scene.shallow.bed[0]+totals.channel()/96,totals.volume()),
                18,height-30,1.2f);
    }
}
