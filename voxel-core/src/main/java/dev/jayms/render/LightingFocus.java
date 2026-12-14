package dev.jayms.render;

import dev.jayms.World;

/** Per-camera lighting forecast. Samples are supplied by the renderer's frame clock. */
final class LightingFocus {
    private World previousWorld;
    private float previousX, previousZ;
    private long previousTime;
    float motionX, motionZ, requestedX, requestedZ;

    void sample(World world, float x, float z, long now, long latencyNanos) {
        motionX = previousWorld == world ? x - previousX : 0;
        motionZ = previousWorld == world ? z - previousZ : 0;
        if (Math.abs(motionX) > 64 || Math.abs(motionZ) > 64) {
            // A teleport invalidates velocity on both axes.
            motionX = motionZ = 0;
        }
        double elapsed = previousTime == 0 ? 0 : (now - previousTime) / 1e9;
        double horizon = Math.max(.25, latencyNanos / 1e9) * 1.5;
        requestedX = x + lead(motionX, elapsed, horizon);
        requestedZ = z + lead(motionZ, elapsed, horizon);
        previousWorld = world;
        previousX = x;
        previousZ = z;
        previousTime = now;
    }

    private static float lead(float delta, double elapsed, double horizon) {
        if (elapsed <= 0) return 0;
        float velocity = (float) (delta / elapsed);
        if (Math.abs(velocity) < .001f) return 0;
        float forecast = (float) (velocity * horizon) + Math.copySign(24, velocity);
        return Math.max(-80, Math.min(80, forecast));
    }

    void constrain(
            World world,
            SkyVisibilityScheduler.Prepared sky,
            float x,
            float z,
            boolean currentVolume) {
        if (!currentVolume
                || (!SkyVisibilityScheduler.ceilingReady(sky, world, requestedX, requestedZ)
                        && SkyVisibilityScheduler.ceilingReady(sky, world, x, z))) {
            target(x, z);
            return;
        }
        // Clamp around the camera so the old field never pulls a moving target backwards.
        target(
                Math.max(x - 32, Math.min(x + 32, requestedX)),
                Math.max(z - 32, Math.min(z + 32, requestedZ)));
    }

    boolean stationary() {
        return motionX == 0 && motionZ == 0;
    }

    void target(float x, float z) {
        requestedX = x;
        requestedZ = z;
    }

    void reset() {
        previousWorld = null;
        previousTime = 0;
        motionX = motionZ = 0;
    }
}
