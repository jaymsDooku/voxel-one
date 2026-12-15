package dev.jayms.physics;

import dev.jayms.Mesh;
import dev.jayms.ShaderProgram;
import org.joml.Matrix4f;

/** Shared chassis and wheel rendering for the route and crossing trials. */
class TruckModel {
    private final ShaderProgram shader;
    private final Mesh cube;

    TruckModel(ShaderProgram shader, Mesh cube) {
        this.shader = shader;
        this.cube = cube;
    }

    final void box(Matrix4f frame, float x, float y, float z, float sx, float sy, float sz, int rgb) {
        shader.setVector3("uColor", ((rgb >> 16) & 255)/255f, ((rgb >> 8) & 255)/255f, (rgb & 255)/255f);
        shader.setMatrix4("uModel", new Matrix4f(frame).translate(x,y,z).scale(sx,sy,sz).translate(-.5f,-.5f,-.5f));
        cube.render();
    }

    final void drawTruck(TruckController truck, boolean braking) {
        var body = truck.body;
        var frame = new Matrix4f().translation(truck.chassisPoint(0,0,0)).rotate(body.rotation);
        box(frame,0,-.15f,0,4,.5f,1.85f,0x213341);
        box(frame,.97f,.27f,0,2.1f,.73f,1.91f,0xe87920);
        box(frame,.55f,.99f,0,1.06f,.84f,1.8f,0x173948);
        box(frame,.55f,1.45f,0,1.22f,.13f,1.96f,0xffab30);
        box(frame,-1,.04f,0,2,.24f,1.92f,0x9d4e1f);
        box(frame,-1.94f,.34f,0,.12f,.44f,1.96f,0xe87920);
        box(frame,-2.07f,-.12f,0,.17f,.18f,2,0xa1b5ba);
        box(frame,-2.12f,-.12f,0,.2f,.16f,.2f,0x10191e);
        for (int side : new int[]{-1,1}) {
            box(frame,.55f,.98f,.91f*side,.12f,.87f,.06f,0xec8823);
            box(frame,-1,.34f,.93f*side,1.9f,.45f,.09f,0xf69126);
            box(frame,-2.015f,.29f,.8f*side,.06f,.25f,.24f,braking ? 0xff3333 : 0x8c2223);
            box(frame,2.04f,.35f,.69f*side,.06f,.22f,.39f,0xffedbb);
            if (truck.loaded) {
                box(frame,-.97f,.99f,.455f*side,1.79f,1.32f,.875f,side>0 ? 0xba7b40 : 0xd99549);
                for (int band=0;band<2;band++)
                    box(frame,-1.49f+band,.99f,.455f*side,.11f,1.36f,.905f,0x463c31);
                box(frame,-.97f,.99f,.455f*side,1.82f,1.36f,.09f,0x594735);
            }
        }
        for (int i=0;i<4;i++) {
            var tire = truck.wheels[i];
            var axle = new Matrix4f().translation(truck.wheelCenter(i)).rotate(body.rotation)
                    .rotateY(i<2 ? -truck.steering() : 0).rotateZ(-tire.rotation);
            wheel(axle,tire.radius);
        }
    }

    final void wheel(Matrix4f axle, float radius) {
        for (int k=0;k<4;k++) {
            box(axle,0,0,0,2*radius,.34f,.32f,0x10171d);
            axle.rotateZ((float)Math.PI/4);
        }
        box(axle,0,0,0,.4f,.4f,.35f,0x91a9b5);
        box(axle,0,0,0,.11f,.36f,.37f,0x364150);
    }

}
