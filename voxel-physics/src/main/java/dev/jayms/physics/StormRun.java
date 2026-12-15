package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.physics.VoxelStructures.Cell;
import java.util.Arrays;
import org.joml.Vector3f;

/** Isolated scene 3 storm. A six-metre opening connects the channel to the building. */
public final class StormRun implements AutoCloseable {
    public static final double DURATION=8, RATE=22, BANK_KG=50, FAILURE_KG=12;
    public static final Cell FOOT=new Cell(15,2,9), PROTECTED=new Cell(15,2,2);
    private static final double RAIN_K=283.15;
    private static final double RAIN_J_M3=ThermalBody.water(1000,RAIN_K).joules();
    private final World blocks=new World();
    public final PhysicsWorld physics=new PhysicsWorld();
    public final Destruction structure=new Destruction(blocks,physics);
    public final FluidGrid building=new FluidGrid(8,4,6);
    public final ShallowWater river=new ShallowWater(8,6);
    public final WaterCoupler water;
    public final RainDrainage drain;
    public final FirePair dry=new FirePair(), exposed=new FirePair();
    private final ThermalBody inside=ThermalBody.water(0,ThermalBody.AMBIENT_K);
    private final ThermalBody outside;
    private final double initial;
    private double elapsed, peak, bank=BANK_KG, channelKg, indoorKg, settled;
    private int detached;
    private double largestRounding;

    /** Adjacent timber. Only the hot piece starts above ignition. */
    public static final class FirePair {
        public final TimberFire source, neighbor;
        private double ignition=-1;

        private FirePair() {
            var wood=PhysicalMaterials.DEFAULTS.resolve(Blocks.PLANKS,null).material();
            source=new TimberFire(new PhysicalMaterials.Solid(wood,.01f),610);
            neighbor=new TimberFire(new PhysicalMaterials.Solid(wood,.001f),ThermalBody.AMBIENT_K);
        }
        public double ignitionSeconds() { return ignition; }

        private void step(double dt,double time) {
            source.timber.conductTo(neighbor.timber,300,dt);
            source.step(dt,0,true,true);
            neighbor.step(dt,0,true,true);
            if (ignition<0 && neighbor.burning()) ignition=time;
        }

        private double balance() {
            return source.storedChangeJ()+neighbor.storedChangeJ()
                    +source.ventJ()+neighbor.ventJ()-source.combustionJ()-neighbor.combustionJ();
        }
    }

    public StormRun(boolean assisted) {
        this(assisted ? RainDrainage.Network.INSTALLED : RainDrainage.Network.NONE);
    }

    public StormRun(RainDrainage.Network network) {
        drain=new RainDrainage(network);
        Arrays.fill(river.depth,.5f);
        water=new WaterCoupler(building,new WaterCoupler.Origin(8,1,3),
                river,new WaterCoupler.Origin(16,0,3),chunk->true);
        water.open=true;
        for (int z=3;z<9;z++) for (int y=1;y<=4;y++) water.outlet(y,z);
        initial=water.totals().volume();
        outside=ThermalBody.water(initial*1000,ThermalBody.AMBIENT_K);

        blocks.addChunk(new ChunkPos(0,0,0),new Chunk());
        physics.gravity.set(0,-9.81f,0);
        physics.bodies.add(new RigidBody(new Vector3f(12,.5f,6),new Vector3f(4,.5f,4),0));
        for (var base:new Cell[]{FOOT,PROTECTED}) for (int y=2;y<=4;y++)
            structure.place(new Cell(base.x(),y,base.z()),Blocks.BRICKS,y==2);
    }

    public double elapsed() { return elapsed; }
    public double peakDepth() { return peak; }
    public double depth() { return water.totals().basin()/(building.nx*building.nz); }
    public double erodedKg() { return BANK_KG-bank; }
    public double suspendedKg() { return channelKg+indoorKg+drain.suspendedKg(); }
    public double depositedKg() { return settled+drain.depositedKg(); }
    public int detached() { return detached; }
    public double largestRounding() { return largestRounding; }

    // Both storm reservoirs are connected, with no solid cells or hull. Carry the
    // float storage residual into a wet cell of the SAME reservoir. A larger
    // discrepancy is a balance failure and must never be silently compensated.
    private void round(float[] cells, double expected, double capacity) {
        double residual=expected;
        int best=-1;
        for (int i=0;i<cells.length;i++) {
            residual-=cells[i];
            if (cells[i]>0 && cells[i]<capacity && (best<0 || Math.min(cells[i],capacity-cells[i])>Math.min(cells[best],capacity-cells[best]))) best=i;
        }
        largestRounding=Math.max(largestRounding,Math.abs(residual));
        if (best>=0 && Math.abs(residual)<=4*Math.ulp((float)expected)
                && cells[best]+residual>=0 && cells[best]+residual<=capacity)
            cells[best]+=residual;
    }

    public double waterError() {
        return water.totals().volume()+drain.stored()+drain.discharged()-initial-drain.rain();
    }

    public double sedimentErrorKg() {
        return bank+drain.groundKg()+suspendedKg()+depositedKg()+drain.exportedKg()
                -BANK_KG-RainDrainage.INITIAL_SOIL_KG;
    }

    public double heatErrorJ() {
        // Soil, surface detention, pipe and discharged water stay at rain temperature.
        return dry.balance()+exposed.balance()+inside.joules()+outside.joules()
                +(drain.stored()+drain.discharged()-drain.rain())*RAIN_J_M3;
    }

    public void step(float dt,PhysicsDiagnostics diagnostics,long tick) {
        double seconds=Math.min(dt,Math.max(0,DURATION-elapsed));
        step(dt,seconds*RATE,diagnostics,tick);
    }

    void step(float dt,double rainM3,PhysicsDiagnostics diagnostics,long tick) {
        drain.step(dt,rainM3);
        double supply=drain.overflow(dt)/river.height;
        for (int z=0;z<river.height;z++) {
            double volume=water.supply((z+1)*river.width-1,supply);
            channelKg+=drain.release(volume);
            if (volume>0) ThermalBody.water(volume*1000,RAIN_K).pourInto(outside,volume*1000);
        }
        water.step(dt,null,0,0);
        for (var transfer:water.ledger()) transfer(transfer.toBasin());
        round(building.water,inside.kg()/1000,1);
        round(river.depth,outside.kg()/1000,Double.POSITIVE_INFINITY);
        double fall=.08*dt;
        settled+=fall*(indoorKg+channelKg);
        indoorKg*=1-fall;
        channelKg*=1-fall;
        if (detached==0 && erodedKg()>=FAILURE_KG) {
            structure.setFoundation(FOOT,false);
            detached=structure.detach();
        }
        physics.step(dt,diagnostics,tick);
        elapsed+=dt;
        peak=Math.max(peak,depth());
        dry.step(dt,elapsed);
        exposed.step(dt,elapsed);
        double contact=Math.min(1,building.water[building.index(7,0,2)]/.1);
        exposed.neighbor.timber.conductTo(inside,1500*contact,dt);
    }

    private void transfer(double volume) {
        if (volume>0) {
            double carried=RainDrainage.portion(channelKg,volume*1000,outside.kg());
            channelKg-=carried;
            double erosion=Math.min(bank,volume*.8);
            bank-=erosion;
            indoorKg+=carried+erosion;
            outside.pourInto(inside,volume*1000);
        } else {
            double carried=RainDrainage.portion(indoorKg,-volume*1000,inside.kg());
            indoorKg-=carried;
            channelKg+=carried;
            inside.pourInto(outside,-volume*1000);
        }
    }

    @Override public void close() throws Exception { blocks.close(); }
}
