package dev.jayms.physics;

import dev.jayms.net.Blocks;

/** Scene 3 calorimetry. Advance exactly once immediately after WaterCoupler.step. */
public final class FloodThermal {
    public record Energy(double storedChangeJ, double heatersJ, double combustionJ,
                         double chillerJ, double ventJ) {
        public double errorJ() { return storedChangeJ-heatersJ-combustionJ+chillerJ+ventJ; }
    }
    public enum Cycle { IDLE, FREEZE, THAW }
    public final TimberFire dry, exposed;
    public final ThermalBody basin, channel;
    public final ThermalBody sample=ThermalBody.water(1,ThermalBody.AMBIENT_K);
    private final double waterKg;
    private final WaterCoupler water;
    private final FluidGrid grid;
    private final int contact;
    private double elapsed, heaterJ, chillerJ, toWaterJ;
    private Cycle cycle=Cycle.IDLE;

    public FloodThermal(FluidGrid grid, WaterCoupler water, PhysicalMaterials materials) {
        this.water=water;
        this.grid=grid;
        var totals=water.totals();
        basin=ThermalBody.water((totals.basin()+totals.retained())*1000,ThermalBody.AMBIENT_K);
        channel=ThermalBody.water(totals.channel()*1000,ThermalBody.AMBIENT_K);
        waterKg=basin.kg()+channel.kg()+sample.kg();
        contact=grid.index(11,2,3);
        var wood=materials.resolve(Blocks.PLANKS,null).material();
        var timber=new PhysicalMaterials.Solid(wood,.01f);
        dry=new TimberFire(timber,610);
        exposed=new TimberFire(timber,610);
    }

    public void toggleCycle() { cycle=cycle==Cycle.FREEZE ? Cycle.THAW : Cycle.FREEZE; }
    public Cycle cycle() { return cycle; }
    public double toWaterJ() { return toWaterJ; }
    public double waterErrorKg() { return basin.kg()+channel.kg()+sample.kg()-waterKg; }

    public Energy energy() {
        double stored=basin.joules()+channel.joules()+sample.joules()+dry.storedChangeJ()+exposed.storedChangeJ();
        return new Energy(stored,heaterJ+dry.heaterJ()+exposed.heaterJ(),
                dry.combustionJ()+exposed.combustionJ(),chillerJ,dry.ventJ()+exposed.ventJ());
    }

    public void step(double dt) {
        if (!(dt>0 && dt<=.25)) throw new IllegalArgumentException("Invalid thermal step");
        for (var transfer:water.ledger()) {
            double kg=1000*transfer.toBasin();
            if (kg>0) channel.pourInto(basin,kg);
            else basin.pourInto(channel,-kg);
        }
        double power=60_000*Math.min(1,Math.max(0,(6-elapsed)/dt));
        elapsed+=dt;
        dry.step(dt,power,true,true);
        exposed.step(dt,power,true,true);
        double contactFraction=Math.max(0,Math.min(1,(grid.water[contact]-.02)/.1));
        toWaterJ+=exposed.timber.conductTo(basin,18_000*contactFraction,dt);
        if (cycle==Cycle.FREEZE) chillerJ-=sample.supply(-200_000*dt,263.15);
        if (cycle==Cycle.THAW) heaterJ+=sample.supply(200_000*dt,ThermalBody.AMBIENT_K);
    }
}
