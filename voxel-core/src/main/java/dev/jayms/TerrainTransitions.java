package dev.jayms;

import dev.jayms.DistantTerrainPlan.Tile;
import java.util.*;
import java.util.function.Predicate;

/** Render-thread handoffs. No mesh references, admission changes or upload clocks. */
final class TerrainTransitions {
    static final long DURATION = 400_000_000L;

    private long duration = DURATION;

    void durationMillis(int millis) {
        long next = millis * 1_000_000L;
        if (duration != next) {
            reset();
            duration = next;
        }
    }

    private static final class Family {
        final List<Tile> children;
        long start;
        boolean refining = true;
        float fraction;

        Family(Tile parent,long now) {
            int x=parent.x(), z=parent.z(), s=parent.size()/2;
            children=List.of(new Tile(x,z,s),new Tile(x+s,z,s),new Tile(x,z+s,s),new Tile(x+s,z+s,s));
            start=now;
        }

        boolean available(Predicate<Tile> current) {
            for (Tile child:children) if (!current.test(child)) return false;
            return true;
        }

        boolean advance(boolean split,long now,long duration) {
            long elapsed=Math.min(duration,Math.max(0,now-start));
            if (split!=refining) {
                // Preserve the current threshold and travel back at the same rate.
                elapsed=duration-elapsed;
                start=now-elapsed;
                refining=split;
            }
            fraction=(refining ? elapsed : duration-elapsed)/(float)duration;
            return elapsed<duration;
        }
    }

    private final Map<Tile,Family> active = new HashMap<>();
    private final Set<Tile> drawn = new HashSet<>();

    // Only a previously submitted, opaque parent can initiate a split. Children
    // behind another fade must not start a second, overlapping generation.
    void submitted(Tile tile) {
        if (duration>0 && tile.step()>1 && !active.containsKey(tile) && !active.containsKey(parent(tile)))
            drawn.add(tile);
    }

    void begin(Set<Tile> selected,Predicate<Tile> current,Predicate<Tile> visible,long now) {
        if (duration == 0) return;
        active.entrySet().removeIf(entry -> {
            Tile tile=entry.getKey();
            Family family=entry.getValue();
            boolean split=!selected.contains(tile);
            return (split && !selected.containsAll(family.children))
                    || !current.test(tile) || !family.available(current) || !visible.test(tile)
                    || !family.advance(split,now,duration);
        });
        for (Tile tile:drawn) {
            if (selected.contains(tile) || !DistantTerrainRenderer.siblingsSelected(selected,tile)
                    || !current.test(tile) || !visible.test(tile)) continue;
            Family family=new Family(tile,now);
            if (family.available(current)) active.put(tile,family);
        }
        drawn.clear();
    }

    Set<Tile> parents() { return active.keySet(); }

    float threshold(Tile tile) {
        if (active.isEmpty()) return 1;
        Family family=active.get(tile);
        if (family==null) family=active.get(parent(tile));
        return family==null ? 1 : family.fraction;
    }

    void appendExtras(List<Tile> draws) {
        active.forEach((parent,family) -> {
            if (family.refining) draws.add(parent);
            else draws.addAll(family.children);
        });
    }

    void invalidate(Tile tile) {
        drawn.remove(tile);
        active.remove(tile);
        active.remove(parent(tile));
    }

    void reset() {
        drawn.clear();
        active.clear();
    }

    static Tile parent(Tile tile) {
        int size=2*tile.size();
        return new Tile(Math.floorDiv(tile.x(),size)*size,Math.floorDiv(tile.z(),size)*size,size);
    }
}
