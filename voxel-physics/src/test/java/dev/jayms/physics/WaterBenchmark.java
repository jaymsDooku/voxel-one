package dev.jayms.physics;

import java.util.Arrays;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** Opt-in fluid-only comparison, excluding world stepping, setup, rendering and HUD. */
class WaterBenchmark {
    private static final int TICKS = 360;

    @Test void coupledCost() throws Exception {
        long[][] nanos=new long[2][7];
        for (int round=-3;round<7;round++) for (int j=0;j<2;j++) {
            int mode=(round+j)&1;
            try (var scene=new PhysicsScene()) {
                scene.water.open=true;
                long start=System.nanoTime();
                for (int i=0;i<TICKS;i++) {
                    if (i==180) scene.toggleChannel();
                    if (mode==1) {
                        scene.boat.force.zero();
                        scene.boat.torque.zero();
                        scene.water.step(PhysicsClock.DT,scene.boat,1000,24);
                    } else {
                        scene.fluid.step(PhysicsClock.DT);
                        scene.shallow.step(PhysicsClock.DT);
                    }
                }
                long elapsed=System.nanoTime()-start;
                if (round>=0) nanos[mode][round]=elapsed/TICKS;
            }
        }
        for (int i=0;i<2;i++) {
            Arrays.sort(nanos[i]);
            System.out.printf(Locale.ROOT,"water coupled=%b ticks=%d median_ns_per_tick=%d%n",
                    i==1,TICKS,nanos[i][3]);
        }
    }
}
