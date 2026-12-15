package dev.jayms.physics;

import dev.jayms.Mesh;
import dev.jayms.ShaderProgram;
import dev.jayms.net.Blocks;
import dev.jayms.ui.Overlay;
import java.util.Locale;
import org.joml.Matrix4f;

/** The channel, water gauges, rooms and sliding deck share world metres. */
final class CrossingView extends TruckModel {
    private final Matrix4f world = new Matrix4f();
    private final Crossing c;

    CrossingView(Crossing c, ShaderProgram shader, Mesh cube) {
        super(shader,cube);
        this.c = c;
    }

    Matrix4f camera() {
        return new Matrix4f().lookAt(15,17,-10, 8,1,7, 0,1,0);
    }

    void draw() {
        box(world,8,-.55f,7,64,1,40,0x284438);
        for (int side : new int[]{-1,1}) {
            float center = 8+side*14;
            box(world,center,.4f,7,22,.8f,32,0x537957);
            box(world,center,1.82f,7.5f,20,2.34f,3,0x3c4454);
            for (int i=0; i<9; i++) {
                float x = 8+side*(4.8f+i*2);
                box(world,x,3,7.5f,1,.03f,.09f,0xffcf45);
            }
            for (float z : new float[]{6.08f,8.92f}) box(world,center,3,z,20,.03f,.1f,0xeae8d4);
        }
        for (var e : c.fixed.entrySet()) {
            var p = e.getKey().center();
            box(world,p.x,p.y,p.z,.99f,.99f,.99f,e.getValue()==Blocks.STONE ? 0x8b918c : 0xc18d6a);
        }
        room(0,2,2,0x348477);
        room(3,3,1,0xb54434);
        var water = c.water;
        for (int z=0; z<16; z++) for (int x=0; x<6; x++) {
            float h = water.river.depth[z*6+x];
            box(world,x+5.5f,h*.5f,z+.5f,1,h,1,z<7 ? 0x208ac4 : 0x19638b);
            if ((x+z)%4==0) box(world,x+5.5f,h+.01f,z+.5f,.38f,.01f,.06f,0x92e1f5);
        }
        for (int z=3; z<6; z++) for (int x=0; x<3; x++) {
            float h = water.rooms.water[water.rooms.index(x,0,z)];
            if (h>.001f) box(world,x+2.5f,1+h*.5f,z+.5f,1,h,1,0x26bce7);
        }
        if (c.slab==null) {
            for (var cell : c.panel) {
                var p = cell.center();
                box(world,p.x,p.y,p.z,.97f,.99f,.98f,c.mode==Crossing.Mode.REINFORCED ? 0x7897ad : 0xdfaa56);
            }
        } else {
            for (int i=0; i<c.detached(); i++) {
                var p = c.slab.box(i).position;
                box(world,p.x,p.y,p.z,.97f,.99f,.98f,0xe16b32);
            }
            // Survey posts mark the submerged panel even when water overtops it.
            for (float x : new float[]{5.3f,10.7f}) {
                box(world,x,1,7,.12f,2,.12f,0xe56323);
                box(world,x,2,7,.24f,.2f,.24f,0xffce33);
            }
        }
        drawTruck(c.truck,c.braking);
    }

    private void room(int z, int length, int floor, int color) {
        box(world,3.5f,floor+.7f,z+length-.1f,3,1.4f,.2f,color);
        box(world,2.12f,floor+.7f,z+length*.5f,.23f,1.4f,length,color);
        box(world,3.5f,floor+1.45f,z+length-.18f,3.2f,.12f,.55f,0x273343);
        box(world,3.5f,floor+.84f,z+length-.21f,1.15f,.58f,.05f,0xffdb83);
    }

    void hud(Overlay ui, int width, int height, boolean paused) {
        ui.rectangle(0,0,width,105,.025f,.06f,.09f,.97f);
        ui.text("06   /   BRIDGE FLOOD",18,12,1.65f);
        ui.text(c.mode+"   "+(c.manual ? "MANUAL" : "REPLAY")+"   "+c.tick+"/840"
                +(paused ? "   PAUSED" : c.done() ? "   END" : ""),310,12,1.52f,1,.76f,.33f,1);
        ui.text(String.format(Locale.ROOT,"Peak deck %.1f kN   Load / limit %.1f%%   %s   Timber %d on deck + %d detached",
                c.peakLoad/1000,c.peakUtilization*100,c.failure==null ? "INTACT" : "FAILED "+c.failedAt,
                18-c.detached(),c.detached()),18,45,1.27f);
        ui.text("E  Empty    C  Overload    B  Reinforce    R  Restart    M  Manual / replay    Space  Pause    F10  Record",
                18,76,1.12f);
        ui.rectangle(0,height-67,width,67,.025f,.06f,.09f,.97f);
        ui.text(String.format(Locale.ROOT,"Blocked %.2f m2    Upstream %.2f m    Passed %.1f m3    Low %.2f m3    High %.2f m3",
                c.obstruction(),c.upstream(),c.water.through,c.flood(),c.highRoom()),18,height-55,1.29f,.46f,.91f,1,1);
        ui.text(String.format(Locale.ROOT,"Rain %.1f m3    Water error %.6f m3    %s",c.water.drainage.rain(),
                c.water.error(),c.manual ? "Up / Down  Drive    Shift  Brake" :
                c.flood()>.01 ? "LOW ROOM FLOODED" : c.obstruction()>0 ? "CHANNEL OBSTRUCTED" :
                c.failure!=null ? "PANEL RELEASED" : "Load test    1-5  Other scenes"),18,height-28,1.22f);
    }
}
