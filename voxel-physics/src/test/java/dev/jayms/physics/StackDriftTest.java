package dev.jayms.physics;

import java.util.Locale;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Standalone PHY-001 comparison. Run with -DstackDrift=true. */
class StackDriftTest {
    @Test @EnabledIfSystemProperty(named = "stackDrift", matches = "true")
    void measureMinute() {
        var world = PhysicsFixtures.stack();
        for (int i = 0; i < PhysicsFixtures.TICKS; i++) world.step(PhysicsFixtures.DT);
        var boxes = world.bodies.subList(1, world.bodies.size());
        var positions = boxes.stream().map(b -> new Vector3f(b.position)).toList();
        var rotations = boxes.stream().map(b -> new Quaternionf(b.rotation)).toList();
        float horizontal = 0, vertical = 0, angle = 0, speed = 0, spin = 0;
        int sleepingTicks = 0;
        for (int tick = 0; tick < 7200; tick++) {
            world.step(PhysicsFixtures.DT);
            if (boxes.stream().allMatch(b -> b.sleeping)) sleepingTicks++;
            for (int i = 0; i < boxes.size(); i++) {
                var b = boxes.get(i);
                var d = new Vector3f(b.position).sub(positions.get(i));
                horizontal = Math.max(horizontal, (float) Math.hypot(d.x, d.z));
                vertical = Math.max(vertical, Math.abs(d.y));
                var q = new Quaternionf(rotations.get(i)).difference(b.rotation);
                float sine = (float) Math.sqrt(q.x * q.x + q.y * q.y + q.z * q.z);
                angle = Math.max(angle, (float) (2 * Math.atan2(sine, Math.abs(q.w))));
                speed = Math.max(speed, b.velocity.length());
                spin = Math.max(spin, b.angularVelocity.length());
            }
        }
        System.out.printf(Locale.ROOT, "seed=%d settle=%d ticks=7200 horizontal_m=%.9g vertical_m=%.9g "
                + "angle_rad=%.9g speed_mps=%.9g spin_radps=%.9g allSleepingTicks=%d finalSleeping=%d%n",
                PhysicsFixtures.SEED, PhysicsFixtures.TICKS, horizontal, vertical, angle, speed, spin,
                sleepingTicks, boxes.stream().filter(b -> b.sleeping).count());
        assertTrue(Float.isFinite(horizontal + vertical + angle + speed + spin));
    }
}
