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
        // A set bit means that entry also occupies the preceding cell
        // on this axis. Dense buckets fall back to ordinary set insertion.
        long earlierX, earlierY, earlierZ;

        void add(T item, Span span) {
            int index = items.size();
            if (index < Long.SIZE) {
                long bit = 1L << index;
                if (x > span.x0) earlierX |= bit;
                if (y > span.y0) earlierY |= bit;
                if (z > span.z0) earlierZ |= bit;
            }
            items.add(item);
        }

        void collect(int x0, int y0, int z0, LinkedHashSet<T> result) {
            int size = items.size();
            // The first shared cell is the componentwise maximum of the
            // two lower corners. Preserve insertion order within that cell.
            if (size > Long.SIZE || (x == x0 && y == y0 && z == z0)) {
                for (int i = 0; i < size; i++) result.add(items.get(i));
                return;
            }
            long seen = (x > x0 ? earlierX : 0) | (y > y0 ? earlierY : 0) | (z > z0 ? earlierZ : 0);
            long remaining = (-1L >>> (Long.SIZE - size)) & ~seen;
            while (remaining != 0) {
                result.add(items.get(Long.numberOfTrailingZeros(remaining)));
                remaining &= remaining - 1;
            }
        }
    }
    private static final int MAX_TRACKED = 4096;
    private static final class Membership<T> {
        T item;
        final Span span = new Span();
    }
    private final ArrayList<Membership<T>> members = new ArrayList<>();
    private boolean current;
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

    private void insert(Span span, T item) {
        for (int x = span.x0; x <= span.x1; x++)
            for (int y = span.y0; y <= span.y1; y++)
                for (int z = span.z0; z <= span.z1; z++)
                    bucket(x, y, z, true).add(item, span);
    }

    private void visit(Aabb bounds, LinkedHashSet<T> result) {
        int x0 = coordinate(bounds.x0()), y0 = coordinate(bounds.y0()), z0 = coordinate(bounds.z0());
        int x1 = coordinate(bounds.x1()), y1 = coordinate(bounds.y1()), z1 = coordinate(bounds.z1());
        checkSize(x0, y0, z0, x1, y1, z1);
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) {
            var b = bucket(x, y, z, false);
            if (b != null) b.collect(x0, y0, z0, result);
        }
    }

    public void rebuild(Collection<T> bodies, Function<T, Aabb> bounds) {
        refresh(bodies, bounds);
    }

    /** Return true if bucket membership was rebuilt. Always read bounds exactly once
     * per item and compare identity, order and every occupied cell limit. */
    boolean refresh(Collection<T> bodies, Function<T, Aabb> bounds) {
        int size = bodies.size();
        boolean changed = !current || members.size() != size;
        current = false; // A failed bounds callback must invalidate the next comparison.
        if (size <= MAX_TRACKED) {
            while (members.size() < size) members.add(new Membership<>());
            if (members.size() > size) members.subList(size, members.size()).clear();
            int i = 0;
            for (T body : bodies) {
                var member = members.get(i++);
                changed |= member.item != body;
                member.item = body;
                changed |= update(member.span, bounds.apply(body));
            }
            if (!changed) {
                current = true;
                return false;
            }
            clearBuckets();
            for (var member : members) insert(member.span, member.item);
            current = true;
        } else {
            members.clear();
            clearBuckets();
            var span = new Span();
            for (T body : bodies) {
                update(span, bounds.apply(body));
                insert(span, body);
            }
        }
        shrink();
        return true;
    }

    private void clearBuckets() {
        Arrays.fill(heads, null);
        for (var bucket : buckets) {
            bucket.next = null;
            bucket.earlierX = bucket.earlierY = bucket.earlierZ = 0;
            var items = bucket.items;
            boolean oversized = items.size() > 256;
            items.clear();
            if (oversized) items.trimToSize();
        }
        used = 0;
    }

    private void shrink() {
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
        visit(bounds, result);
        return result;
    }
}
