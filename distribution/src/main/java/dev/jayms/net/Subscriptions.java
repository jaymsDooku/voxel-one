package dev.jayms.net;

import java.util.*;
import java.util.function.Function;

/** World owner only. Player visibility is symmetric. Drop IDs occupy a separate namespace. */
final class Subscriptions {
    enum Mode { OFF, SHADOW, FILTER }
    private final SpatialIndex index;
    private final Function<Integer,Protocol.Pose> pose;
    private final Function<Integer,ItemDrop> drop;
    private final int enter, exit;
    private final Map<Integer, Set<Integer>> neighbors = new HashMap<>();
    private final Map<Integer, Set<Integer>> visible = new HashMap<>(), watchers = new HashMap<>();

    Subscriptions(SpatialIndex index, Function<Integer,Protocol.Pose> pose, Function<Integer,ItemDrop> drop,
                  int enter, int exit) {
        this.index = index;
        this.pose = pose;
        this.drop = drop;
        this.enter = enter;
        this.exit = exit;
    }

    record View(Set<Integer> players, Set<Integer> drops) {}
    View current(int id) {
        return new View(neighbors.getOrDefault(id, Set.of()), visible.getOrDefault(id, Set.of()));
    }

    private static double square(double x) { return x*x; }

    private boolean sees(Protocol.Pose p, float x, float y, float z, boolean retained, boolean item) {
        double horizontal = square((double)p.x()-x) + square((double)p.z()-z);
        double dy = (double)y-p.y();
        if (horizontal + square(dy) <= square(retained ? exit : enter)) return true;
        // Shared edit: two 7-block eye rays plus cell diagonal. Also covers an
        // actor occupying the target cell. Pickup uses the authority's raised center.
        return item ? horizontal + square(dy-.7) <= 4 : horizontal + square(dy) <= 256;
    }

    // Stage without publishing any links until admission wins. Previous links
    // also cover teleports and release of an interaction outside the visual range.
    View plan(Protocol.Pose p, View prior) {
        return new View(players(p,prior.players), items(p,prior.drops));
    }

    // Dense views often keep the same links across many successive moves.
    // Bound the scan by existing fan-out. Check both entering and retained
    // neighbors, and count survivors so a departed ID cannot stay in the set.
    private boolean samePlayers(Protocol.Pose p, Set<Integer> prior) {
        var ids = index.trackedPlayers();
        if (ids.size() > 3 * prior.size()) return false;
        int kept = 0;
        for (Integer id : ids) {
            if (id == p.id()) continue;
            var q = pose.apply(id);
            boolean retained = prior.contains(id);
            if (retained != (q != null && sees(p,q.x(),q.y(),q.z(),retained,false))) return false;
            if (retained) kept++;
        }
        return kept == prior.size();
    }

    private Set<Integer> players(Protocol.Pose p, Set<Integer> prior) {
        if (samePlayers(p,prior)) return prior;
        var players = index.players(p.x(),p.y(),p.z(),Math.max(enter,16));
        players.remove(p.id());
        players.addAll(prior);
        players.removeIf(id -> {
            var q = pose.apply(id);
            return q == null || !sees(p,q.x(),q.y(),q.z(),prior.contains(id),false);
        });
        return players;
    }

    private Set<Integer> items(Protocol.Pose p, Set<Integer> prior) {
        var ids = index.trackedDrops();
        if (ids.isEmpty()) return Set.of();
        // For small active drop lists the grid visit alone costs more than
        // checking every drop. Keep the grid path for large item populations.
        var items = ids.size() <= 16 ? new HashSet<>(ids) : index.drops(p,Math.max(enter,3));
        items.addAll(prior);
        items.removeIf(id -> {
            var d = drop.apply(id);
            return d == null || !sees(p,d.x(),d.y(),d.z(),prior.contains(id),true);
        });
        return items;
    }

    private static void replace(Map<Integer, Set<Integer>> map, int key, Set<Integer> ids) {
        if (ids.isEmpty()) map.remove(key);
        else map.put(key,ids);
    }

    private static void reverse(Map<Integer, Set<Integer>> map, int id, Set<Integer> old, Set<Integer> next) {
        for (int key : old) if (!next.contains(key)) {
            var set = map.get(key);
            set.remove(id);
            if (set.isEmpty()) map.remove(key);
        }
        for (int key : next) if (!old.contains(key))
            map.computeIfAbsent(key, ignored -> new HashSet<>()).add(id);
    }

    void install(int id, View next) {
        var old = current(id);
        if (old.players != next.players) {
            reverse(neighbors,id,old.players,next.players);
            replace(neighbors,id,next.players);
        }
        reverse(watchers,id,old.drops,next.drops);
        replace(visible,id,next.drops);
    }

    Set<Integer> watching(int id) { return watchers.getOrDefault(id,Set.of()); }

    Set<Integer> update(ItemDrop d) {
        var old = watching(d.id());
        Set<Integer> next = new HashSet<>();
        if (d.count() > 0) {
            next = index.players(d.x(),d.y(),d.z(),Math.max(enter,3));
            next.addAll(old);
            next.removeIf(id -> !sees(pose.apply(id),d.x(),d.y(),d.z(),old.contains(id),true));
        }
        reverse(visible,d.id(),old,next);
        replace(watchers,d.id(),next);
        return next;
    }
}
