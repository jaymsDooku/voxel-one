package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.physics.VoxelStructures.Cell;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in control for the unchanged registration workload. */
class ChangedColliderBenchmark {
    @Test void alternatingSolids() throws Exception {
        try (var terrain = new World(ScalingReport.SEED)) {
            var chunk = new Chunk();
            terrain.addChunk(new ChunkPos(0, 0, 0), chunk);
            var world = new PhysicsWorld();
            var edits = new Destruction(terrain, world);
            var cells = new Cell[1024];
            for (int i = 0; i < cells.length; i++) {
                int packed = (i * 4051 + ScalingReport.SEED) & 4095;
                var c = new Cell(packed & 15, packed >>> 8, packed >>> 4 & 15);
                cells[i] = c;
                chunk.setBlock(c.x(), c.y(), c.z(), Blocks.STONE);
                edits.registerLoaded(c, true);
            }
            long[] ns = new long[ScalingReport.SAMPLES];
            long[] bytes = new long[ns.length];
            var memory = PhysicsBenchmark.allocationCounter();
            for (int i = -ScalingReport.WARMUP; i < ns.length; i++) {
                int type = (i & 1) == 0 ? Blocks.WOOD : Blocks.STONE;
                for (var c : cells) chunk.setBlock(c.x(), c.y(), c.z(), type);
                var old = world.bodies.toArray(RigidBody[]::new);
                long before = memory == null ? 0 : memory.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                for (var c : cells) edits.registerLoaded(c, true);
                long elapsed = System.nanoTime() - start;
                if (i >= 0) {
                    bytes[i] = memory == null ? -1 : memory.getCurrentThreadAllocatedBytes() - before;
                    ns[i] = elapsed;
                }
                assertEquals(cells.length, world.bodies.size());
                for (int j = 0; j < cells.length; j++) {
                    var body = world.bodies.get(j);
                    assertNotSame(old[j], body);
                    assertEquals(type, body.material);
                    assertEquals(cells[j].center(), body.position);
                }
            }
            Arrays.sort(ns);
            Arrays.sort(bytes);
            System.out.printf("collider-changed 1024 n=%d p50_ns=%d p95_ns=%d p50_bytes=%s%n",
                    ns.length, ns[ns.length/2-1], ns[ns.length*95/100-1],
                    memory == null ? "n/a" : bytes[bytes.length/2-1]);
        }
    }
}
