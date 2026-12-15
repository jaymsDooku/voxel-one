package dev.jayms.physics;

/** Lumped sensible heat, optionally with water's latent heat of fusion. Energy is relative to 20 C. */
public final class ThermalBody {
    public static final double AMBIENT_K=293.15, MELT_K=273.15, FUSION_J_KG=334_000;
    private static final double ICE_CP=2100, WATER_CP=4180;
    private static final double MELT_LIQUID=(MELT_K-AMBIENT_K)*WATER_CP;
    private static final double MELT_ICE=MELT_LIQUID-FUSION_J_KG;
    private final boolean water;
    private final double specificHeat;
    private double kg, joules;

    private ThermalBody(double kg, double cp, double kelvin, boolean water) {
        if (!((kg>0 || water && kg==0) && cp>0 && kelvin>=0) || !Double.isFinite(kg*cp*(kelvin+1)))
            throw new IllegalArgumentException("Invalid thermal body");
        this.kg=kg;
        this.water=water;
        specificHeat=cp;
        joules=energyAt(kelvin);
    }

    public static ThermalBody solid(PhysicalMaterials.Solid solid, double kelvin) {
        return new ThermalBody(solid.massKg(),solid.material().specificHeatJPerKgK(),kelvin,false);
    }

    public static ThermalBody gas(double kg, double kelvin) {
        return new ThermalBody(kg,1000,kelvin,false);
    }

    public static ThermalBody water(double kg, double kelvin) {
        return new ThermalBody(kg,WATER_CP,kelvin,true);
    }

    public double kg() { return kg; }
    public double joules() { return joules; }

    public double kelvin() {
        if (kg==0) return AMBIENT_K;
        double specific=joules/kg;
        if (!water || specific>MELT_LIQUID) return AMBIENT_K+specific/specificHeat;
        if (specific>=MELT_ICE) return MELT_K;
        return MELT_K+(specific-MELT_ICE)/ICE_CP;
    }

    public double iceKg() {
        return water ? Math.max(0,Math.min(kg,(kg*MELT_LIQUID-joules)/FUSION_J_KG)) : 0;
    }

    private double energyAt(double kelvin) {
        if (water && kelvin<MELT_K) return kg*(MELT_ICE+(kelvin-MELT_K)*ICE_CP);
        return kg*specificHeat*(kelvin-AMBIENT_K);
    }

    /** Return actual signed heat exchanged with a temperature-limited source or sink. */
    public double supply(double requestedJ, double targetK) {
        if (!Double.isFinite(requestedJ) || !Double.isFinite(targetK) || targetK<0)
            throw new IllegalArgumentException("Invalid heat source");
        double gap=energyAt(targetK)-joules;
        double accepted=requestedJ>0 ? Math.min(requestedJ,Math.max(0,gap))
                : Math.max(requestedJ,Math.min(0,gap));
        joules+=accepted;
        return accepted;
    }

    // Use the smaller heat capacity across the phase boundary to avoid crossing equilibrium.
    private double minCapacity() { return kg*(water ? ICE_CP : specificHeat); }

    public double conductTo(ThermalBody other, double wattsPerK, double seconds) {
        if (!(wattsPerK>=0 && seconds>=0) || !Double.isFinite(wattsPerK*seconds))
            throw new IllegalArgumentException("Invalid conductance or time");
        double limit=1/(1/minCapacity()+1/other.minCapacity());
        double q=(kelvin()-other.kelvin())*Math.min(wattsPerK*seconds,limit);
        joules-=q;
        other.joules+=q;
        return q;
    }

    /** Advection between well-mixed liquid reservoirs. Ice is confined to sealed samples. */
    void pourInto(ThermalBody other, double amountKg) {
        if (!water || !other.water || !(amountKg>=0 && amountKg<=kg) || iceKg()>0 || other.iceKg()>0)
            throw new IllegalArgumentException("Invalid water transfer");
        if (amountKg==0) return;
        double q=joules*(amountKg/kg);
        joules-=q;
        kg-=amountKg;
        other.kg+=amountKg;
        other.joules+=q;
    }

    /** Equal-mass exchange between gas layers. */
    void mixGas(ThermalBody other, double fraction) {
        double q=(joules-other.joules)*fraction;
        joules-=q;
        other.joules+=q;
    }
}
