package dev.jayms.physics;

import java.util.*;

/** Reuse grid membership and ordered candidate lists only between contact iterations.
 * CCD and island scheduling always make their own fresh queries. */
final class ContactGrid {
    private static final int MAX_BODIES = 2048, MAX_HITS = 32;

    private static final class Entry {
        RigidBody body;
        final SpatialGrid.Span occupied = new SpatialGrid.Span();
        final SpatialGrid.Span searched = new SpatialGrid.Span();
        final ArrayList<RigidBody> hits = new ArrayList<>(4);
        boolean valid;
    }

    private final SpatialGrid<RigidBody> grid;
    private LinkedHashSet<RigidBody> scratch = new LinkedHashSet<>();
    private final ArrayList<Entry> entries = new ArrayList<>();
    private int previousFirst = -1;
    private boolean enabled, oversized;

    ContactGrid(SpatialGrid<RigidBody> grid) { this.grid = grid; }

    void prepare(List<RigidBody> bodies, int first) {
        int size = bodies.size();
        enabled = size <= MAX_BODIES;
        oversized |= !enabled;
        boolean changed = first != previousFirst || size != entries.size();
        if (enabled) {
            while (entries.size() < size) entries.add(new Entry());
            if (entries.size() > size) entries.subList(size, entries.size()).clear();
            for (int i = 0; i < size; i++) {
                var entry = entries.get(i);
                var body = bodies.get(i);
                changed |= entry.body != body;
                entry.body = body;
                if (i < first) grid.validate(body.bounds());
                else changed |= grid.update(entry.occupied, body.bounds());
            }
            if (!changed) return;
            for (var entry : entries) entry.valid = false;
        } else {
            for (int i = 0; i < first; i++) grid.validate(bodies.get(i).bounds());
        }
        previousFirst = enabled ? first : -1;
        grid.rebuild(bodies.subList(first, size), RigidBody::bounds);
    }

    Collection<RigidBody> query(int index, Aabb box) {
        if (!enabled) return grid.query(box, scratch);
        var entry = entries.get(index);
        // Earlier pair corrections can move this body after prepare().
        if (!grid.update(entry.searched, box) && entry.valid) return entry.hits;
        grid.query(box, scratch);
        entry.hits.clear();
        entry.valid = scratch.size() <= MAX_HITS;
        if (!entry.valid) return scratch;
        for (var body : scratch) entry.hits.add(body);
        return entry.hits;
    }

    void finish() {
        previousFirst = -1;
        if (!oversized) scratch.clear();
        else scratch = new LinkedHashSet<>();
        oversized = false;
        for (var entry : entries) {
            entry.body = null;
            entry.hits.clear();
        }
    }
}
