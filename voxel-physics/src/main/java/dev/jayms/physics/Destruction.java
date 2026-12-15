package dev.jayms.physics;

import dev.jayms.World;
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

    public Destruction(World world, PhysicsWorld physics) {
        this(world, physics, PhysicalMaterials.DEFAULTS);
    }

    public Destruction(World world, PhysicsWorld physics, PhysicalMaterials materials) {
        this.world = world;
        this.physics = physics;
        this.materials = materials;
    }

    public Set<VoxelStructures.Cell> cells(){return Set.copyOf(structure);}

    public void place(VoxelStructures.Cell c, int type, boolean anchor) {
        var solid = materials.resolve(type, world.models());
        int depth = Blocks.depth(type);
        float half = .5f / (1 << depth);
        var center = new Vector3f(c.x() + half, c.y() + half, c.z() + half);
        var body = new RigidBody(center, new Vector3f(half), 0);
        configure(body, type, solid.material());

        remove(c);
        world.apply(new Protocol.Edit(c.x(), c.y(), c.z(), type, depth, 0, 0, 0));
        structure.add(c);
        if (anchor) anchors.add(c);
        placed.put(c, new VoxelCompound.Cell(body, solid));
        physics.bodies.add(body);
    }

    private static void configure(RigidBody body, int type, PhysicalMaterials.Material material) {
        body.material = type;
        body.friction = material.friction();
        body.restitution = material.restitution();
    }

    private void remove(VoxelStructures.Cell c) {
        structure.remove(c);
        anchors.remove(c);
        var old = placed.remove(c);
        if (old != null) {
            physics.removeCollider(old.collider());
            for (var other : physics.bodies) if (other.inverseMass > 0) other.wake();
        }
        world.setBlock(c.x(), c.y(), c.z(), Blocks.AIR);
    }

    public int destroy(VoxelStructures.Cell c) {
        if(!structure.contains(c))return 0;
        remove(c);return detach();
    }
    public int detach() {
        var analysis=VoxelStructures.analyze(structure,structure::contains,anchors::contains,8192);
        if(analysis.truncated())return 0;
        var order = Comparator.comparingInt(VoxelStructures.Cell::x)
                .thenComparingInt(VoxelStructures.Cell::y).thenComparingInt(VoxelStructures.Cell::z);
        var components = analysis.detached().stream().map(group -> group.stream().sorted(order).toList())
                .sorted(Comparator.comparing(group -> group.get(0), order)).toList();
        int count = 0;
        for (var component : components) {
            var debris = VoxelCompound.build(component.stream().map(placed::get).toList());
            component.forEach(this::remove);
            physics.bodies.add(debris);
            count += component.size();
        }
        return count;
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
