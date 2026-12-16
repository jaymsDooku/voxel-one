package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class PagedMeshTest {
    @Test void coarseProxyUsesFirstOccupiedCellInStorageOrder() throws Exception {
        try (var source = new Chunk()) {
            source.terrainVersion = 6;
            source.apply(new Protocol.Edit(3, 4, 5, Blocks.piece(Blocks.WOOD, 4), 4, 0, 1, 0));
            source.apply(new Protocol.Edit(3, 4, 5, Blocks.piece(Blocks.LED, 4), 4, 0, 0, 1));
            source.apply(new Protocol.Edit(3, 4, 5, Blocks.piece(Blocks.STONE, 4), 4, 15, 0, 0));
            source.apply(new Protocol.Edit(7, 4, 5, Blocks.piece(Blocks.WOOD, 4), 4, 0, 1, 0));
            source.apply(new Protocol.Edit(7, 4, 5, Blocks.piece(Blocks.LED, 4), 4, 0, 0, 1));
            source.setBlock(2, 4, 5, Blocks.WATER);
            try (var proxy = MeshDataGenerator.coarse(source)) {
                assertEquals(source.terrainVersion, proxy.terrainVersion);
                assertEquals(Blocks.STONE, proxy.getBlock(3, 4, 5));
                assertEquals(Blocks.LED, proxy.getBlock(7, 4, 5));
                assertEquals(Blocks.WATER, proxy.getBlock(2, 4, 5));
                assertEquals(Blocks.AIR, proxy.getBlock(4, 4, 5));
            }
        }
    }

    @Test void checkerboardsHaveCompleteLocalIndices() {
        for (int version : new int[]{3, 6}) for (int blocks : new int[]{14, 20}) {
            var chunk = DensityFixtures.checker(version, blocks).chunk();
            var result = DensityBenchmark.measurePages(chunk, (c, sink) ->
                    MeshDataGenerator.pages(c, page -> {
                        int quads = page.indices().length / 6;
                        assertTrue(quads > 0 && quads <= MeshDataGenerator.PAGE_QUADS);
                        assertEquals(quads * 36, page.vertices().length);
                        assertEquals(quads * 12, page.surface().length);
                        int[] pattern = {0, 1, 2, 2, 3, 0};
                        for (int i = 0; i < page.indices().length; i++)
                            if (page.indices()[i] != i / 6 * 4 + pattern[i % 6])
                                fail("Incorrect page index at " + i);
                        sink.accept(page);
                    }));
            assertEquals("OK", result.outcome());
            assertEquals(blocks == 14 ? 6 : 8, result.pages());
            assertEquals(blocks == 14 ? 172032L : 245760L, result.quads());
            assertEquals(blocks == 14 ? 37158912L : 53084160L, result.bytes());
        }
    }

    @Test void tinyPagesPreserveBoundaryCullingMaterialsWaterAndPicking() throws Exception {
        for (int version : new int[]{3, 6}) try (var world = new World()) {
            var chunk = new Chunk();
            chunk.terrainVersion = version;
            chunk.setBlock(15, 1, 1, Blocks.STONE);
            chunk.setBlock(6, 4, 1, Blocks.WATER);
            chunk.apply(new Protocol.Edit(0, 0, 0, Blocks.piece(Blocks.LED, 4), 4, 1, 1, 1)
                    .withColor(0x103070));
            var adjacent = new Chunk();
            adjacent.setBlock(0, 1, 1, Blocks.STONE);
            world.addChunk(new ChunkPos(0,0,0), chunk);
            world.addChunk(new ChunkPos(1,0,0), adjacent);
            var hit = chunk.snapshot().raycast(-1, .005f, .005f, 1, 0, 0, 0, 3);
            assertNotNull(hit);
            var reference = MeshDataGenerator.generate(chunk);
            assertEquals(17 * 6, reference.indices().length);
            int[] offset = {0};
            var stage = new DetailMesh.Stage();
            MeshDataGenerator.pages(chunk, 2, 17 * 216, page -> {
                int q = offset[0];
                assertArrayEquals(Arrays.copyOfRange(reference.vertices(), q * 36,
                        q * 36 + page.vertices().length), page.vertices());
                assertArrayEquals(Arrays.copyOfRange(reference.surface(), q * 12,
                        q * 12 + page.surface().length), page.surface());
                for (int i = 0; i < page.indices().length; i++)
                    assertEquals(reference.indices()[q * 6 + i], page.indices()[i] + q * 4);
                offset[0] += page.indices().length / 6;
                stage.add(null, page);
            });
            assertEquals(17, offset[0]);
            var detail = stage.take(false);
            assertEquals(5, detail.waterHeight());
            assertEquals(17 * 216, detail.bytes());
            assertEquals(hit, chunk.snapshot().raycast(-1, .005f, .005f, 1, 0, 0, 0, 3));
            assertEquals(Blocks.LED, chunk.material(1,1,1));
            assertEquals(Blocks.LED, MeshDataGenerator.coarse(chunk).getBlock(0,0,0));
            assertEquals(Blocks.AIR, chunk.material(1,0,0));
        }
    }

    @Test void preflightRejectsBeforeEmittingOverBudgetPage() {
        var chunk = new Chunk();
        chunk.setBlock(0, 0, 0, Blocks.STONE);
        int[] pages = {0};
        var limit = assertThrows(MeshDataGenerator.BudgetExceeded.class,
                () -> MeshDataGenerator.pages(chunk, 2, 5 * 216 - 1, p -> pages[0]++));
        assertEquals(MeshDataGenerator.Limit.PAYLOAD, limit.limit);
        assertEquals(2, pages[0]);
        assertEquals(48L << 20, DetailedMeshScheduler.MAX_RESULT_BYTES);
        assertTrue((DetailedMeshScheduler.PAGE_SLOTS + 1L) * MeshDataGenerator.PAGE_QUADS
                * MeshDataGenerator.QUAD_BYTES + (21L << 20) <= DetailedMeshScheduler.MAX_RESULT_BYTES);
    }

    @Test void staleEditAndCloseReleaseBlockedProducer() throws Exception {
        try (var world = new World(); var scheduler = new DetailedMeshScheduler()) {
            var pos = new ChunkPos(0,0,0);
            var chunk = DensityFixtures.checker(6, 14).chunk();
            world.addChunk(pos, chunk);
            assertTrue(scheduler.request(world, pos));
            awaitFull(scheduler);
            chunk.setBlock(15, 15, 15, Blocks.GLASS);
            assertNull(scheduler.ready(world));
            assertEquals(1, scheduler.rejected);
            assertEquals(0, scheduler.pendingPages());
            assertNull(chunk.getMesh());
            assertTrue(scheduler.request(world, pos));
            awaitFull(scheduler);
            world.unloadChunk(pos);
            assertNull(scheduler.ready(world));
            assertEquals(2, scheduler.rejected);
            assertEquals(0, scheduler.pendingPages());
            world.addChunk(pos, chunk);
            assertTrue(scheduler.request(world, pos));
            awaitFull(scheduler);
            scheduler.close();
            assertEquals(0, scheduler.pendingPages());
            assertEquals(0, scheduler.queued());
            assertTrue(scheduler.error.isEmpty());
        }
    }

    private static void awaitFull(DetailedMeshScheduler scheduler) throws InterruptedException {
        long end = System.nanoTime() + 10_000_000_000L;
        while (scheduler.pendingPages() < DetailedMeshScheduler.PAGE_SLOTS && System.nanoTime() < end)
            Thread.sleep(1);
        assertEquals(DetailedMeshScheduler.PAGE_SLOTS, scheduler.pendingPages());
    }
}
