package dev.jayms.physics;

import java.io.*;
import java.util.*;
import org.joml.Vector3f;
import org.joml.Quaternionf;

/** Internal, same-build snapshot encoding, shared with the tick digest. */
final class WorldState {
    private WorldState() {}

    record Pair(int a, int b) {}

    static List<Pair> sorted(Set<PhysicsWorld.Overlap> pairs, Map<RigidBody, Integer> ids) {
        var result = new ArrayList<Pair>(pairs.size());
        for (var pair : pairs) {
            if (!ids.containsKey(pair.a()) || !ids.containsKey(pair.b()))
                throw new IllegalArgumentException("Stale body pair");
            result.add(new Pair(ids.get(pair.a()), ids.get(pair.b())));
        }
        result.sort(Comparator.comparingInt(Pair::a).thenComparingInt(Pair::b));
        return result;
    }

    static Map<RigidBody, Integer> ids(PhysicsWorld world) {
        // Aliasing one joint across slots would change its accumulated load
        // when decoded as two independent joints.
        var joints = Collections.newSetFromMap(new IdentityHashMap<Constraints.Joint, Boolean>());
        for (var joint : world.joints)
            if (!joints.add(joint)) throw new IllegalArgumentException("Duplicate joint");
        var result = new IdentityHashMap<RigidBody, Integer>();
        for (var body : world.bodies) {
            if (result.put(body, result.size()) != null)
                throw new IllegalArgumentException("Duplicate body");
        }
        return result;
    }

    static byte[] encode(PhysicsWorld world, Map<RigidBody, Integer> ids) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            writeVector(out, world.gravity);
            writeVector(out, world.wind);
            out.writeInt(world.iterations);
            out.writeInt(world.bodies.size());
            for (var body : world.bodies) writeBody(out, body);
            out.writeInt(world.joints.size());
            for (var joint : world.joints) Constraints.writeJoint(out, joint, ids);
            writeContacts(out, world, ids);
            out.writeBoolean(world.schedule != null);
            if (world.schedule != null) {
                writeVector(out, world.focus);
                world.schedule.write(out, world);
            }
            out.writeInt(world.overlaps().size());
            for (var pair : sorted(world.overlaps(), ids)) {
                out.writeInt(pair.a());
                out.writeInt(pair.b());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    static PhysicsWorld decode(byte[] bytes) {
        var world = new PhysicsWorld();
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            world.gravity.set(readVector(in));
            world.wind.set(readVector(in));
            world.iterations = in.readInt();
            for (int i = in.readInt(); i > 0; i--) world.bodies.add(readBody(in));
            for (int i = in.readInt(); i > 0; i--) world.joints.add(Constraints.readJoint(in, world.bodies));
            readContacts(in, world);
            if (in.readBoolean()) {
                world.focus(readVector(in));
                world.schedule.read(in, world);
            }
            var pairs = new HashSet<PhysicsWorld.Overlap>();
            for (int i = in.readInt(); i > 0; i--)
                pairs.add(new PhysicsWorld.Overlap(world.bodies.get(in.readInt()), world.bodies.get(in.readInt())));
            world.restoreOverlaps(pairs);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return world;
    }

    private static void writeContacts(DataOutput out, PhysicsWorld world, Map<RigidBody, Integer> ids)
            throws IOException {
        var cache = world.contacts;
        for (var body : world.bodies) {
            var pose = cache.poses.get(body);
            out.writeBoolean(pose != null);
            if (pose == null) continue;
            writePose(out, pose);
        }
        out.writeInt(cache.patches.size());
        var pairs = new ArrayList<>(cache.patches.keySet());
        pairs.sort(Comparator.comparingInt((ContactCache.Pair p) -> ids.get(p.a()))
                .thenComparingInt(p -> ids.get(p.b())).thenComparingInt(ContactCache.Pair::i)
                .thenComparingInt(ContactCache.Pair::j));
        for (var pair : pairs) {
            out.writeInt(ids.get(pair.a()));
            out.writeInt(pair.i());
            out.writeInt(ids.get(pair.b()));
            out.writeInt(pair.j());
            var patch = cache.patches.get(pair);
            writeVector(out, patch.normal());
            out.writeInt(patch.points().size());
            for (var point : patch.points()) {
                writeVector(out, point.localA);
                writeVector(out, point.localB);
                out.writeFloat(point.load);
                writeVector(out, point.tangent);
            }
        }
    }

    private static void readContacts(DataInput in, PhysicsWorld world) throws IOException {
        var cache = world.contacts;
        for (var body : world.bodies) {
            if (!in.readBoolean()) continue;
            cache.poses.put(body, readPose(in));
        }
        for (int i = in.readInt(); i > 0; i--) {
            var pair = new ContactCache.Pair(world.bodies.get(in.readInt()), in.readInt(),
                    world.bodies.get(in.readInt()), in.readInt());
            var normal = readVector(in);
            var points = new ArrayList<ContactImpulse.Point>();
            for (int j = in.readInt(); j > 0; j--) {
                var point = new ContactImpulse.Point(readVector(in), readVector(in));
                point.load = in.readFloat();
                point.tangent.set(readVector(in));
                points.add(point);
            }
            cache.patches.put(pair, new ContactCache.Patch(normal, points));
        }
    }

    static void writePose(DataOutput out, ContactCache.Pose pose) throws IOException {
        writeVector(out, pose.position());
        var q = pose.rotation();
        out.writeFloat(q.x);
        out.writeFloat(q.y);
        out.writeFloat(q.z);
        out.writeFloat(q.w);
        writeVector(out, pose.half());
        out.writeBoolean(pose.kinematic());
    }

    static ContactCache.Pose readPose(DataInput in) throws IOException {
        var position = readVector(in);
        var rotation = new Quaternionf(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat());
        return new ContactCache.Pose(position, rotation, readVector(in), in.readBoolean());
    }

    static void writeVector(DataOutput out, Vector3f v) throws IOException {
        out.writeFloat(v.x);
        out.writeFloat(v.y);
        out.writeFloat(v.z);
    }

    static Vector3f readVector(DataInput in) throws IOException {
        return new Vector3f(in.readFloat(), in.readFloat(), in.readFloat());
    }

    private static void writeBody(DataOutput out, RigidBody b) throws IOException {
        out.writeFloat(b.inverseMass);
        out.writeByte(b.shape.ordinal());
        out.writeFloat(b.staticFriction);
        out.writeFloat(b.rollingResistance);
        out.writeInt(b.children.size());
        for (var child : b.children) {
            out.writeFloat(child.x());
            out.writeFloat(child.y());
            out.writeFloat(child.z());
            out.writeFloat(child.halfSide());
            out.writeFloat(child.massKg());
            out.writeInt(child.material());
            out.writeFloat(child.friction());
            out.writeFloat(child.restitution());
        }
        writeVector(out, b.inverseProducts);
        writeVector(out, b.position);
        writeVector(out, b.halfSize);
        writeVector(out, b.velocity);
        writeVector(out, b.force);
        writeVector(out, b.angularVelocity);
        writeVector(out, b.torque);
        writeVector(out, b.inverseInertia);
        writeVector(out, b.previous);
        out.writeFloat(b.rotation.x);
        out.writeFloat(b.rotation.y);
        out.writeFloat(b.rotation.z);
        out.writeFloat(b.rotation.w);
        out.writeFloat(b.friction);
        out.writeFloat(b.restitution);
        out.writeFloat(b.quietTime);
        out.writeInt(b.layer);
        out.writeInt(b.mask);
        out.writeInt(b.material);
        out.writeBoolean(b.trigger);
        out.writeBoolean(b.sleeping);
        out.writeBoolean(b.kinematic);
    }

    private static RigidBody readBody(DataInput in) throws IOException {
        float inverseMass = in.readFloat();
        var shape = RigidBody.Shape.values()[in.readUnsignedByte()];
        float grip = in.readFloat(), rolling = in.readFloat();
        var children = new ArrayList<VoxelCompound.Child>();
        for (int i = in.readInt(); i > 0; i--) {
            children.add(new VoxelCompound.Child(in.readFloat(), in.readFloat(), in.readFloat(),
                    in.readFloat(), in.readFloat(), in.readInt(), in.readFloat(), in.readFloat()));
        }
        var b = new RigidBody(inverseMass, children, shape);
        b.staticFriction = grip;
        b.rollingResistance = rolling;
        b.inverseProducts.set(readVector(in));
        b.position.set(readVector(in));
        b.halfSize.set(readVector(in));
        b.velocity.set(readVector(in));
        b.force.set(readVector(in));
        b.angularVelocity.set(readVector(in));
        b.torque.set(readVector(in));
        b.inverseInertia.set(readVector(in));
        b.previous.set(readVector(in));
        b.rotation.set(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat());
        b.friction = in.readFloat();
        b.restitution = in.readFloat();
        b.quietTime = in.readFloat();
        b.layer = in.readInt();
        b.mask = in.readInt();
        b.material = in.readInt();
        b.trigger = in.readBoolean();
        b.sleeping = in.readBoolean();
        b.kinematic = in.readBoolean();
        return b;
    }
}
