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
        // Only step-one meshes include edits. Those already use exact geometry.
        if (tile.step() > 1 && errors.putIfAbsent(tile, error) == null)
            changed |= plan.changesSplit(tile, error);
    }

    boolean due(long now, boolean drained) {
        return changed && drained && passes < 6 && now - lastPlan >= 250_000_000L;
    }
}
