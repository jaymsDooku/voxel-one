package dev.jayms.physics;

import java.util.Arrays;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** Opt-in warmed tick latencies. Same hydraulic, thermal and rigid-body world in each mode. */
class StormBenchmark {
    @Test void compare() throws Exception {
        int ticks=1440, runs=5;
        long[][] samples=new long[3][ticks*runs];
        for (int round=-3;round<runs;round++) for(int j=0;j<3;j++) {
            int mode=(round+j+3)%3;
            try(var s=new StormRun(mode==2)) {
                for(int i=0;i<ticks;i++) {
                    long start=System.nanoTime();
                    if (mode==0) s.step(PhysicsClock.DT,0,null,i);
                    else s.step(PhysicsClock.DT,null,i);
                    long elapsed=System.nanoTime()-start;
                    if (round>=0) samples[mode][round*ticks+i]=elapsed;
                }
            }
        }
        for (int mode=0;mode<3;mode++) {
            var times=samples[mode];
            Arrays.sort(times);
            System.out.printf(Locale.ROOT,"storm mode=%d ticks=%d p50_ns=%d p95_ns=%d%n",mode,times.length,
                    times[times.length/2-1],times[times.length*95/100-1]);
        }
    }
}
