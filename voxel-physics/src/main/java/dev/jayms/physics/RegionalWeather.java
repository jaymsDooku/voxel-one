package dev.jayms.physics;

import org.joml.Vector3f;

/** Seeded, continuous front. Sampling never advances time or consumes random numbers. */
public final class RegionalWeather {
    public static final long LAB_SEED=203;
    public static final int TICKS=1020;
    private static final int LAG=60;
    private static final Phase[] PROFILE=profile();
    private final double phaseX, phaseZ;

    public record Surface(float snow, float ice, float kelvin) {
        /** Multiplicative loss preserves the substrate's dry coefficient. */
        public float traction() { return (1-.42f*snow)*(1-.72f*ice); }
    }

    public RegionalWeather(long seed) {
        var random=new java.util.SplittableRandom(seed);
        phaseX=random.nextDouble(2*Math.PI);
        phaseZ=random.nextDouble(2*Math.PI);
    }

    private record Phase(double snow, double ice, double kelvin) {}

    // One kg/m² water film, plus a separate one kg/m² snowfall pulse at -10 C.
    // Precompute enthalpy once, then offset this thermal history by regional arrival time.
    private static Phase[] profile() {
        var result=new Phase[TICKS+1];
        var film=ThermalBody.water(1,278.15);
        var snow=ThermalBody.water(1,263.15);
        for (int i=0;i<=TICKS;i++) {
            if (i>240 && i<=480) film.supply(-210_000.0/120,263.15);
            if (i>720) film.supply(210_000.0/120,278.15);
            if (i>480) snow.supply(240_000.0/120,278.15);
            result[i]=new Phase(smooth(i/180.0)*snow.iceKg(),film.iceKg(),film.kelvin());
        }
        return result;
    }

    private static double smooth(double alpha) {
        double x=Math.max(0,Math.min(1,alpha));
        return x*x*(3-2*x);
    }

    public Frame frame(long tick) {
        if (tick<0) throw new IllegalArgumentException("Negative weather tick");
        return new Frame(Math.min(tick,TICKS));
    }

    public final class Frame {
        public final long tick;
        private Frame(long tick) { this.tick=tick; }

        private double region(float x,float z) {
            return .5+.25*Math.sin(x*.112+z*.067+phaseX)+.25*Math.cos(z*.155-x*.045+phaseZ);
        }

        public Surface surface(float x,float z) {
            double r=region(x,z);
            double local=Math.max(0,tick-LAG*r);
            int i=(int)local;
            var a=PROFILE[i];
            var b=PROFILE[Math.min(TICKS,i+1)];
            double f=local-i;
            return new Surface((float)((a.snow+f*(b.snow-a.snow))*(.65+.35*r)),
                    (float)(a.ice+f*(b.ice-a.ice)),(float)(a.kelvin+f*(b.kelvin-a.kelvin)));
        }

        public Vector3f wind(Vector3f position) {
            double r=region(position.x,position.z);
            double seconds=(tick-LAG*r)/120;
            double speed=smooth(seconds/.75)*smooth((4-seconds)/1.25)*(8+4*r+2*Math.sin(5*seconds+phaseZ));
            double angle=phaseX+.4*seconds+.12*position.x-.06*position.z;
            return new Vector3f((float)(speed*.45*Math.cos(angle)),0,(float)speed);
        }
    }
}
