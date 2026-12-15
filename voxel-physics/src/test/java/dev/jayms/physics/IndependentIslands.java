package dev.jayms.physics;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;
import org.joml.Vector3f;

import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assertions.*;

/** Experiments on independent world owners. Never partition a shared solver or contact cache. */
final class IndependentIslands implements AutoCloseable {
    private final List<Thread> workers = new ArrayList<>();
    private final ThreadPoolExecutor pool;
    private final int count, width;

    IndependentIslands(int count, int width) {
        if (count < width || count > 16 || (width != 1 && width != 2 && width != 4))
            throw new IllegalArgumentException("Invalid comparison size");
        this.count = count;
        this.width = width;
        pool = width == 1 ? null : new ThreadPoolExecutor(width, width, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(width), job -> {
                    var worker = new Thread(job, "physics-probe-" + workers.size());
                    workers.add(worker);
                    return worker;
                });
        if (pool != null) pool.prestartAllCoreThreads();
    }

    private void step(IntConsumer action) {
        if (pool == null) {
            for (int i = 0; i < count; i++) action.accept(i);
            return;
        }
        var jobs = new ArrayList<Callable<Void>>(width);
        for (int lane = 0; lane < width; lane++) {
            int first = lane;
            jobs.add(() -> {
                for (int i = first; i < count; i += width) action.accept(i);
                return null;
            });
        }
        try {
            for (var result : pool.invokeAll(jobs)) result.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } catch (ExecutionException failure) {
            throw new AssertionError(failure.getCause());
        }
    }

    static RigidBody box(float x, float y, float z, float mass) {
        return new RigidBody(new Vector3f(x, y, z), new Vector3f(.45f), mass);
    }

    static void load(PhysicsWorld world, float x, float z, float velocity) {
        var anchor = box(x, 6, z, 0);
        var middle = box(x, 4.5f, z, 1);
        var cargo = box(x, 3, z, 1);
        cargo.velocity.x = velocity;
        world.bodies.addAll(List.of(anchor, middle, cargo));
        world.joints.add(new Constraints.Distance(anchor, middle, 1.5f, 0, false));
        world.joints.add(new Constraints.Distance(middle, cargo, 1.5f, 0, false));
    }

    private PhysicsWorld world(int id) {
        var world = new PhysicsWorld();
        world.focus(new Vector3f(0, 3, 0));
        float x = (id % 3) * 20;
        load(world, x, 0, .25f + new Random(ScalingReport.SEED + id).nextFloat() * .15f);
        var sensor = box(x, 0, 0, 0);
        sensor.trigger = true;
        var cart = box(x-2, 0, 0, 0);
        cart.kinematic = true;
        cart.velocity.x = 4;
        world.bodies.addAll(List.of(sensor, cart));
        return world;
    }

    void profile(ScalingReport report) {
        var worlds = new PhysicsWorld[count];
        for (int i = 0; i < count; i++) worlds[i] = world(i);
        report.measure("islands-" + width, count, workers, tick -> step(i -> worlds[i].step(DT)));
        for (var w : worlds) assertTrue(w.bodies.get(2).position.isFinite());
    }

    String compare() throws Exception {
        var serial = new PhysicsReplay[count];
        var parallel = new PhysicsReplay[count];
        for (int i = 0; i < count; i++) {
            serial[i] = new PhysicsReplay(world(i), 5);
            serial[i].submit(new PhysicsReplay.Impulse(3, i, 1, 2, .02f, 0, 0));
            serial[i].submit(new PhysicsReplay.Impulse(90, i, 2, 2, -.01f, 0, 0));
            parallel[i] = serial[i].snapshot().restore();
        }
        var hash = MessageDigest.getInstance("SHA-256");
        var results = new PhysicsReplay.Tick[count];
        int events = 0;
        for (int tick = 0; tick < 120; tick++) {
            if (tick == 60) for (int i = 0; i < count; i++) parallel[i] = parallel[i].snapshot().restore();
            step(i -> results[i] = parallel[i].step());
            for (int i = 0; i < count; i++) {
                assertEquals(serial[i].step(), results[i]);
                hash.update(results[i].hash().getBytes(StandardCharsets.US_ASCII));
                events += results[i].events().size();
            }
        }
        assertEquals(4 * count, events); // Two commands, entry and exit for each cart.
        return """
                {"islands":%d,"workers":%d,"ticks":120,"restore":60,"events":%d,"sha256":"%s"}"""
                .formatted(count, width, events, HexFormat.of().formatHex(hash.digest()));
    }

    @Override public void close() {
        if (pool != null) pool.shutdownNow(); // Every normal step already joined.
    }
}
