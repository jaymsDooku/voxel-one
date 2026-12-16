package dev.jayms.net;

import java.util.*;
import java.util.function.IntFunction;

/** Directed view of symmetric Sandbox subscriptions. Only accessed by the world owner. */
final class DetailBudget {
    static final int NEAR = 24, FAR = 40;
    private record Candidate(int id, double distanceSquared) {}

    private static double distance(Protocol.Pose observer, Protocol.Pose p) {
        double x = (double)p.x()-observer.x(), y = (double)p.y()-observer.y(), z = (double)p.z()-observer.z();
        return x*x+y*y+z*z;
    }

    // Reliable poses from actors outside a directed view need no re-sort.
    // For d > 16 the zero-based rank must be below max(24, countWithin16)+40.
    // Both exclusion counts are monotone, even when eligibility order changes.
    static boolean includes(Protocol.Pose observer, Protocol.Pose actor, Set<Integer> eligible,
                            IntFunction<Protocol.Pose> lookup, CrowdWork work) {
        if (!eligible.contains(actor.id())) return false;
        if (eligible.size() <= NEAR+FAR) return true;
        double target = distance(observer, actor);
        work.probed++;
        if (target <= 256) return true;
        int ahead = 0, outside = 0;
        for (int id : eligible) {
            if (id == actor.id()) continue;
            double d = distance(observer, lookup.apply(id));
            work.probed++;
            if (d > target || (d == target && id > actor.id())) continue;
            ahead++;
            if (d > 256) outside++;
            if (ahead >= NEAR+FAR && outside >= FAR) return false;
        }
        return true;
    }

    static Map<Integer,Boolean> rank(Protocol.Pose observer, Set<Integer> eligible,
                                     IntFunction<Protocol.Pose> lookup) {
        var candidates = new ArrayList<Candidate>(eligible.size());
        for (int id : eligible) {
            candidates.add(new Candidate(id, distance(observer, lookup.apply(id))));
        }
        candidates.sort(Comparator.comparingDouble(Candidate::distanceSquared).thenComparingInt(Candidate::id));
        var view = new LinkedHashMap<Integer,Boolean>();
        int far = 0;
        for (var candidate : candidates) {
            boolean distant = view.size() >= NEAR && candidate.distanceSquared > 16*16;
            if (distant && ++far > FAR) break;
            view.put(candidate.id, distant);
        }
        return view;
    }

    static boolean due(boolean distant, int id, long tick) {
        return !distant || (tick & 3) == (id & 3);
    }
}
