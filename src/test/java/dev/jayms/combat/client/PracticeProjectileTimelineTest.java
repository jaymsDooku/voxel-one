package dev.jayms.combat.client;

import dev.jayms.combat.CombatEngine.Item;
import dev.jayms.combat.practice.PracticeMatch.Missile;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PracticeProjectileTimelineTest {
    @Test void interpolatesFlightToConfirmedImpactAndThenKeepsTheEmbeddedArrowStationary() {
        var arrows = new PracticeProjectileTimeline();
        arrows.observe(30, List.of(arrow(3, true, false)), 0);
        assertEquals(3, arrows.sample(0).get(0).x());
        assertTrue(arrows.sample(0).get(0).critical());
        arrows.observe(31, List.of(arrow(5, false, true)), 50_000_000);
        assertEquals(4, arrows.sample(75_000_000).get(0).x());
        assertTrue(arrows.sample(75_000_000).get(0).embedded());
        assertEquals(5, arrows.sample(200_000_000).get(0).x());
        assertEquals(2, arrows.sample(200_000_000).get(0).vx());
        arrows.observe(32, List.of(), 200_000_000);
        assertTrue(arrows.sample(200_000_000).isEmpty());
    }

    @Test void aLegacyFlightCanInferDirectionFromConsecutiveCoordinates() {
        var arrows = new PracticeProjectileTimeline();
        arrows.observe(1, List.of(new Missile(4, Item.ARROW, 5, 5, 5)), 0);
        arrows.observe(2, List.of(new Missile(4, Item.ARROW, 5, 4, 7)), 50_000_000);
        var presented = arrows.sample(75_000_000).get(0);
        assertEquals(-1, presented.vy());
        assertEquals(2, presented.vz());
        assertEquals(6, presented.z());
    }

    @Test void concurrentBottlesKeepTheirIdentityAndDisappearOnSplash() {
        var flights = new PracticeProjectileTimeline();
        for (int step = 0; step < 2; step++) {
            flights.observe(10 + step, List.of(new Missile(1, Item.HEALING, step, 2, 3),
                    new Missile(2, Item.POISON, 6, 2 - step, 0),
                    new Missile(3, Item.SLOWNESS, 7, 3, step)), step * 50_000_000L);
        }
        var bottles = flights.sample(75_000_000);
        assertEquals(3, bottles.size());
        for (var bottle : bottles) {
            switch (bottle.item()) {
                case HEALING -> assertEquals(.5f, bottle.x());
                case POISON -> assertEquals(1.5f, bottle.y());
                case SLOWNESS -> assertEquals(.5f, bottle.z());
                default -> fail("Unexpected projectile");
            }
        }
        flights.observe(12, List.of(), 100_000_000);
        assertTrue(flights.sample(100_000_000).isEmpty());
    }

    private static Missile arrow(float x, boolean critical, boolean embedded) {
        return new Missile(1, Item.ARROW, x, 3, 4, 2, 0, 0, critical, embedded);
    }
}
