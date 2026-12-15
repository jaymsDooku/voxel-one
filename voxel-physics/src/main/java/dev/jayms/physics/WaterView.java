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

    private void box(float x,float y,float z,float width,float height,float length,int rgb) {
        shader.setVector3("uColor",((rgb>>16)&255)/255f,((rgb>>8)&255)/255f,(rgb&255)/255f);
        shader.setMatrix4("uModel",new Matrix4f().translation(x,y,z).scale(width,height,length).translate(-.5f,-.5f,-.5f));
        cube.render();
    }

    void draw() {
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
            if(grid.heat[i]>1) box(px,py+.2f,pz,.45f,.45f,.45f,0xff540c);
            if(grid.smoke[i]>.03f) box(px,py+.6f,pz,.3f,.3f,.3f,0x97999f);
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
        var b=scene.boat;
        box(b.position.x,b.position.y,b.position.z,1.6f,.6f,1.2f,0xffb32a);
        box(b.position.x,b.position.y+.34f,b.position.z,1.2f,.1f,.8f,0x674437);
        for(int i=0;i<scene.erosionHeight.length;i++) {
            float h=Math.max(.04f,scene.erosionHeight[i]*.5f);
            box(4.5f+i%12,h/2,11+i/12*.2f,.92f,h,.17f,0x996641);
        }
    }

    void hud(Overlay ui,int width,int height) {
        var water=scene.water;
        var totals=water.totals();
        ui.text("V  Gate    H  Raise / lower channel    R  Reset    Space  Pause    F10  Record    F3  Diagnostics",18,70,1.2f);
        ui.rectangle(0,height-72,width,72,.04f,.06f,.09f,.95f);
        String mode=scene.paused ? "PAUSED" : water.open ? "OPEN" : "CLOSED";
        ui.text(String.format(Locale.ROOT,"GATE  %s     CHANNEL  %s     Into basin  %+.2f m3/s     Error  %+.6f m3",
                mode,scene.highChannel ? "HIGH" : "LOW",water.toBasin()/PhysicsClock.DT,water.error()),
                18,height-59,1.35f,1,.79f,.34f,1);
        ui.text(String.format(Locale.ROOT,"Basin  %.2f m3   Mean level  %.2f m      Channel  %.2f m3   Mean level  %.2f m      Total  %.2f m3",
                totals.basin(),1+totals.basin()/64,totals.channel(),1+scene.shallow.bed[0]+totals.channel()/96,totals.volume()),
                18,height-30,1.2f);
    }
}
