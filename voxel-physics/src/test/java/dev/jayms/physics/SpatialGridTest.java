package dev.jayms.physics;

import java.util.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SpatialGridTest {
    private record Key(int x, int y, int z) {}

    // Original cell enumeration, independent of the grid's hash and bucket storage.
    private static List<Key> keys(Aabb b) {
        var result = new ArrayList<Key>();
        for (int x = (int) Math.floor(b.x0()/2); x <= Math.floor(b.x1()/2); x++)
            for (int y = (int) Math.floor(b.y0()/2); y <= Math.floor(b.y1()/2); y++)
                for (int z = (int) Math.floor(b.z0()/2); z <= Math.floor(b.z1()/2); z++)
                    result.add(new Key(x, y, z));
        return result;
    }

    private static int compare(SpatialGrid<Aabb> grid, List<Aabb> boxes) {
        var reference = new HashMap<Key, List<Aabb>>();
        for (var box : boxes) for (var key : keys(box))
            reference.computeIfAbsent(key, k -> new ArrayList<>()).add(box);
        grid.rebuild(boxes, box -> box);
        var scratch = new LinkedHashSet<Aabb>();
        int visits = 0;
        for (var box : boxes) {
            var expected = new LinkedHashSet<Aabb>();
            for (var key : keys(box)) expected.addAll(reference.get(key));
            assertSame(scratch, grid.query(box, scratch));
            assertEquals(List.copyOf(expected), List.copyOf(scratch));
            visits += scratch.size();
        }
        return visits;
    }

    @Test void matchesEveryScalingQueryInBothOrders() {
        var grid = new SpatialGrid<Aabb>(2);
        var boxes = new ArrayList<Aabb>();
        for (int i = 0; i < 1024; i++) {
            int packed = (i * 4051 + ScalingReport.SEED) & 4095;
            int x = packed & 15, y = packed >>> 8, z = packed >>> 4 & 15;
            boxes.add(new Aabb(x, y, z, x+1, y+1, z+1));
        }
        assertEquals(15618, compare(grid, boxes));
        Collections.reverse(boxes);
        assertEquals(15618, compare(grid, boxes));
        var random = new Random(42);
        boxes.clear();
        for (int i = 0; i < 1024; i++) {
            int x = random.nextInt(80)-40, y = random.nextInt(80)-40, z = random.nextInt(80)-40;
            boxes.add(new Aabb(x, y, z, x+4, y+2, z+2));
        }
        compare(grid, boxes);
    }

    @Test void equalItemsAndClosedNegativeBoundaries() {
        var grid = new SpatialGrid<String>(2);
        var a = new String("same");
        var b = new String("same");
        var left = new Aabb(-4, 0, 0, -2, 0, 0);
        var right = new Aabb(-2, 0, 0, 0, 0, 0);
        grid.rebuild(List.of(b, a), item -> item == a ? left : right);
        var saved = grid.query(left);
        assertEquals(1, saved.size());
        assertSame(a, saved.iterator().next());
        assertSame(b, grid.query(right).iterator().next());
        assertTrue(grid.query(new Aabb(-.001f, -1, 0, -.001f, -.001f, 0)).isEmpty());
        grid.rebuild(List.of(), item -> left);
        assertTrue(grid.query(left).isEmpty());
        assertSame(a, saved.iterator().next());
    }

    @Test void shrinkAndMoveRetiresOldCoordinates() {
        var grid = new SpatialGrid<Integer>(1);
        var many = new Aabb(-4096, 0, 0, 4096, 0, 0);
        var origin = new Aabb(0, 0, 0, 0, 0, 0);
        grid.rebuild(List.of(1), i -> many);
        grid.rebuild(Collections.nCopies(1024, 2), i -> origin);
        assertTrue(grid.query(new Aabb(-4096, 0, 0, -1, 0, 0)).isEmpty());
        assertEquals(Set.of(2), grid.query(many));
        for (int x = 1; x <= 2048; x++) {
            var moved = new Aabb(x, 0, 0, x, 0, 0);
            grid.rebuild(List.of(x), i -> moved);
            assertEquals(Set.of(x), grid.query(moved));
            assertTrue(grid.query(origin).isEmpty());
        }
        assertEquals(Set.of(2048), grid.query(many));
    }

    @Test void refreshChecksIdentityOrderAndSpansEvenAfterFailedRead() {
        var grid = new SpatialGrid<String>(2);
        var a = new String("same");
        var b = new String("same");
        var near = new Aabb(0, 0, 0, 1, 1, 1);
        var shifted = new Aabb(.1f, 0, 0, 1, 1, 1);
        var far = new Aabb(4, 0, 0, 5, 1, 1);
        assertTrue(grid.refresh(List.of(a, b), item -> near));
        var visited = new ArrayList<String>();
        assertFalse(grid.refresh(List.of(a, b), item -> {
            visited.add(item);
            return shifted;
        }));
        assertEquals(2, visited.size());
        assertSame(a, visited.get(0));
        assertSame(b, visited.get(1));
        assertTrue(grid.refresh(List.of(b, a), item -> near));
        assertSame(b, grid.query(near).iterator().next());
        assertThrows(IllegalArgumentException.class, () -> grid.refresh(List.of(b, a), item -> {
            if (item == a) throw new IllegalArgumentException();
            return far;
        }));
        assertTrue(grid.refresh(List.of(b, a), item -> item == b ? far : near));
        assertSame(b, grid.query(far).iterator().next());
        assertSame(a, grid.query(near).iterator().next());
        grid.rebuild(Collections.nCopies(4097, a), item -> far);
        assertSame(a, grid.query(far).iterator().next());
        grid.rebuild(List.of(), item -> near);
        assertTrue(grid.query(far).isEmpty());
    }

    @Test void boundsAreCheckedBeforeTraversal() {
        var grid = new SpatialGrid<Integer>(1);
        for (var invalid : List.of(new Aabb(-2.147483648e9f,0,0,0,0,0),
                new Aabb(0,0,0,2147483392f,0,0), new Aabb(-2e9f,-2e9f,-2e9f,2e9f,2e9f,2e9f),
                new Aabb(0,0,0,262144,0,0), new Aabb(0,0,0,64,63,63))) {
            assertThrows(IllegalArgumentException.class, () -> grid.query(invalid));
            assertThrows(IllegalArgumentException.class, () -> grid.rebuild(List.of(1), i -> invalid));
        }
        assertTrue(grid.query(new Aabb(0,0,0,63,63,63)).isEmpty());
    }

    @Test void firstSharedCellMatchesOrderedOracleAcrossMaskAndTrackingLimits() {
        var grid = new SpatialGrid<String>(2);
        var random = new Random(377);
        var scratch = new LinkedHashSet<String>();
        var shared = new String("duplicate");
        for (int size : new int[]{63,64,65,4097,64,1,0,80}) {
            var items = new ArrayList<String>();
            var bounds = new ArrayList<Aabb>();
            for (int i = 0; i < size; i++) {
                // Repeated occurrences of the same object may occupy different cells.
                items.add(i%17 == 0 ? shared : new String("value" + i%137));
                int x = random.nextInt(3)-2, y = random.nextInt(3)-2, z = random.nextInt(3)-2;
                bounds.add(new Aabb(x,y,z,2,2,2));
            }
            for (int round = 0; round < 2; round++) {
                if (round == 1) Collections.reverse(items);
                var oracle = new HashMap<Key,List<String>>();
                for (int i = 0; i < size; i++) {
                    for (var cell : keys(bounds.get(i)))
                        oracle.computeIfAbsent(cell, key -> new ArrayList<>()).add(items.get(i));
                }
                var it = bounds.iterator();
                grid.rebuild(items, unused -> it.next());
                assertFalse(it.hasNext());
                for (var query : List.of(new Aabb(-2,-2,-2,2,2,2), new Aabb(-2,0,-2,1,1,0),
                        new Aabb(0,0,0,2,2,2), new Aabb(2,2,2,2,2,2))) {
                    var expected = new LinkedHashSet<String>();
                    for (var cell : keys(query)) expected.addAll(oracle.getOrDefault(cell,List.of()));
                    scratch.add("stale");
                    assertSame(scratch, grid.query(query,scratch));
                    assertEquals(expected.size(),scratch.size());
                    var actual = scratch.iterator();
                    for (var item : expected) assertSame(item,actual.next());
                }
            }
        }
    }
}
