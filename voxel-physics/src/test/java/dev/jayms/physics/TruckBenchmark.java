package dev.jayms.physics;

import java.util.Arrays;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** Opt-in headless route comparison. No timing thresholds. */
class TruckBenchmark {
    private static final int TICKS = 360;

    @Test void warmedRoute() {
        long[][] nanos = new long[2][7];
        for (int round=-3;round<7;round++) for (int j=0;j<2;j++) {
            int load = (round+j) & 1;
            var route = new TruckRoute(load==1);
            long start = System.nanoTime();
            for (int i=0;i<TICKS;i++) route.step(PhysicsClock.DT,1,0,0,null,i);
            long elapsed = System.nanoTime()-start;
            if (round>=0) nanos[load][round] = elapsed / TICKS;
        }
        for (int i=0;i<2;i++) {
            Arrays.sort(nanos[i]);
            System.out.printf(Locale.ROOT,"truck loaded=%b ticks=%d median_ns_per_tick=%d%n",
                    i==1,TICKS,nanos[i][3]);
        }
    }
}
