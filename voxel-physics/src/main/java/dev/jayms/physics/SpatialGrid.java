package dev.jayms.physics;

import java.util.*;
import java.util.function.Function;

/** Integer cell keys avoid hash aliasing; a body occupies every cell its bounds touch. */
public final class SpatialGrid<T> {
    private static final int MAX_CELLS = 262144;
    private static final int MIN_SLOTS = 16;
    private final float cellSize;

    // Only rebuild changes bucket coordinates or chain links.
    private static final class Bucket<T> {
        int x, y, z;
        Bucket<T> next;
        final ArrayList<T> items = new ArrayList<>(4);
    }
    private final ArrayList<Bucket<T>> buckets = new ArrayList<>();
    private Bucket<T>[] heads = table(MIN_SLOTS);
    private int used;

    @SuppressWarnings("unchecked")
    private static <T> Bucket<T>[] table(int size) {
        return (Bucket<T>[]) new Bucket<?>[size];
    }

    public SpatialGrid(float cellSize) {
        if (!Float.isFinite(cellSize) || cellSize <= 0)
            throw new IllegalArgumentException("Positive cell size required");
        this.cellSize = cellSize;
    }

    private int slot(int x, int y, int z) {
        // Mix full coordinates before masking. Chain lookup always compares all three.
        int hash = x * 0x9e3779b9 + y * 0x85ebca6b + z * 0xc2b2ae35;
        return (hash ^ (hash >>> 16)) & (heads.length - 1);
    }

    private void resize(int size) {
        heads = table(size);
        for (int i = 0; i < used; i++) {
            var b = buckets.get(i);
            int slot = slot(b.x, b.y, b.z);
            b.next = heads[slot];
            heads[slot] = b;
        }
    }

    private Bucket<T> bucket(int x, int y, int z, boolean create) {
        int slot = slot(x, y, z);
        for (var b = heads[slot]; b != null; b = b.next) {
            if (b.x == x && b.y == y && b.z == z) return b;
        }
        if (!create) return null;
        if (used == heads.length / 2) {
            resize(heads.length * 2);
            slot = slot(x, y, z);
        }
        if (used == buckets.size()) buckets.add(new Bucket<>());
        var b = buckets.get(used++);
        b.x = x;
        b.y = y;
        b.z = z;
        b.next = heads[slot];
        heads[slot] = b;
        return b;
    }

    private int coordinate(float value) {
        float scaled = value / cellSize;
        if (scaled <= Integer.MIN_VALUE + 256f || scaled >= Integer.MAX_VALUE - 256f)
            throw new IllegalArgumentException("Broadphase bounds exceed integer grid");
        return (int) Math.floor(scaled);
    }

    static final class Span {
        private int x0, y0, z0, x1, y1, z1;
    }

    /** Compare all six integer limits using the same closed-cell rules as visit. */
    boolean update(Span span, Aabb bounds) {
        int x0 = coordinate(bounds.x0()), y0 = coordinate(bounds.y0()), z0 = coordinate(bounds.z0());
        int x1 = coordinate(bounds.x1()), y1 = coordinate(bounds.y1()), z1 = coordinate(bounds.z1());
        checkSize(x0, y0, z0, x1, y1, z1);
        if (span.x0 == x0 && span.y0 == y0 && span.z0 == z0
                && span.x1 == x1 && span.y1 == y1 && span.z1 == z1) return false;
        span.x0 = x0;
        span.y0 = y0;
        span.z0 = z0;
        span.x1 = x1;
        span.y1 = y1;
        span.z1 = z1;
        return true;
    }

    void validate(Aabb bounds) {
        checkSize(coordinate(bounds.x0()), coordinate(bounds.y0()), coordinate(bounds.z0()),
                coordinate(bounds.x1()), coordinate(bounds.y1()), coordinate(bounds.z1()));
    }

    private static void checkSize(int x0, int y0, int z0, int x1, int y1, int z1) {
        long dx = (long) x1 - x0 + 1, dy = (long) y1 - y0 + 1, dz = (long) z1 - z0 + 1;
        if (dx > MAX_CELLS || dy > MAX_CELLS || dz > MAX_CELLS || dx * dy * dz > MAX_CELLS)
            throw new IllegalArgumentException("Broadphase bounds too large");
    }

    // A null result selects insertion, allowing null items and a single traversal order.
    private void visit(Aabb bounds, T item, LinkedHashSet<T> result) {
        int x0 = coordinate(bounds.x0()), y0 = coordinate(bounds.y0()), z0 = coordinate(bounds.z0());
        int x1 = coordinate(bounds.x1()), y1 = coordinate(bounds.y1()), z1 = coordinate(bounds.z1());
        checkSize(x0, y0, z0, x1, y1, z1);
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) {
            var b = bucket(x, y, z, result == null);
            if (result == null) b.items.add(item);
            else if (b != null) {
                for (int i = 0; i < b.items.size(); i++) result.add(b.items.get(i));
            }
        }
    }

    public void rebuild(Collection<T> bodies, Function<T, Aabb> bounds) {
        Arrays.fill(heads, null);
        for (var bucket : buckets) {
            bucket.next = null;
            var items = bucket.items;
            boolean oversized = items.size() > 256;
            items.clear();
            if (oversized) items.trimToSize();
        }
        used = 0;
        for (T body : bodies) visit(bounds.apply(body), body, null);
        // Discard surplus buckets after shrinkage, including the backing arrays after a large spike.
        if (used < buckets.size()) buckets.subList(used, buckets.size()).clear();
        if (heads.length > MIN_SLOTS && used < heads.length / 8) {
            buckets.trimToSize();
            resize(Math.max(MIN_SLOTS, Integer.highestOneBit(used) * 4));
        }
    }

    public Set<T> query(Aabb bounds) {
        return query(bounds, new LinkedHashSet<>());
    }

    /** Reuse caller-owned scratch between non-overlapping queries, preserving candidate order. */
    public Set<T> query(Aabb bounds, LinkedHashSet<T> result) {
        result.clear();
        visit(bounds, null, result);
        return result;
    }
}
