package dev.jayms.physics;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Explicit scene 6 comparison, excluding reset, hashing, rendering and observers. */
class CrossingBenchmark {
    @Test void compare() throws Exception {
        String[] trials = {"empty","overloaded","reinforced","bypass"};
        int ticks = CrossingInputs.TICKS;
        long[][] time = new long[trials.length][ticks*5];
        for (int round=-2; round<5; round++) for (int j=0; j<trials.length; j++) {
            int i = Math.floorMod(j+round,trials.length);
            var mode = i==3 ? Crossing.Mode.OVERLOADED : Crossing.Mode.values()[i];
            try (var c = new Crossing(mode,false,i!=3)) {
                for (int t=0; t<ticks; t++) {
                    long before = System.nanoTime();
                    c.step(0,0,null);
                    long elapsed = System.nanoTime()-before;
                    if (round>=0) time[i][round*ticks+t] = elapsed;
                }
                if (round==4) CrossingReplay.report(c,CrossingReplay.hash(c));
            }
        }
        for (int i=0; i<trials.length; i++) {
            long[] sample = time[i];
            Arrays.sort(sample);
            System.out.printf("crossing=%s n=%d p50_ns=%d p95_ns=%d p99_ns=%d%n",trials[i],sample.length,
                    sample[sample.length/2-1],sample[sample.length*95/100-1],sample[sample.length*99/100-1]);
        }
    }
}
