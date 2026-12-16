package dev.jayms;

import dev.jayms.DistantTerrainPlan.Tile;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

/** Render-thread measurements live only for the current quadtree. */
final class TerrainMeasurements {
    private final Map<Tile, Float> errors = new HashMap<>();
    private boolean changed;
    private int passes;
    private long lastPlan;

    double error(Tile tile) {
        Float value = errors.get(tile);
        return value == null ? Double.NaN : value;
    }

    void invalidate(java.util.Set<Tile> dirty) { errors.keySet().removeAll(dirty); }

    void reset() {
        errors.clear();
        changed = false;
    }

    void planned(DistantTerrainPlan plan, long now, boolean adaptive) {
        errors.keySet().retainAll(new HashSet<>(plan.tiles()));
        lastPlan = now;
        passes = adaptive ? passes + 1 : 0;
        changed = false;
    }

    void measure(DistantTerrainPlan plan, Tile tile, float error) {
        // Exact step-one leaves cannot change their split.
        if (tile.step() > 1 && errors.putIfAbsent(tile, error) == null)
            changed |= plan.changesSplit(tile, error);
    }

    boolean due(long now, boolean settled, boolean pressure) {
        // Learn from the initial resident cut even when it fills the cache.
        // Re-ranking deferred siblings repeatedly would evict camera detail.
        int limit = pressure ? 1 : 6;
        return changed && settled && passes < limit && now - lastPlan >= 250_000_000L;
    }
}
