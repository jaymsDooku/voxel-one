package dev.jayms.net;

import java.util.*;
import java.util.function.IntFunction;

/** Server monitor only. Player visibility is symmetric. Drop IDs occupy a separate namespace. */
final class Subscriptions {
    enum Mode { OFF, SHADOW, FILTER }
    private final SpatialIndex index;
    private final IntFunction<Protocol.Pose> pose;
    private final IntFunction<ItemDrop> drop;
    private final int enter, exit;
    private final Map<Integer, Set<Integer>> neighbors = new HashMap<>();
    private final Map<Integer, Set<Integer>> visible = new HashMap<>(), watchers = new HashMap<>();

    Subscriptions(SpatialIndex index, IntFunction<Protocol.Pose> pose, IntFunction<ItemDrop> drop,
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
        var players = index.players(p.x(),p.y(),p.z(),Math.max(enter,16));
        players.remove(p.id());
        players.addAll(prior.players);
        players.removeIf(id -> {
            var q = pose.apply(id);
            return q == null || !sees(p,q.x(),q.y(),q.z(),prior.players.contains(id),false);
        });
        var items = index.drops(p,Math.max(enter,3));
        items.addAll(prior.drops);
        items.removeIf(id -> {
            var d = drop.apply(id);
            return d == null || !sees(p,d.x(),d.y(),d.z(),prior.drops.contains(id),true);
        });
        return new View(players,items);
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
        reverse(neighbors,id,old.players,next.players);
        reverse(watchers,id,old.drops,next.drops);
        replace(neighbors,id,next.players);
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
