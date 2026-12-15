package dev.jayms.net;

import java.util.*;
import java.util.function.IntFunction;

/** Directed view of symmetric Sandbox subscriptions. Only accessed under the world lock. */
final class DetailBudget {
    static final int NEAR = 24, FAR = 40;
    private record Candidate(int id, double distanceSquared) {}

    static Map<Integer,Boolean> rank(Protocol.Pose observer, Set<Integer> eligible,
                                     IntFunction<Protocol.Pose> lookup) {
        var candidates = new ArrayList<Candidate>(eligible.size());
        for (int id : eligible) {
            var p = lookup.apply(id);
            double x = (double)p.x()-observer.x(), y = (double)p.y()-observer.y(), z = (double)p.z()-observer.z();
            candidates.add(new Candidate(id, x*x+y*y+z*z));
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
