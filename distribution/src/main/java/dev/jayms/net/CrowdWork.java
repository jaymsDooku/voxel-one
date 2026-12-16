package dev.jayms.net;

/** World owner only. Reset at the existing owner window boundary. */
final class CrowdWork {
    long ranked, rankNanos, refreshNanos, pickups, collisions, pickupNanos, collisionNanos;

    record Sample(long ranked, long rankNanos, long refreshNanos, long pickups, long collisions,
                  long pickupNanos, long collisionNanos) {}

    Sample take() {
        var sample = new Sample(ranked, rankNanos, refreshNanos, pickups, collisions, pickupNanos, collisionNanos);
        ranked = rankNanos = refreshNanos = pickups = collisions = pickupNanos = collisionNanos = 0;
        return sample;
    }
}
