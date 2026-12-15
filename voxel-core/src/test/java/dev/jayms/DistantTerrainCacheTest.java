package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.DistantTerrainPlan.Tile;
import java.util.*;
import org.junit.jupiter.api.Test;

class DistantTerrainCacheTest {
    // 256 top faces and 64 border skirts, with 36 floats, 6 indices and 4 layer bytes per face.
    private static final long FLAT_BYTES = 320L * (42 * 4 + 4);
    private final DistantTerrainCache cache = new DistantTerrainCache(384);

    private DistantTerrainPlan plan(int x, int z, int mib) {
        var plan = new DistantTerrainPlan(x, z, 1536f / 1080, 1080, false, 0, 2048, 6);
        cache.replan(plan, x, z, mib);
        return plan;
    }

    private Set<Tile> fill(long cost) {
        var result = new HashSet<Tile>();
        for (int i = 0; i < cache.limit(); i++) {
            var tile = cache.tile(i);
            cache.measure(tile, cost);
            result.add(tile);
        }
        result.removeIf(t -> !cache.admitted(t));
        assertEquals(cache.limit(), cache.firstMissing(result));
        assertTrue(cost * result.size() <= cache.maxBytes());
        assertTrue(result.size() <= cache.maxTiles());
        return result;
    }

    @Test void alignedUltraAdmitsEveryFlatNodeInDependencyOrder() {
        var plan = plan(0, 0, 384);
        assertEquals(4432, cache.wanted());
        var resident = fill(FLAT_BYTES);
        assertEquals(232, resident.size() * FLAT_BYTES / 1048576);
        assertEquals(0, cache.deferred());
        assertEquals(new HashSet<>(plan.tiles()), resident);
        var reached = new HashSet<Tile>();
        for (int i = 0; i < 16; i++) {
            assertEquals(1024, cache.tile(i).size());
            reached.add(cache.tile(i));
        }
        for (int i = 16; i < cache.limit(); i += 4) {
            Tile t = cache.tile(i);
            int s = t.size();
            assertTrue(reached.contains(new Tile(t.x(), t.z(), s * 2)));
            assertEquals(i + 4, cache.groupEnd(i));
            for (int j = 0; j < 4; j++) {
                assertEquals(new Tile(t.x() + j / 2 * s, t.z() + j % 2 * s, s), cache.tile(i + j));
                assertTrue(reached.add(cache.tile(i + j)));
            }
        }
    }

    @Test void pressureKeepsNearbyDetailAndFullCoverageWithoutRetries() {
        var plan = plan(-16, 16, 64);
        assertEquals(2045, cache.limit()); // 25 roots and 505 quartets
        var resident = fill(FLAT_BYTES);
        assertTrue(cache.limit() < 2045);
        assertTrue(resident.contains(new Tile(-16, 16, 16)));
        assertEquals(25L * 1024 * 1024, plan.select(resident).stream()
                .mapToLong(t -> (long) t.size() * t.size()).sum());
        assertEquals(0, (resident.size() - 25) % 4);
        for (int i = 0; i < 10; i++) assertEquals(cache.limit(), cache.firstMissing(resident));
        plan(-16, 16, 64);
        assertEquals(resident.size(), cache.limit());
        assertEquals(cache.limit(), cache.firstMissing(resident));
    }

    @Test void movementAndBudgetChangesReplaceLowerPriorityDescendants() {
        plan(0, 0, 64);
        var old = fill(FLAT_BYTES);
        var target = new Tile(320, 320, 16);
        assertFalse(old.contains(target));
        plan(320, 320, 64);
        assertTrue(cache.admitted(target));
        assertTrue(old.stream().anyMatch(cache::admitted));
        var moved = fill(FLAT_BYTES);
        assertTrue(moved.contains(target));
        assertFalse(moved.contains(new Tile(0, 0, 16)));
        plan(320, 320, 384);
        assertEquals(0, cache.deferred());
        fill(FLAT_BYTES);
        plan(320, 320, 64);
        assertEquals(moved.size(), cache.limit());
    }

    @Test void oversizedSiblingParksWholeGroupUntilAffectedEdit() {
        plan(0, 0, 64);
        int start = 16;
        while (cache.tile(start).step() != 1) start += 4;
        for (int i = 0; i < start + 3; i++) cache.measure(cache.tile(i), FLAT_BYTES);
        Tile edited = cache.tile(start + 3);
        cache.measure(edited, cache.maxBytes());
        assertEquals(start, cache.limit());
        cache.invalidate(t -> t.step() == 1 && t.touches(600, 600));
        assertEquals(start, cache.limit());
        cache.invalidate(t -> t.step() == 1 && t.touches(edited.x() + 1, edited.z() + 1));
        assertTrue(cache.admitted(edited));
        assertEquals(start, cache.groupEnd(start - 1));
    }

    @Test void originTreeEditAndRemovalKeepEveryRootCoveredDuringPacedRebuilds() {
        var terrain = new dev.jayms.net.Terrain(748291, 6);
        var candidate = terrain.treeCandidate(0, 0);
        var edit = new dev.jayms.net.Protocol.Edit(candidate.x(), 30, candidate.z(), 0);
        var plan = plan(0, 0, 384);
        var resident = fill(FLAT_BYTES);
        Tile root = new Tile(0, 0, 1024);
        for (long bytes : new long[]{FLAT_BYTES - 1024, FLAT_BYTES}) {
            long before = cache.reservedBytes();
            var drop = cache.invalidateEdits(t -> DistantTerrainMesher.affected(terrain, t, edit), resident);
            assertTrue(drop.contains(new Tile(0, 0, 16)));
            resident.removeAll(drop);
            assertTrue(resident.contains(root));
            assertTrue(cache.needsBuild(root, resident));
            assertEquals(before - drop.size() * (bytes == FLAT_BYTES ? FLAT_BYTES - 1024 : FLAT_BYTES),
                    cache.reservedBytes());
            int rebuilt = 0;
            while (cache.firstMissing(resident) < cache.limit()) {
                assertCoverage(plan, resident);
                var tile = cache.tile(cache.firstMissing(resident));
                long prior = cache.reservedBytes();
                cache.measure(tile, bytes);
                assertTrue(cache.reservedBytes() >= prior);
                assertTrue(cache.reservedBytes() <= cache.maxBytes());
                if (resident.remove(tile)) cache.retired(tile);
                resident.add(tile);
                assertFalse(cache.needsBuild(tile, resident));
                assertTrue(++rebuilt <= cache.wanted());
            }
            assertTrue(rebuilt >= 7);
            assertCoverage(plan, resident);
            assertEquals((long) cache.wanted() * FLAT_BYTES
                    - (FLAT_BYTES - bytes) * rebuilt, cache.reservedBytes());
        }
    }

    private static void assertCoverage(DistantTerrainPlan plan, Set<Tile> resident) {
        assertEquals(4096L * 4096, plan.select(resident).stream()
                .mapToLong(t -> (long) t.size() * t.size()).sum());
    }
}
