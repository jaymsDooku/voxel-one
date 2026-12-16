package dev.jayms.net;

/** World owner only. Reset at the existing owner window boundary. */
final class CrowdWork {
    long probed, probeNanos, ranked, rankNanos, refreshNanos, pickups, collisions, pickupNanos, collisionNanos;

    record Sample(long probed, long probeNanos, long ranked, long rankNanos, long refreshNanos, long pickups, long collisions,
                  long pickupNanos, long collisionNanos) {}

    Sample take() {
        var sample = new Sample(probed, probeNanos, ranked, rankNanos, refreshNanos, pickups, collisions, pickupNanos, collisionNanos);
        probed = probeNanos = ranked = rankNanos = refreshNanos = pickups = collisions = pickupNanos = collisionNanos = 0;
        return sample;
    }
}
