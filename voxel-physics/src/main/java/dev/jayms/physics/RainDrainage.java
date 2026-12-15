package dev.jayms.physics;

/** Lumped upstream catchment. Volumes in m³, rates in m³/s and dry sediment in kg. */
public final class RainDrainage {
    public record Network(double pumpRate, double pipeCapacity, double outfallRate) {
        public static final Network NONE=new Network(0,0,0);
        public static final Network INSTALLED=new Network(20,4,18);
        public Network {
            if (!(pumpRate>=0 && pipeCapacity>=0 && outfallRate>=0)
                    || !Double.isFinite(pumpRate+pipeCapacity+outfallRate))
                throw new IllegalArgumentException("Invalid drain");
        }
    }

    public static final double SOIL_CAPACITY=12, INITIAL_SOIL_KG=40;
    public final Network network;
    private double rain, infiltration, pond, pipe, discharged, runoff;
    private double ground=INITIAL_SOIL_KG, suspended, inPipe, deposited, exported;
    private double pumped, outflow;

    public RainDrainage(Network network) { this.network=network; }

    public double rain() { return rain; }
    public double infiltration() { return infiltration; }
    public double pond() { return pond; }
    public double pipe() { return pipe; }
    public double discharged() { return discharged; }
    public double runoff() { return runoff; }
    public double groundKg() { return ground; }
    public double suspendedKg() { return suspended+inPipe; }
    public double depositedKg() { return deposited; }
    public double exportedKg() { return exported; }
    public double pumped() { return pumped; }
    public double outflow() { return outflow; }
    public double stored() { return infiltration+pond+pipe; }

    /** Age stored pipe water before pumping. A backed-up pipe restricts the pump. */
    public void step(double dt, double rainM3) {
        if (!(dt>0 && dt<=.25 && rainM3>=0 && Double.isFinite(rainM3)))
            throw new IllegalArgumentException("Invalid storm input");
        rain+=rainM3;
        pond+=rainM3;
        double soak=Math.min(pond,Math.min(2.5*dt,SOIL_CAPACITY-infiltration));
        pond-=soak;
        infiltration+=soak;
        double erosion=Math.min(ground,.15*Math.max(0,rainM3-soak));
        ground-=erosion;
        suspended+=erosion;

        outflow=Math.min(pipe,network.outfallRate*dt);
        double carried=portion(inPipe,outflow,pipe);
        exported+=carried;
        inPipe-=carried;
        discharged+=outflow;
        pipe-=outflow;

        pumped=Math.min(pond,Math.min(network.pumpRate*dt,Math.max(0,network.pipeCapacity-pipe)));
        carried=portion(suspended,pumped,pond);
        suspended-=carried;
        inPipe+=carried;
        pond-=pumped;
        pipe+=pumped;
        double settle=pond==0 ? suspended : suspended*.08*dt;
        suspended-=settle;
        deposited+=settle;
    }

    public double overflow(double dt) { return Math.min(22*dt,Math.max(0,pond-1)); }

    /** Debit accepted runoff only. The same fraction of suspended material follows the water. */
    public double release(double volume) {
        if (!(volume>=0 && volume<=pond)) throw new IllegalArgumentException("Runoff exceeds pond");
        double carried=portion(suspended,volume,pond);
        pond-=volume;
        suspended-=carried;
        runoff+=volume;
        return carried;
    }

    static double portion(double kg,double transfer,double volume) {
        return volume>0 ? kg*Math.min(1,transfer/volume) : 0;
    }
}
