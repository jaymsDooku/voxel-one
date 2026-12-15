package dev.jayms.physics;

import dev.jayms.World;
import dev.jayms.ChunkPos;
import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import java.util.*;
import org.joml.Vector3f;

/** Explicit world-edit transaction for voxel scenes. Caller owns networking and persistence. */
public final class Destruction {
    private final World world;private final PhysicsWorld physics;
    private final Set<VoxelStructures.Cell> structure=new LinkedHashSet<>(),anchors=new HashSet<>();

    private final Map<VoxelStructures.Cell, VoxelCompound.Cell> placed = new HashMap<>();
    private final PhysicalMaterials materials;
    private final StructuralIndex index;
    private final int budget;

    public enum Boundaries { ISOLATED, STREAMED }

    public record Scan(int visited, boolean budgetExhausted, long overruns, int pendingSeeds,
                       int deferredComponents, Set<ChunkPos> missing) {}

    public Destruction(World world, PhysicsWorld physics) {
        this(world, physics, PhysicalMaterials.DEFAULTS);
    }

    public Destruction(World world, PhysicsWorld physics, PhysicalMaterials materials) {
        this(world, physics, materials, Boundaries.ISOLATED, 8192);
    }

    public Destruction(World world, PhysicsWorld physics, PhysicalMaterials materials,
                       Boundaries boundaries, int budget) {
        if (budget < 1) throw new IllegalArgumentException("Positive cell budget required");
        this.budget = budget;
        index = new StructuralIndex(world, Objects.requireNonNull(boundaries) == Boundaries.STREAMED,
                structure, anchors);
        this.world = world;
        this.physics = physics;
        this.materials = materials;
    }

    /** Mark a loaded chunk ready only after all its structural cells and foundations are registered. */
    public void setStructuralReady(ChunkPos chunk, boolean ready) { index.setReady(chunk, ready); }

    public Scan lastScan() { return index.report(); }

    public void setFoundation(VoxelStructures.Cell cell, boolean supported) {
        if (!structure.contains(cell)) throw new IllegalArgumentException("Unknown structural cell");
        if (supported ? anchors.add(cell) : anchors.remove(cell)) index.changed(cell);
    }

    public Set<VoxelStructures.Cell> cells(){return Set.copyOf(structure);}

    /** Mirror a complete loaded block without rewriting its canonical edit history. */
    public void registerLoaded(VoxelStructures.Cell c, boolean anchor) {
        int type = world.getBlock(c.x(), c.y(), c.z());
        if (type == Blocks.AIR || type == Blocks.WATER) {
            if (structure.contains(c)) {
                unregister(c);
                index.changed(c);
            }
        } else register(c, type, anchor, false);
    }

    public void place(VoxelStructures.Cell c, int type, boolean anchor) {
        register(c, type, anchor, true);
    }

    private void register(VoxelStructures.Cell c, int type, boolean anchor, boolean edit) {
        var solid = materials.resolve(type, world.models());
        int depth = Blocks.depth(type);
        float half = .5f / (1 << depth);
        if (!edit) {
            var old = placed.get(c);
            if (old != null && solid.equals(old.solid())
                    && matches(old.collider(), c, half, type, solid.material())
                    && physics.bodies.contains(old.collider())) {
                setFoundation(c, anchor);
                return;
            }
        }
        var center = new Vector3f(c.x() + half, c.y() + half, c.z() + half);
        var body = new RigidBody(center, new Vector3f(half), 0);
        configure(body, type, solid.material());

        unregister(c);
        if (edit) {
            if (depth > 0) world.setBlock(c.x(), c.y(), c.z(), Blocks.AIR);
            world.apply(new Protocol.Edit(c.x(), c.y(), c.z(), type, depth, 0, 0, 0));
        }
        structure.add(c);
        if (anchor) anchors.add(c);
        placed.put(c, new VoxelCompound.Cell(body, solid));
        physics.bodies.add(body);
        index.changed(c);
    }

    // Public body state can change independently of the loaded block. A step also
    // writes previous, which is history and does not change a static collider.
    private static boolean matches(RigidBody b, VoxelStructures.Cell c, float half, int type,
                                   PhysicalMaterials.Material material) {
        return b.material == type && b.friction == material.friction() && b.restitution == material.restitution()
                && b.staticFriction == -1 && b.rollingResistance == 0
                && b.layer == 1 && b.mask == -1 && !b.trigger && !b.kinematic
                && b.shape == RigidBody.Shape.BOX && b.children.isEmpty() && b.inverseMass == 0
                && b.position.equals(c.x() + half, c.y() + half, c.z() + half)
                && b.halfSize.equals(half, half, half)
                && b.rotation.x == 0 && b.rotation.y == 0 && b.rotation.z == 0 && b.rotation.w == 1
                && b.inverseInertia.equals(0, 0, 0) && b.inverseProducts.equals(0, 0, 0)
                && b.velocity.equals(0, 0, 0) && b.angularVelocity.equals(0, 0, 0)
                && b.force.equals(0, 0, 0) && b.torque.equals(0, 0, 0)
                && !b.sleeping && b.quietTime == 0;
    }

    private static void configure(RigidBody body, int type, PhysicalMaterials.Material material) {
        body.material = type;
        body.friction = material.friction();
        body.restitution = material.restitution();
    }

    private void remove(VoxelStructures.Cell c) {
        erase(c);
        index.changed(c);
    }

    private void unregister(VoxelStructures.Cell c) {
        structure.remove(c);
        anchors.remove(c);
        var old = placed.remove(c);
        if (old != null) physics.removeCollider(old.collider());
    }

    private void erase(VoxelStructures.Cell c) {
        unregister(c);
        world.setBlock(c.x(), c.y(), c.z(), Blocks.AIR);
    }

    public int destroy(VoxelStructures.Cell c) {
        if(!structure.contains(c))return 0;
        remove(c);return detach();
    }
    public int detach() {
        var components = index.scan(budget);
        int count = 0;
        for (var component : components) {
            var debris = VoxelCompound.build(component.stream().map(placed::get).toList());
            component.forEach(this::erase);
            physics.bodies.add(debris);
            count += component.size();
        }
        return count;
    }
    /** Gravity and optional point forces in newtons, applied at cell centres. No world edits. */
    public StructuralLoads.Report analyzeLoads(Map<VoxelStructures.Cell, Vector3f> forces) {
        return StructuralLoads.analyze(placed, anchors, index::known, physics.gravity, forces);
    }

    public record Fracture(StructuralLoads.Report report, int detached) {}

    /** One failure at a time. Recompute the load path before breaking anything else. */
    public Fracture fracture(Map<VoxelStructures.Cell, Vector3f> forces) {
        var report = analyzeLoads(forces);
        int detached = report.failure().map(demand -> destroy(demand.cell())).orElse(0);
        return new Fracture(report, detached);
    }

    /** Uniform applied load per cell, with a nominal one-square-metre support area. */
    public int stressFracture(float loadPerCellN) {
        var loads = VoxelStructures.stress(structure, anchors::contains, loadPerCellN);
        var cracks = structure.stream().filter(c -> !anchors.contains(c)
                && placed.get(c).solid().material().failsAt(loads.get(c))).toList();
        cracks.forEach(this::remove);
        return cracks.size() + detach();
    }

    public int stressFracture(float weight,float strength) {
        var cracks=VoxelStructures.fracture(structure,anchors::contains,weight,strength);
        for(var c:cracks)remove(c);return cracks.size()+detach();
    }
    public int explosion(Vector3f origin,float radius,float impulse) {
        for(var c:new ArrayList<>(structure))if(c.center().distance(origin)<radius)remove(c);
        int count=detach();physics.explode(origin,radius*3,impulse);return count;
    }
}
