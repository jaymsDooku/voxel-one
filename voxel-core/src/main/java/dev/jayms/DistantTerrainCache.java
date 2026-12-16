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
    private final Map<Tile,Long> since = new HashMap<>();
    private final Set<Tile> blocked = new HashSet<>();
    private int roots, limit, cursor, maxTiles;
    private long reserved, peakReserved, maxBytes;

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
        replan(plan,x,z,mib,new TerrainMeasurements(),0,0,0,Set.of());
    }

    void replan(DistantTerrainPlan plan,int x,int z,int mib,TerrainMeasurements errors,
                int dx,int dz,long frame,Set<Tile> resident) {
        budget(mib);
        order.clear();
        rank.clear();
        var scores=new HashMap<Tile,Double>();
        for (var tile:plan.tiles()) {
            if (needsBuild(tile,resident)) since.putIfAbsent(tile,frame);
            else since.remove(tile);
        }
        var wanted=new HashSet<>(plan.tiles());
        since.keySet().retainAll(wanted);
        blocked.retainAll(wanted);
        Comparator<Node> priority = Comparator
                .comparingDouble((Node n) -> -scores.computeIfAbsent(n.tile(),tile -> {
                    long start=frame;
                    for (var child:n.children())
                        start=Math.min(start,since.getOrDefault(child.tile(),frame));
                    return plan.priority(tile,errors.error(tile),dx,dz,frame-start);
                }))
                .thenComparingInt(n -> distance(n.tile(), x, z))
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
        if (!node.children().isEmpty() && node.children().stream().noneMatch(n -> blocked.contains(n.tile())))
            splits.add(node);
    }

    void invalidate(Predicate<Tile> dirty) {
        measured.keySet().removeIf(dirty);
        blocked.removeIf(dirty);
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

    boolean current(Tile tile) {
        return admitted(tile) && !blocked.contains(tile) && !stale.containsKey(tile);
    }

    boolean needsBuild(Tile tile, Set<Tile> resident) {
        return !blocked.contains(tile) && (!resident.contains(tile) || stale.containsKey(tile));
    }

    // Oversize groups keep their parent. Reconsider on a relevant edit.
    void block(Tile tile) { blocked.add(tile); }
    int blocked() { return blocked.size(); }

    void covered(Tile root,long bytes) {
        long prior=cost(root);
        stale.put(root,bytes);
        reserved+=cost(root)-prior;
        trim();
    }

    void waiting(Tile tile,long frame) { since.putIfAbsent(tile,frame); }
    void installed(Tile tile) { since.remove(tile); }
    long oldest(long frame) {
        long oldest=0;
        for (var entry:since.entrySet()) if (admitted(entry.getKey()))
            oldest=Math.max(oldest,frame-entry.getValue());
        return oldest;
    }
    void resetAge() { since.clear(); }

    // Each tile pays the larger footprint. One extra result of headroom
    // covers the smaller side of an atomic old/new replacement.
    private long cost(Tile tile) {
        return Math.max(stale.getOrDefault(tile, 0L), measured.getOrDefault(tile, 0L));
    }

    void retired(Tile tile) {
        Long old = stale.remove(tile);
        if (old != null && admitted(tile) && old > cost(tile)) reset();
    }

    long peakReservedBytes() { return peakReserved; }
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
        while (reserved > maxBytes-TerrainBuildQueue.RESULT && limit > 0) {
            int count = limit > roots ? 4 : 1;
            for (int i = 0; i < count; i++) reserved -= cost(order.get(--limit));
        }
        peakReserved=Math.max(peakReserved,reserved);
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
