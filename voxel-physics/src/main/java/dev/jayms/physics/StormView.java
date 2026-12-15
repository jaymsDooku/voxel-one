package dev.jayms.physics;

import dev.jayms.ui.Overlay;
import java.util.Locale;

/** Cutaway at world scale. The catchment and pipe are schematic. */
final class StormView {
    private final WaterView view;
    private final StormRun run;
    private final boolean pumped;
    private final float time;

    StormView(WaterView view,StormRun run) {
        this.view=view;
        this.run=run;
        pumped=run.drain.network.pumpRate()>0;
        time=(float)run.elapsed();
    }

    void draw() {
        view.box(10,.5f,6,12,1,8,0x435366);
        view.box(8,2.55f,6,.22f,3.1f,8,0x9aabb1);
        view.box(12,2.5f,2.7f,8,3,.4f,0xb6c1bf);
        view.box(12,4.16f,2.7f,8.4f,.32f,.6f,0x613729);
        for(int x=9;x<=13;x+=2) view.box(x,2.85f,2.95f,1.32f,1.36f,.1f,0x1c3c55);
        for(int z=0;z<run.river.height;z++) for(int x=0;x<run.river.width;x++) {
            float depth=run.river.depth[z*run.river.width+x];
            view.box(x+16.5f,depth/2,z+3.5f,.99f,depth,.99f,0x2699b2);
            for(int y=0;y<run.building.ny;y++) {
                float h=run.building.water[run.building.index(x,y,z)];
                if(h>.001f) view.box(x+8.5f,1+y+h/2,z+3.5f,.99f,h,.99f,0x2b86c4);
            }
        }
        view.box(15.5f,1.5f,2.5f,1,1,1,0x785635);
        float footing=(float)Math.max(0,1-run.erodedKg()/StormRun.FAILURE_KG);
        if (footing>0) view.box(15.5f,1.5f,9.5f,footing,1,1,0xb17b42);
        for (int i=1;i<run.physics.bodies.size();i++) {
            var body=run.physics.bodies.get(i);
            for (int j=0;j<body.boxCount();j++) {
                var p=body.box(j).position;
                view.box(p.x,p.y,p.z,.96f,.96f,.96f,body.inverseMass==0 ? 0xab5631 : 0xe43623);
            }
        }
        pair(5.5f,run.dry);
        pair(14.8f,run.exposed);
        catchment();
    }

    private void pair(float x, StormRun.FirePair pair) {
        // The higher piece is the ignition source, the lower piece its neighbour.
        view.box(x,2.7f,4.6f,2,.32f,1.3f,0x7a442a);
        view.plume(x,2.86f,4.6f,pair.source,time);
        view.box(x,1.17f,5.7f,2,.34f,1,0xb27640);
        view.plume(x,1.34f,5.7f,pair.neighbor,time);
    }

    private void catchment() {
        view.box(26,.8f,6,4,1.6f,6,0x935e35);
        view.box(26,1.63f,6,4,.14f,6,0x789f54);
        float pond=(float)run.drain.pond();
        if (pond>.01f) view.box(26,1.71f+pond*.12f,6,3.9f,pond*.24f,5.9f,0x5296bb);
        if (time<StormRun.DURATION) for (int i=0;i<84;i++) {
            float phase=(time*1.4f+i*.391f)%1;
            view.box(24.1f+(i*17%37)*.1f,7-phase*5,3.2f+(i*13%56)*.1f,.04f,.45f,.04f,0x91deff);
        }
        if (pumped) {
            view.box(26,2.13f,8,.96f,1,.96f,0xe7a123);
            view.box(26,1.8f,10.2f,.55f,.55f,4,0x687782);
            view.box(24.5f,1.8f,12,3.55f,.55f,.55f,0x687782);
            for (int i=0;i<4;i++) view.box(26,1.8f,9+i,.64f,.64f,.15f,0xf8c047);
            if (run.drain.outflow()>0) view.box(23,.9f,12,.5f,1.8f,.5f,0x5ebce4);
            view.box(23,0,12,2.2f,.18f,1.5f,0x405268);
        }
    }

    void hud(Overlay ui,int width,int height,boolean paused) {
        var d=run.drain;
        ui.text(String.format(Locale.ROOT,"STORM   %s    %.1f s    %s",pumped ? "PUMP + PIPE" : "NO DRAIN",
                time,paused ? "PAUSED" : time<StormRun.DURATION ? "RAIN" : "AFTER RAIN"),365,18,1.45f,1,.76f,.36f,1);
        ui.text("S Storm    A Drained storm    R Water lab    Space Pause    F10 Record    F3 Diagnostics",18,70,1.2f);
        ui.rectangle(0,height-103,width,103,.04f,.06f,.09f,.95f);
        ui.text(String.format(Locale.ROOT,"Inside %.2f m   Peak %.2f m   Footing %s   Dry neighbour %.0f C   Inside %.0f C",
                run.depth(),run.peakDepth(),run.detached()>0 ? "LOST" : "HELD",
                run.dry.neighbor.timber.kelvin()-273.15,run.exposed.neighbor.timber.kelvin()-273.15),
                18,height-90,1.32f,1,.78f,.32f,1);
        ui.text(String.format(Locale.ROOT,"Rain %.1f m3   Soil %.1f   Pond %.1f   Pipe %.1f   Outfall %.1f   Balance %+.6f m3",
                d.rain(),d.infiltration(),d.pond(),d.pipe(),d.discharged(),run.waterError()),18,height-59,1.25f);
        ui.text(String.format(Locale.ROOT,"Scour %.1f kg   Suspended %.1f   Deposited %.1f   Exported %.1f   Heat error %+.2e J",
                run.erodedKg(),run.suspendedKg(),run.depositedKg(),d.exportedKg(),run.heatErrorJ()),18,height-30,1.21f,.6f,.9f,1,1);
    }
}
