package dev.jayms.net;

import dev.jayms.ChunkPos;
import dev.jayms.net.model.ModelLibrary;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/** Confined to the world owner. Cells contain IDs only, so exact tests always use current poses. */
final class SpatialIndex {
    // Column regions are an optional second level of the index. All halo
    // lookups and membership changes still run on the same owner.
    private record Region(int x, int z) {
        static Region of(ChunkPos key) {
            return new Region(Math.floorDiv(key.chunkX(), 8), Math.floorDiv(key.chunkZ(), 8));
        }
    }

    private static final class Grid {
        final Map<Region, Map<ChunkPos, Set<Integer>>> regions;

        Grid(boolean partition) { regions = partition ? new HashMap<>() : null; }

        Map<ChunkPos, Set<Integer>> lookup(ChunkPos key) {
            return regions == null ? cells : regions.getOrDefault(Region.of(key), Map.of());
        }

        final Map<Integer, ChunkPos> membership = new HashMap<>();
        final Set<Integer> ids = Collections.unmodifiableSet(membership.keySet());
        final Map<ChunkPos, Set<Integer>> cells = new HashMap<>();

        static ChunkPos cell(double x, double y, double z) {
            return ChunkPos.fromBlock((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        }

        void move(int id, float x, float y, float z) {
            var next = cell(x, y, z);
            if (next.equals(membership.get(id))) return;
            remove(id);
            membership.put(id, next);
            var target = regions == null ? cells :
                    regions.computeIfAbsent(Region.of(next), ignored -> new HashMap<>());
            target.computeIfAbsent(next, ignored -> new HashSet<>()).add(id);
        }

        void remove(int id) {
            var old = membership.remove(id);
            if (old == null) return;
            var source = lookup(old);
            var bucket = source.get(old);
            bucket.remove(id);
            if (bucket.isEmpty()) source.remove(old);
            if (regions != null && source.isEmpty()) regions.remove(Region.of(old));
        }

        Set<Integer> query(float x, float y, float z, int radius) {
            var ids = new HashSet<Integer>();
            visit(cell((double)x-radius, (double)y-radius, (double)z-radius),
                    cell((double)x+radius, (double)y+radius, (double)z+radius),
                    key -> ids.addAll(lookup(key).get(key)));
            return ids;
        }

        void visit(ChunkPos min, ChunkPos max, Consumer<ChunkPos> visit) {
            for (int x = min.chunkX(); x <= max.chunkX(); x++)
                for (int y = min.chunkY(); y <= max.chunkY(); y++)
                    for (int z = min.chunkZ(); z <= max.chunkZ(); z++) {
                        var key = new ChunkPos(x, y, z);
                        if (lookup(key).containsKey(key)) visit.accept(key);
                    }
        }
    }

    final CrowdWork work = new CrowdWork();
    private final Grid players, drops;
    private final IntFunction<Protocol.Pose> pose;

    SpatialIndex(IntFunction<Protocol.Pose> pose) {
        this(pose, false);
    }

    int regionCount() { return players.regions.size() + drops.regions.size(); }

    SpatialIndex(IntFunction<Protocol.Pose> pose, boolean partition) {
        players = new Grid(partition);
        drops = new Grid(partition);
        this.pose = pose;
    }

    Set<Integer> players(float x, float y, float z, int radius) {
        return players.query(x, y, z, radius);
    }

    Set<Integer> drops(Protocol.Pose p, int radius) {
        return drops.query(p.x(), p.y(), p.z(), radius);
    }

    // Owner-only views, never retained in a subscription.
    Set<Integer> trackedPlayers() { return players.ids; }
    Set<Integer> trackedDrops() { return drops.ids; }

    void track(Protocol.Pose p) { players.move(p.id(), p.x(), p.y(), p.z()); }
    void track(ItemDrop d) { drops.move(d.id(), d.x(), d.y(), d.z()); }
    void leave(int id) { players.remove(id); }
    void collected(int id) { drops.remove(id); }

    // Build once per tick in player ID order. A drop may fall .3 before its distance test.
    // Round the bounds out to whole blocks (radius 2, center y + .7) to cover float rounding.
    final class Pickups {
        private final Map<ChunkPos, List<Integer>> candidates = new HashMap<>();

        Pickups() {
            if (drops.ids.isEmpty()) return;
            for (int id : new TreeSet<>(players.membership.keySet())) {
                var p = pose.apply(id);
                drops.visit(Grid.cell(p.x() - 3., p.y() - 2., p.z() - 3.),
                        Grid.cell(p.x() + 3., p.y() + 4., p.z() + 3.),
                        key -> candidates.computeIfAbsent(key, ignored -> new ArrayList<>()).add(id));
            }
        }

        // Called with the post-gravity position while membership still refers to the old cell.
        Pickup transfer(ItemDrop d, IntFunction<Inventory> inventory) {
            var nearby = candidates.get(drops.membership.get(d.id()));
            if (nearby == null) return null;
            for (int id : nearby) {
                work.pickups++;
                var p = pose.apply(id);
                double distance =
                        Math.pow(d.x() - p.x(), 2)
                                + Math.pow(d.y() - p.y() - .7, 2)
                                + Math.pow(d.z() - p.z(), 2);
                if (distance > 4) continue;
                int remaining = inventory.apply(id).add(d.type(), d.count());
                if (remaining < d.count()) return new Pickup(id, remaining);
            }
            return null;
        }
    }

    record Pickup(int player, int remaining) {}

    // Expand by the player radius and height, rounded out for model-space float arithmetic.
    private List<Integer> nearby(int x, int y, int z, int width, int height, int depth) {
        var ids = new ArrayList<Integer>();
        players.visit(Grid.cell(x - 1., y - 2., z - 1.),
                Grid.cell(x + 1. + width, y + (double) height, z + 1. + depth),
                key -> ids.addAll(players.lookup(key).get(key)));
        return ids;
    }

    boolean occupied(int x, int y, int z, int width, int depth) {
        for (int id : nearby(x, y, z, width, 7, depth)) {
            work.collisions++;
            var p = pose.apply(id);
            if (p.x() + .3 > x && p.x() - .3 < x + width
                    && p.z() + .3 > z && p.z() - .3 < z + depth
                    && p.y() + 1.8 > y && p.y() < y + 7) return true;
        }
        return false;
    }

    boolean occupied(Protocol.Edit e, ModelLibrary models) {
        for (int id : nearby(e.x(), e.y(), e.z(), 1, 1, 1)) {
            work.collisions++;
            if (overlaps(pose.apply(id), e, models)) return true;
        }
        return false;
    }

    static boolean overlaps(Protocol.Pose p, Protocol.Edit e, ModelLibrary models) {
        if (e.depth() > 0)
            return p.x() + .3 > e.minX()
                    && p.x() - .3 < e.minX() + e.size()
                    && p.y() + 1.8 > e.minY()
                    && p.y() < e.minY() + e.size()
                    && p.z() + .3 > e.minZ()
                    && p.z() - .3 < e.minZ() + e.size();
        var model = models.get(e.type());
        if (model != null)
            return model.definition()
                    .voxels()
                    .intersects(
                            p.x() - .3f - e.x(),
                            p.y() - e.y(),
                            p.z() - .3f - e.z(),
                            p.x() + .3f - e.x(),
                            p.y() + 1.8f - e.y(),
                            p.z() + .3f - e.z());
        return p.x() + .3 > e.x()
                && p.x() - .3 < e.x() + 1
                && p.y() + 1.8 > e.y()
                && p.y() < e.y() + 1
                && p.z() + .3 > e.z()
                && p.z() - .3 < e.z() + 1;
    }
}
