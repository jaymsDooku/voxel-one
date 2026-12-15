package dev.jayms.physics;

import dev.jayms.physics.PhysicalMaterials.Material;
import dev.jayms.physics.PhysicalMaterials.Solid;

/** One timber sample below two equal heat-capacity gas layers. Units are kg, K and J. */
public final class TimberFire {
    static final double IGNITION_K=560, MAX_K=1473.15, FUEL_J_KG=12e6, OXYGEN_RATIO=1.4;
    static final double INITIAL_OXYGEN=.28;
    private static final double RESIDUE=.2, SMOKE=.12;
    private final Solid initial;
    private final double initialFuel;
    private double fuel, residue, consumedOxygen, releasedJ, heaterJ;
    private double oxygenIn, oxygenOut, ventSmoke, ventGas, ventJ;
    private final double initialJ;
    private boolean burning;
    public final ThermalBody timber;
    public final Layer lower=new Layer(), upper=new Layer();

    public static final class Layer {
        public final ThermalBody air=ThermalBody.gas(1.2,ThermalBody.AMBIENT_K);
        private double oxygen=INITIAL_OXYGEN, smoke, products;
        public double oxygenKg() { return oxygen; }
        public double smokeKg() { return smoke; }
        public double otherProductsKg() { return products; }
    }

    public TimberFire(Solid timber, double kelvin) {
        initial=timber;
        this.timber=ThermalBody.solid(timber,kelvin);
        initialJ=this.timber.joules();
        initialFuel=fuel=timber.massKg()*(1.0-timber.material().moisture());
        residue=timber.massKg()-fuel;
    }

    public boolean burning() { return burning; }
    public double fuelKg() { return fuel; }
    public double residueKg() { return residue; }
    public double burnedKg() { return initialFuel-fuel; }
    public double smokeKg() { return lower.smoke+upper.smoke+ventSmoke; }
    public double consumedOxygenKg() { return consumedOxygen; }
    public double combustionJ() { return releasedJ; }
    public double heaterJ() { return heaterJ; }
    public double ventJ() { return ventJ; }
    public double storedChangeJ() { return timber.joules()+lower.air.joules()+upper.air.joules()-initialJ; }

    public double oxygenErrorKg() {
        return lower.oxygen+upper.oxygen+consumedOxygen+oxygenOut-oxygenIn-2*INITIAL_OXYGEN;
    }

    public double reactionErrorKg() {
        return fuel+residue+smokeKg()+lower.products+upper.products+ventGas-initial.massKg()-consumedOxygen;
    }

    /** Temperature softening is reversible. Lost section from burnt fuel is permanent. */
    public double strengthFraction() {
        double hot=Math.max(0,timber.kelvin()-373.15);
        double unburned=initialFuel==0 ? 1 : fuel/initialFuel;
        return Math.max(.05,(1-.0016*hot)*unburned);
    }

    /** A local copy for StructuralLoads. Keep the original section and account for lost mass. */
    public Solid remainingSolid() {
        Material m=initial.material();
        return new Solid(new Material(m.name(),(float)((fuel+residue)/initial.volumeM3()),
                m.friction(),m.restitution(),limit(m.strengthPa()),m.specificHeatJPerKgK(),m.moisture(),
                limit(m.compressionPa()),limit(m.tensionPa()),limit(m.shearPa()),limit(m.bendingPa())),
                initial.volumeM3());
    }

    private float limit(float pa) { return Math.max(1,(float)(pa*strengthFraction())); }

    public void step(double dt, double heaterW, boolean passage, boolean vent) {
        if (!(dt>0 && dt<=.25 && heaterW>=0) || !Double.isFinite(heaterW))
            throw new IllegalArgumentException("Invalid fire step");
        heaterJ+=timber.supply(heaterW*dt,MAX_K);
        timber.conductTo(lower.air,130,dt);
        burning=false;
        if (timber.kelvin()>=IGNITION_K) burn(dt);
        if (passage) convect(dt);
        if (vent) ventilate(Math.min(1,1.5*dt));
    }

    private void burn(double dt) {
        double amount=Math.min(.06*dt,Math.min(fuel,lower.oxygen/OXYGEN_RATIO));
        // Restrict the reaction before consuming either reactant. No heat is clipped away.
        double woodRoom=(MAX_K-timber.kelvin())*timber.kg()*initial.material().specificHeatJPerKgK();
        double airRoom=(MAX_K-lower.air.kelvin())*lower.air.kg()*1000;
        amount=Math.min(amount,Math.min(woodRoom/.3,airRoom/.7)/FUEL_J_KG);
        if (amount<=0) return;
        burning=true;
        double oxygen=Math.min(lower.oxygen,amount*OXYGEN_RATIO);
        fuel-=amount;
        lower.oxygen-=oxygen;
        consumedOxygen+=oxygen;
        residue+=amount*RESIDUE;
        lower.smoke+=amount*SMOKE;
        lower.products+=amount*(1+OXYGEN_RATIO-RESIDUE-SMOKE);
        double energy=amount*FUEL_J_KG;
        releasedJ+=energy;
        timber.supply(.3*energy,MAX_K);
        lower.air.supply(.7*energy,MAX_K);
    }

    private void convect(double dt) {
        double rise=Math.max(0,lower.air.kelvin()-upper.air.kelvin());
        double fraction=Math.min(.5,dt*Math.min(6,rise/35));
        lower.air.mixGas(upper.air,fraction);
        double oxygen=fraction*(lower.oxygen-upper.oxygen);
        double smoke=fraction*(lower.smoke-upper.smoke);
        double products=fraction*(lower.products-upper.products);
        lower.oxygen-=oxygen;
        upper.oxygen+=oxygen;
        lower.smoke-=smoke;
        upper.smoke+=smoke;
        lower.products-=products;
        upper.products+=products;
    }

    private void ventilate(double fraction) {
        double q=upper.air.joules()*fraction;
        ventJ-=upper.air.supply(-q,ThermalBody.AMBIENT_K);
        oxygenIn+=INITIAL_OXYGEN*fraction;
        oxygenOut+=upper.oxygen*fraction;
        upper.oxygen+=(INITIAL_OXYGEN-upper.oxygen)*fraction;
        ventSmoke+=upper.smoke*fraction;
        ventGas+=upper.products*fraction;
        upper.smoke*=1-fraction;
        upper.products*=1-fraction;
    }
}
