package dev.jayms.physics;

import java.util.Random;
import org.joml.Vector3f;

final class PhysicsFixtures {
    static final float DT = 1f / 120;
    static final long SEED = 186;
    static final int WALL = 6;
    static final int TICKS = 360;

    static PhysicsWorld stack() {
        var world = new PhysicsWorld();
        var random = new Random(SEED);
        world.bodies.add(new RigidBody(new Vector3f(0, -.5f, 0), new Vector3f(2, .5f, 2), 0));
        for (int i = 0; i < 4; i++) {
            float x = (random.nextFloat() - .5f) * .1f;
            var box = new RigidBody(new Vector3f(x, 1 + i * 1.1f, 0), new Vector3f(.5f), 1);
            box.restitution = 0;
            world.bodies.add(box);
        }
        return world;
    }

    static PhysicsWorld bridge() {
        var world = new PhysicsWorld();
        for (int x = -4; x <= 4; x++) {
            float mass = Math.abs(x) == 4 ? 0 : x == 0 ? 5 : 1;
            var plank = new RigidBody(new Vector3f(x, 3, 0), new Vector3f(.4f, .1f, .5f), mass);
            if (x > -4) {
                var previous = world.bodies.get(world.bodies.size() - 1);
                world.joints.add(new Constraints.Distance(previous, plank, 1, .00001f, false));
            }
            world.bodies.add(plank);
        }
        return world;
    }

    static FluidGrid basin() {
        var grid = new FluidGrid(13, 6, 6);
        for (int z = 0; z < grid.nz; z++) {
            for (int y = 0; y < grid.ny; y++) {
                grid.solid[grid.index(WALL, y, z)] = true;
                if (y >= 2) {
                    for (int x = 0; x < WALL; x++) grid.water[grid.index(x, y, z)] = 1;
                }
            }
        }
        return grid;
    }
}
