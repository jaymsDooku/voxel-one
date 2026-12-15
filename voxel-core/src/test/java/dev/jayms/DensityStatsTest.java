package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import dev.jayms.net.TerrainCell;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class DensityStatsTest {
    @Test void logicalCountsTrackChangesAndEvictionBeyondSignedInt() throws Exception {
        try (var world = new World(); var scheduler = new DetailedMeshScheduler()) {
            var cells = new TerrainCell[4096];
            Arrays.fill(cells, TerrainCell.full(Blocks.STONE));
            for (int i = 0; i < 129; i++) {
                Chunk c = new Chunk();
                c.generate(cells);
                world.addChunk(new ChunkPos(i, 0, 0), c);
            }
            long total = 129L * 256 * 256 * 256;
            var initial = DensityStats.loaded(world, scheduler);
            assertEquals(total, initial.occupied());
            assertEquals(129, initial.nodes());
            var pos = new ChunkPos(0, 0, 0);
            Chunk c = world.getLoadedChunks().get(pos);
            c.markDirty();
            assertEquals(initial, DensityStats.loaded(world, scheduler));
            c.apply(new Protocol.Edit(1, 1, 1, Blocks.AIR, 4, 0, 0, 0));
            var changed = DensityStats.loaded(world, scheduler);
            assertEquals(total - 1, changed.occupied());
            assertEquals(128 + c.snapshot().nodes(), changed.nodes());
            world.unloadChunk(pos);
            assertEquals(1L << 31, DensityStats.loaded(world, scheduler).occupied());
        }
    }

    @Test void installedPayloadSurvivesStaleReplacementUntilEmptyInstall() {
        var c = new Chunk();
        c.setBlock(0, 0, 0, Blocks.STONE);
        var data = MeshDataGenerator.generate(c);
        // Pass CPU data without allocating a GL handle in this headless check.
        assertTrue(c.installMesh(null, data, c.meshRevision()));
        long revision = c.meshRevision();
        c.setBlock(0, 0, 0, Blocks.AIR);
        assertFalse(c.installMesh(null, null, revision));
        assertEquals(6, c.installedQuads());
        assertEquals(1296, c.installedBytes());
        assertTrue(c.installMesh(null, null, c.meshRevision()));
        assertEquals(0, c.installedQuads());
        assertEquals(0, c.installedBytes());
    }

    @Test void currentFailuresAreScopedToTheExactChunkAndRevision() throws Exception {
        try (var world = new World(); var scheduler = new DetailedMeshScheduler()) {
            var pos = new ChunkPos(0, 0, 0);
            Chunk c = new Chunk();
            world.addChunk(pos, c);
            var limit = new MeshDataGenerator.BudgetExceeded(MeshDataGenerator.Limit.INDEX);
            scheduler.fail(world, c, DetailedMeshScheduler.classify(limit));
            assertFalse(scheduler.request(world, pos));
            var failed = DensityStats.loaded(world, scheduler);
            assertEquals(1, failed.absent());
            assertEquals(0, failed.retained());
            c.markDirty();
            assertEquals(0, DensityStats.loaded(world, scheduler).absent());
            scheduler.fail(world, c, DetailedMeshScheduler.classify(new IllegalStateException()));
            c.markDirty();
            scheduler.fail(world, c, DetailedMeshScheduler.Stage.UPLOAD);
            world.unloadChunk(pos);
            var replacement = new Chunk();
            replacement.markDirty();
            replacement.markDirty();
            world.addChunk(pos, replacement);
            assertEquals(c.meshRevision(), replacement.meshRevision());
            assertEquals(0, DensityStats.loaded(world, scheduler).absent());
            assertTrue(scheduler.request(world, pos));
            world.unloadChunk(pos);
            assertNull(scheduler.ready(world));
            assertEquals(1, scheduler.rejected);
            assertEquals(new DetailedMeshScheduler.Failures(1, 1, 1), scheduler.failures());
        }
    }

    @Test void rollingWindowPairsWallTimeWithBytesAndResets() {
        var stats = new DensityStats();
        assertTrue(Double.isNaN(stats.window().p99()));
        stats.record(0, 1234);
        stats.record(.25, 1L << 20);
        stats.record(.75, 0);
        assertEquals(1, stats.window().uploadMiBps());
        for (int i = 1; i <= 120; i++) stats.record(i / 1000., 0);
        var w = stats.window();
        assertEquals(120, w.samples());
        assertEquals(60, w.p50());
        assertEquals(114, w.p95());
        assertEquals(119, w.p99());
        assertEquals(0, w.uploadMiBps());
        stats.reset();
        assertEquals(0, stats.window().samples());
        assertTrue(Double.isNaN(stats.window().uploadMiBps()));
        try (var scheduler = new DetailedMeshScheduler()) {
            scheduler.uploadBytes = 1024;
            scheduler.beginFrame();
            assertEquals(0, scheduler.uploadBytes);
        }
    }
}
