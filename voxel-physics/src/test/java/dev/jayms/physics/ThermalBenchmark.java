package dev.jayms.physics;

import java.util.Arrays;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** Opt-in comparison on the same hydraulic path, with the float held stationary. */
class ThermalBenchmark {
    @Test void addedCost() throws Exception {
        long[][] nanos=new long[2][15];
        long[] thermal=new long[15];
        int ticks=1440;
        for (int round=-9;round<15;round++) for (int j=0;j<2;j++) {
            int mode=(round+j)&1;
            try (var scene=new PhysicsScene()) {
                long start=System.nanoTime(), heat=0;
                for (int i=0;i<ticks;i++) {
                    if (i==240) scene.water.open=true;
                    if (i==840) scene.toggleChannel();
                    if (i==1200) scene.water.open=false;
                    if (i%360==0) scene.thermal.toggleCycle();
                    scene.boat.force.zero();
                    scene.boat.torque.zero();
                    scene.water.step(PhysicsClock.DT,scene.boat,1000,24);
                    if (mode==1) {
                        long begin=System.nanoTime();
                        scene.thermal.step(PhysicsClock.DT);
                        heat+=System.nanoTime()-begin;
                    }
                }
                long elapsed=System.nanoTime()-start;
                if (round>=0) {
                    nanos[mode][round]=elapsed/ticks;
                    if (mode==1) thermal[round]=heat/ticks;
                }
            }
        }
        for (int i=0;i<2;i++) {
            Arrays.sort(nanos[i]);
            System.out.printf(Locale.ROOT,"thermal=%b ticks=%d median_ns_per_tick=%d%n",i==1,ticks,nanos[i][7]);
        }
        Arrays.sort(thermal);
        System.out.println("thermal only median_ns_per_tick="+thermal[7]);
    }
}
