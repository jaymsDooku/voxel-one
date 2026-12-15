package dev.jayms;

import dev.jayms.net.city.*;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in timings with one fixed itinerary. Use -Dtest=RoadWearBenchmark. */
class RoadWearBenchmark {
    @Test void compare() throws Exception {
        var dry=RoadWearTest.city(new CityTestFixtures.Ground());
        var wet=RoadWearTest.city(new CityTestFixtures.Ground());
        RoadWearTest.advance(wet,63);
        var clear=new RoadWearTest.Bus(dry,true);
        var storm=new RoadWearTest.Bus(wet,true);
        for(var b : List.of(clear,storm))
            b.city.economy.resources.add(0,b.provider,IndustrialProgression.FUEL,32 * CityMaterials.UNIT);
        var samples=new long[2][100];
        for(int i=-40;i<100;i++) for(int j=0;j<2;j++) {
            var b=j==0 ? clear : storm;
            long start=System.nanoTime();
            float distance=b.trip();
            long elapsed=System.nanoTime()-start;
            assertTrue(distance>6 && b.fuel()>0);
            if(i>=0) samples[j][i]=elapsed;
        }
        report("dry route",samples[0]);
        report("wet route",samples[1]);
        var f=wet.frame();
        System.out.printf("roads=%d stored=%d%n",f.roads().size(),f.wear().cells().size());
        for(int version=17;version<=18;version++) {
            var encode=new long[100];
            var decode=new long[100];
            int size=0;
            for(int i=-40;i<100;i++) {
                long start=System.nanoTime();
                var bytes=new ByteArrayOutputStream();
                f.write(new DataOutputStream(bytes),version);
                var data=bytes.toByteArray();
                long written=System.nanoTime();
                var read=CityFrame.read(new DataInputStream(new ByteArrayInputStream(data)),version);
                long done=System.nanoTime();
                size=data.length;
                if(i>=0) {
                    encode[i]=written-start;
                    decode[i]=done-written;
                }
                assertEquals(f.roads(),read.roads());
                if(version==18) assertEquals(f.wear(),read.wear());
            }
            System.out.printf("v%d bytes=%d%n",version,size);
            report("encode",encode);
            report("decode",decode);
        }
    }

    static void report(String label,long[] times) {
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,"%s p50=%.3f ms p95=%.3f ms%n",label,times[49]/1e6,times[94]/1e6);
    }
}
