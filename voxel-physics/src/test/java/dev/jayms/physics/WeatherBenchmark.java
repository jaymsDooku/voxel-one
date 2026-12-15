package dev.jayms.physics;

import java.util.Arrays;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** Opt-in wind rig and six stationary suspension queries, excluding world stepping and rendering. */
class WeatherBenchmark {
    @Test void calmAndActive() {
        int ticks=RegionalWeather.TICKS;
        long[][] samples=new long[2][9];
        var field=new RegionalWeather(RegionalWeather.LAB_SEED);
        for(int round=-5;round<9;round++) for(int j=0;j<2;j++) {
            int mode=(round+j)&1;
            var rig=new WindRig();
            var route=new TruckRoute(true,true);
            long start=System.nanoTime();
            for(int i=1;i<=ticks;i++) {
                var frame=mode==1 ? field.frame(i) : null;
                rig.step(PhysicsClock.DT,true,frame,null);
                route.truck.body.force.zero();
                route.truck.body.torque.zero();
                route.rig.trailer.force.zero();
                route.rig.trailer.torque.zero();
                route.truck.apply(route.physics,PhysicsClock.DT,.5f,0,0,frame);
                route.rig.apply(route.physics,PhysicsClock.DT,frame);
            }
            long elapsed=System.nanoTime()-start;
            if(round>=0) samples[mode][round]=elapsed/ticks;
        }
        for(int mode=0;mode<2;mode++) {
            Arrays.sort(samples[mode]);
            System.out.printf(Locale.ROOT,"weather=%b ticks=%d median_ns_per_tick=%d%n",mode==1,ticks,samples[mode][4]);
        }
    }
}
