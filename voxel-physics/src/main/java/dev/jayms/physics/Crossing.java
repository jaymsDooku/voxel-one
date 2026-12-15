package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.physics.VoxelStructures.Cell;
import java.io.*;
import java.util.*;
import org.joml.Vector3f;
import static dev.jayms.physics.PhysicsClock.DT;

/** Isolated longitudinal proof load. Two sliding seats support a single timber panel. */
public final class Crossing implements AutoCloseable {
    public enum Mode { EMPTY, OVERLOADED, REINFORCED }
    private static final Cell LEFT = new Cell(5,2,7), RIGHT = new Cell(10,2,7);
    public final Mode mode;
    public final boolean manual;
    public final PhysicsWorld physics = new PhysicsWorld();
    public final TruckController truck;
    final World terrain = new World(CrossingInputs.SEED);
    final Destruction deck;
    final Map<RigidBody, Cell> contacts = new IdentityHashMap<>();
    final Map<Cell, Integer> fixed = new LinkedHashMap<>();
    final CrossingWater water;
    final List<Cell> panel = new ArrayList<>();
    RigidBody slab;
    StructuralLoads.Demand failure;
    public int tick, failedAt = -1, blockedAt = -1;
    public double peakLoad, utilization, peakUtilization;
    public boolean braking;

    Crossing(Mode mode, boolean manual, boolean obstruct) {
        this.mode = mode;
        this.manual = manual;
        water = new CrossingWater(obstruct);
        physics.gravity.y = -9.81f;
        terrain.addChunk(new ChunkPos(0,0,0),new Chunk());
        // Cross-laminated test panel. Reinforcement changes the bending limit alone.
        String limits = "material.timber.restitution=0\nmaterial.timber.bending="
                + (mode==Mode.REINFORCED ? 650000 : 398000) + " Pa\n";
        try {
            deck = new Destruction(terrain,physics,PhysicalMaterials.withOverrides(new StringReader(limits)));
        } catch (IOException e) { throw new UncheckedIOException(e); }
        for (int x=5; x<=10; x++) for (int z=6; z<=8; z++) {
            var c = new Cell(x,2,z);
            deck.place(c,Blocks.PLANKS,c.equals(LEFT) || c.equals(RIGHT));
            panel.add(c);
            contacts.put(physics.bodies.get(physics.bodies.size()-1),c);
        }
        for (int x : new int[]{4,11}) for (int z=6; z<=8; z++) for (int y=0; y<3; y++)
            fixed(new Cell(x,y,z),Blocks.STONE);
        for (int x=2; x<5; x++) for (int z=0; z<6; z++)
            for (int y=0; y<(z<2 ? 2 : 1); y++) fixed(new Cell(x,y,z),Blocks.BRICKS);
        // Approach colliders include the abutments, which are independent of the timber seats.
        support(-3,1.5f,7.5f,8,1.5f,1.5f,1,8);
        support(23,1.5f,7.5f,12,1.5f,1.5f,1,8);
        support(8,-.5f,7.5f,3,.5f,1.5f,4,1);
        truck = new TruckController(new Vector3f(1,4,7.5f), mode!=Mode.EMPTY);
        truck.body.mask = 1;
        guide(truck.body);
        physics.bodies.add(truck.body);
    }

    private static void guide(RigidBody body) {
        body.inverseInertia.zero();
        body.inverseProducts.zero();
        body.restitution = 0;
    }

    private void fixed(Cell c, int material) {
        fixed.put(c,material);
        terrain.setBlock(c.x(),c.y(),c.z(),material);
    }

    private void support(float x,float y,float z,float hx,float hy,float hz,int layer,int mask) {
        var b = new RigidBody(new Vector3f(x,y,z),new Vector3f(hx,hy,hz),0);
        b.material = Blocks.ASPHALT;
        b.layer = layer;
        b.mask = mask;
        b.restitution = 0;
        physics.bodies.add(b);
    }

    private void load() {
        var forces = new HashMap<Cell,Vector3f>();
        double total = 0;
        for (int i=0; i<4; i++) {
            var wheel = truck.wheels[i];
            if (wheel.normalForce<=0) continue;
            var hit = physics.raycast(truck.mount(i), new Vector3f(0,-1,0),
                    wheel.restLength+wheel.radius,TruckController.GROUND);
            if (hit==null) continue;
            var cell = contacts.get(hit.body());
            if (cell==null) continue;
            forces.computeIfAbsent(cell, key -> new Vector3f()).y -= wheel.normalForce;
            total += wheel.normalForce;
        }
        peakLoad = Math.max(peakLoad,total);
        var report = deck.analyzeLoads(forces);
        utilization = report.demands().stream().mapToDouble(StructuralLoads.Demand::utilization).max().orElseThrow();
        peakUtilization = Math.max(peakUtilization,utilization);
        failure = report.failure().orElse(null);
        if (failure==null) return;
        // A failed glued section releases both end bearings, preserving all timber.
        failedAt = tick;
        deck.setFoundation(LEFT,false);
        deck.setFoundation(RIGHT,false);
        if (deck.detach()!=panel.size()) throw new IllegalStateException("Incomplete release");
        contacts.clear();
        slab = physics.bodies.get(physics.bodies.size()-1);
        guide(slab);
        slab.mask = 4 | 8;
    }

    public boolean done() { return tick>=CrossingInputs.TICKS; }
    public int detached() { return slab==null ? 0 : slab.children.size(); }
    public double flood() { return water.inside(false); }
    public double highRoom() { return water.inside(true); }
    public double obstruction() { return water.blocked; }
    public double upstream() { return water.upstream(); }

    public void step(float drive, float brake, PhysicsDiagnostics diagnostics) {
        if (done()) return;
        var input = CrossingInputs.RECORDING[tick];
        if (!manual) {
            drive = input.throttle();
            brake = input.brake();
        }
        braking = brake>0;
        truck.apply(physics,DT,drive,0,brake);
        if (slab==null) load();
        physics.step(DT, diagnostics, tick);
        water.step(DT,input.rainM3s(),slab);
        if (water.blocked>0 && blockedAt<0) blockedAt = tick;
        tick++;
    }

    @Override public void close() throws Exception { terrain.close(); }
}
