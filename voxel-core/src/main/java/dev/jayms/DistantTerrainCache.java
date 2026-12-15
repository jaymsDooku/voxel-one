package dev.jayms;

import dev.jayms.DistantTerrainPlan.Node;
import dev.jayms.DistantTerrainPlan.Tile;
import java.util.*;
import java.util.function.Predicate;

/**
 * Render-thread admission policy. Each prefix ending at a group boundary covers
 * the roots and retains every fallback ancestor. Unknown costs are zero until
 * measured on the CPU, so new results can only shorten the prefix between plans.
 */
final class DistantTerrainCache {
    private final Map<Tile, Long> measured = new HashMap<>();
    // Dirty coarse meshes stay selectable until swapped on the render thread.
    private final Map<Tile, Long> stale = new HashMap<>();
    private final Map<Tile, Integer> rank = new HashMap<>();
    private final List<Tile> order = new ArrayList<>();
    private int roots, limit, cursor, maxTiles;
    private long reserved, maxBytes;

    DistantTerrainCache(int mib) {
        budget(mib);
    }

    private void budget(int mib) {
        if (mib < 64 || mib > 512) throw new IllegalArgumentException("Invalid terrain cache size");
        maxTiles = mib * 32;
        maxBytes = mib * 1048576L;
    }

    int maxTiles() { return maxTiles; }
    long maxBytes() { return maxBytes; }
    int wanted() { return order.size(); }
    int deferred() { return wanted() - limit; }
    boolean admitted(Tile tile) { Integer index = rank.get(tile); return index != null && index < limit; }

    private static int distance(Tile t, int x, int z) {
        int dx = Math.max(t.x() - x, x - t.x() - t.size());
        int dz = Math.max(t.z() - z, z - t.z() - t.size());
        return Math.max(0, Math.max(dx, dz));
    }

    void replan(DistantTerrainPlan plan, int x, int z, int mib) {
        budget(mib);
        order.clear();
        rank.clear();
        Comparator<Node> priority = Comparator
                .comparingInt((Node n) -> distance(n.tile(), x, z))
                .thenComparing(Comparator.comparingInt((Node n) -> n.tile().size()).reversed())
                .thenComparingInt(n -> n.tile().x())
                .thenComparingInt(n -> n.tile().z());
        var splits = new PriorityQueue<>(priority);
        for (Node root : plan.roots().stream().sorted(priority).toList()) {
            append(root, splits);
        }
        roots = order.size();
        while (!splits.isEmpty()) {
            for (Node child : splits.remove().children()) append(child, splits);
        }
        measured.keySet().retainAll(rank.keySet());
        reset();
    }

    private void append(Node node, Queue<Node> splits) {
        rank.put(node.tile(), order.size());
        order.add(node.tile());
        if (!node.children().isEmpty()) splits.add(node);
    }

    void invalidate(Predicate<Tile> dirty) {
        measured.keySet().removeIf(dirty);
        reset();
    }

    /** Return only fine meshes for immediate removal. Stale parents still cover their children. */
    Set<Tile> invalidateEdits(Predicate<Tile> dirty, Set<Tile> resident) {
        var drop = new HashSet<Tile>();
        for (Tile tile : resident) {
            if (!dirty.test(tile)) continue;
            if (tile.step() == 1) drop.add(tile);
            else if (!stale.containsKey(tile)) stale.put(tile, measured.get(tile));
        }
        invalidate(dirty);
        return drop;
    }

    boolean needsBuild(Tile tile, Set<Tile> resident) {
        return !resident.contains(tile) || stale.containsKey(tile);
    }

    // The old allocation is freed immediately before uploading its replacement.
    // Charge the larger footprint until then, even if sibling uploads span frames.
    private long cost(Tile tile) {
        return Math.max(stale.getOrDefault(tile, 0L), measured.getOrDefault(tile, 0L));
    }

    void retired(Tile tile) {
        Long old = stale.remove(tile);
        if (old != null && admitted(tile) && old > cost(tile)) reset();
    }

    long reservedBytes() { return reserved; }

    private void reset() {
        cursor = 0;
        limit = roots + 4 * ((Math.min(maxTiles, wanted()) - roots) / 4);
        reserved = 0;
        for (int i = 0; i < limit; i++) reserved += cost(order.get(i));
        trim();
    }

    void measure(Tile tile, long bytes) {
        long previous = cost(tile);
        measured.put(tile, bytes);
        reserved += cost(tile) - previous;
        trim();
    }

    private void trim() {
        while (reserved > maxBytes && limit > 0) {
            int count = limit > roots ? 4 : 1;
            for (int i = 0; i < count; i++) reserved -= cost(order.get(--limit));
        }
    }

    // Only advance past uploaded tiles. A replan or invalidation rewinds the cursor.
    int firstMissing(Set<Tile> resident) {
        while (cursor < limit && !needsBuild(order.get(cursor), resident)) cursor++;
        return cursor;
    }

    int groupEnd(int index) {
        return index < roots ? index + 1 : roots + ((index - roots) / 4 + 1) * 4;
    }

    int limit() { return limit; }
    Tile tile(int index) { return order.get(index); }
}
