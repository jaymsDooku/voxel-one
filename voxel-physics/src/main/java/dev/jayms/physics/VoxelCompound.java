package dev.jayms.physics;

import java.util.ArrayList;
import java.util.List;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.joml.Vector3f;

/** One rigid assembly of occupied voxel cells. All cubes share the parent orientation. */
public final class VoxelCompound {
    private VoxelCompound() {}

    /** Offsets from the centre of mass and physical half-side before collision clearance. */
    public record Child(float x, float y, float z, float halfSide, float massKg,
                        int material, float friction, float restitution) {}

    record Cell(RigidBody collider, PhysicalMaterials.Solid solid) {}

    /** Cells arrive in canonical coordinate order to stabilize both sums and child IDs. */
    static RigidBody build(List<Cell> cells) {
        var center = new Vector3d();
        double mass = 0;
        for (var cell : cells) {
            double m = cell.solid.massKg();
            center.fma(m, new Vector3d(cell.collider.position));
            mass += m;
        }
        center.div(mass);
        var children = new ArrayList<Child>();
        var half = new Vector3f();
        double xx = 0, yy = 0, zz = 0, xy = 0, xz = 0, yz = 0;
        for (var cell : cells) {
            var box = cell.collider;
            var d = new Vector3d(box.position).sub(center);
            double m = cell.solid.massKg();
            float h = box.halfSize.x;
            // Solid cube about its own centre plus m (|d|² I - d dᵀ).
            double intrinsic = 2.0 * h * h / 3;
            xx += m * (intrinsic + d.y * d.y + d.z * d.z);
            yy += m * (intrinsic + d.x * d.x + d.z * d.z);
            zz += m * (intrinsic + d.x * d.x + d.y * d.y);
            xy -= m * d.x * d.y;
            xz -= m * d.x * d.z;
            yz -= m * d.y * d.z;
            var offset = new Vector3f(d);
            children.add(new Child(offset.x, offset.y, offset.z, h, (float) m,
                    box.material, box.friction, box.restitution));
            float skin = h * .98f;
            half.max(offset.absolute().add(skin, skin, skin));
        }
        var inverse = new Matrix3d(xx, xy, xz, xy, yy, yz, xz, yz, zz).invert();
        var result = new RigidBody(1f / (float) mass, children);
        result.position.set(center);
        result.halfSize.set(half);
        result.inverseInertia.set((float) inverse.m00(), (float) inverse.m11(), (float) inverse.m22());
        result.inverseProducts.set((float) inverse.m01(), (float) inverse.m02(), (float) inverse.m12());
        var first = children.get(0);
        result.material = first.material;
        result.friction = first.friction;
        result.restitution = first.restitution;
        return result;
    }
}
