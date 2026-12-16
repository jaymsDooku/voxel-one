package dev.jayms.net;

/** World owner only. Reset at the existing owner window boundary. */
final class CrowdWork {
    long planNanos, samePlayers;
    long probed, probeNanos, ranked, rankNanos, refreshNanos, pickups, collisions, pickupNanos, collisionNanos;

    record Sample(long planNanos, long samePlayers, long probed, long probeNanos, long ranked, long rankNanos, long refreshNanos, long pickups, long collisions,
                  long pickupNanos, long collisionNanos) {}

    Sample take() {
        var sample = new Sample(planNanos, samePlayers, probed, probeNanos, ranked, rankNanos, refreshNanos, pickups, collisions, pickupNanos, collisionNanos);
        planNanos = samePlayers = 0;
        probed = probeNanos = ranked = rankNanos = refreshNanos = pickups = collisions = pickupNanos = collisionNanos = 0;
        return sample;
    }
}
