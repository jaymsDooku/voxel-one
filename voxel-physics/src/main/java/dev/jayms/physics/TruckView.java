package dev.jayms.physics;

import dev.jayms.Mesh;
import dev.jayms.ShaderProgram;
import dev.jayms.net.Blocks;
import dev.jayms.ui.Overlay;
import java.util.Locale;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Scene 5 chase camera and body-space details. All road surfaces follow their colliders. */
final class TruckView {
    private final ShaderProgram shader;
    private final Mesh cube;
    private final TruckRoute route;
    private final TruckController truck;

    TruckView(TruckRoute route, ShaderProgram shader, Mesh cube) {
        this.route = route;
        this.truck = route.truck;
        this.shader = shader;
        this.cube = cube;
    }

    Matrix4f camera() {
        var heading = truck.body.rotation.transformPositiveX(new Vector3f());
        heading.y = 0;
        if (heading.lengthSquared() < .001f) heading.set(1,0,0);
        heading.normalize();
        boolean tow = route.rig!=null;
        float side = tow ? 6 : 2;
        var eye = new Vector3f(truck.body.position).add(0,tow ? 6 : 4,0).fma(tow ? -13 : -9,heading)
                .add(-side*heading.z,0,side*heading.x);
        var target = truck.chassisPoint(0,.5f,0).fma(tow ? -1 : 4,heading);
        return new Matrix4f().lookAt(eye,target,new Vector3f(0,1,0));
    }

    private void box(Matrix4f frame, float x, float y, float z, float sx, float sy, float sz, int rgb) {
        shader.setVector3("uColor", ((rgb >> 16) & 255)/255f, ((rgb >> 8) & 255)/255f, (rgb & 255)/255f);
        shader.setMatrix4("uModel", new Matrix4f(frame).translate(x,y,z).scale(sx,sy,sz).translate(-.5f,-.5f,-.5f));
        cube.render();
    }

    void draw() {
        var world = new Matrix4f();
        box(world,48,-1.7f,-12,180,1,160,0x304c42);
        for (int i=0;i<22;i++) for (int side : new int[]{-1,1}) {
            float x = i*5-8, z = side*(12 + i%3*2);
            if (side < 0 && x > 75) continue;
            float height = 2+i%4;
            box(world,x,-.1f,z,.55f,2.2f,.55f,0x674537);
            box(world,x,height/2,z,2,height,2,0x245948);
            box(world,x,height,z,1.2f,height*.6f,1.2f,0x39735a);
        }
        for (var road : route.roads()) {
            var frame = new Matrix4f().translation(road.position).rotate(road.rotation);
            float h = road.halfSize.x;
            boolean ice = road.material == Blocks.ICE;
            int base=ice ? 0x75c8df : 0x374050;
            var weather=route.weather;
            box(frame,0,0,0,h*2,.3f,12,weather==null ? base :
                    WeatherView.cover(base,weather.surface(road.position.x,road.position.z)));
            for (int side : new int[]{-1,1}) {
                box(frame,0,.16f,5.36f*side,h*2,.02f,.13f,0xe4eced);
                for (float x=-h+1; x<h; x+=5) {
                    box(frame,x,.57f,5.8f*side,.14f,.84f,.14f,0xe8e4d6);
                    box(frame,x,.85f,5.8f*side,.16f,.18f,.16f,ice ? 0x1466c8 : 0xff7f18);
                }
            }
            for (float x=-h+1.4f; x<h-.6f; x+=4)
                box(frame,x,.16f,0,1.65f,.02f,.15f,0xffd05a);
        }
        for (int i=0;i<12;i++) for (int j=0;j<2;j++)
            box(world,90.5f+i,.02f,-49+j,1,.04f,1,(i+j)%2==0 ? 0xfffefd : 0x121b22);
        drawTruck();
        if (route.rig!=null) drawTrailer(route.rig);
    }

    private void drawTruck() {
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
            box(frame,-2.015f,.29f,.8f*side,.06f,.25f,.24f,route.braking ? 0xff3333 : 0x8c2223);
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

    private void wheel(Matrix4f axle, float radius) {
        for (int k=0;k<4;k++) {
            box(axle,0,0,0,2*radius,.34f,.32f,0x10171d);
            axle.rotateZ((float)Math.PI/4);
        }
        box(axle,0,0,0,.4f,.4f,.35f,0x91a9b5);
        box(axle,0,0,0,.11f,.36f,.37f,0x364150);
    }

    private void drawTrailer(TrailerRig rig) {
        var frame = new Matrix4f().translation(rig.trailer.position).rotate(rig.trailer.rotation);
        box(frame,0,0,0,3,.38f,1.84f,0x1f3747);
        box(frame,2,0,0,1.3f,.17f,.18f,0x718b93);
        box(frame,2.63f,0,0,.24f,.26f,.24f,rig.hitch.broken() ? 0xff3333 : 0xffbe28);
        for (int i=0;i<2;i++) {
            var axle = new Matrix4f().translation(rig.wheelCenter(i)).rotate(rig.trailer.rotation)
                    .rotateZ(-rig.wheels[i].rotation);
            wheel(axle,rig.wheels[i].radius);
        }
        var load = new Matrix4f().translation(rig.cargo.position).rotate(rig.cargo.rotation);
        box(load,0,-.4f,0,1.8f,.16f,1.56f,0xffb12a);
        box(load,0,.08f,0,1.68f,.8f,1.45f,0x2d9194);
        for (int side : new int[]{-1,1}) {
            box(load,.54f*side,.08f,0,.12f,.84f,1.49f,0x153546);
            box(frame,-1.5f,.04f,.7f*side,.05f,.17f,.28f,0xf2372a);
            if (!rig.lift.broken()) {
                float length = Math.max(.08f,.08f+rig.lift.position());
                box(frame,0,.19f+length*.5f,.55f*side,.26f,length,.26f,0xa9c3c9);
            }
        }
    }

    void hud(Overlay ui, int width, int height, boolean paused) {
        var rig = route.rig;
        ui.rectangle(0,0,width,rig==null ? 105 : 134,.025f,.055f,.09f,.97f);
        ui.text("05  /  TRUCK TEST",18,14,1.85f);
        ui.text(truck.loaded ? "LOADED   2000 kg" : "EMPTY   1200 kg",275,15,1.55f,1,.68f,.22f,1);
        ui.text(String.format(Locale.ROOT,"%+.1f km/h",truck.speed()*3.6),505,14,1.8f);
        ui.text(paused ? "PAUSED" : route.offRoad() ? "OFF ROAD    R Reset"
                : route.braking ? "BRAKING" : truck.body.position.z < -49 ? "FINISH" : "DRIVING",
                730,15,1.5f);
        ui.text("THROTTLE  Up / Down     STEER  Left / Right     BRAKE  Left Shift     C  Swap load and restart",18,45,1.23f);
        ui.text("T  Trailer    W  Weather    R  Restart    Space  Pause    F3  Diagnostics    F10  Record    1-4  Scenes",18,73,1.18f);
        if (rig!=null) {
            boolean released = rig.hitch.broken() || rig.lift.broken();
            String status = released ? "RELEASED   R  Reconnect" : "L  Lift    B  Overload";
            ui.text(String.format(Locale.ROOT,"%s    Hitch  %+.1f deg    Lift  %.2f / %.2f m    Work  %.2f kJ",
                    status,Math.toDegrees(rig.hitch.position()),rig.lift.position(),rig.lift.target(),rig.workJ/1000),
                    18,101,1.24f,1,released ? .3f : .78f,.32f,1);
        }
        if (route.weather!=null) {
            var p=truck.body.position;
            var cover=route.weather.surface(p.x,p.z);
            ui.rectangle(0,height-96,width,29,.025f,.055f,.09f,.97f);
            ui.text(String.format(Locale.ROOT,"Weather %.1f s   Snow %.0f%%   Ice %.0f%%   Surface grip %.0f%%   W Start / clear",
                    route.weather.tick/120.,100*cover.snow(),100*cover.ice(),100*cover.traction()),
                    18,height-90,1.2f,.65f,.92f,1,1);
        }
        ui.rectangle(0,height-67,width,67,.025f,.055f,.09f,.97f);
        for (int i=0;i<4;i++) {
            var wheel = truck.wheels[i];
            String road = wheel.normalForce==0 ? "AIR" : truck.surface[i]==Blocks.ICE ? "ICE" : "ASPHALT";
            float x = 18+i*width/4f;
            String label = (i<2 ? "F" : "R") + (i%2==0 ? "L" : "R");
            ui.text(String.format(Locale.ROOT,"%s  %s  %.0f mm", label, road, wheel.compression*1000),
                    x,height-54,1.28f,.53f,.91f,1,1);
            ui.text(String.format(Locale.ROOT,"Slip %+.1f m/s   %.1f kN",wheel.slipSpeed,wheel.grip/1000),
                    x,height-29,1.1f);
        }
    }
}
