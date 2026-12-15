package dev.jayms.net;

import java.util.*;
import org.junit.jupiter.api.Test;

import static dev.jayms.net.SustainedTrial.*;
import static org.junit.jupiter.api.Assertions.*;

class SustainedTrialTest {
    @Test void nearestRankRoundsUpAndPreservesOverflow() {
        var h = new TrialStats.Histogram();
        assertThrows(IllegalStateException.class, () -> h.percentile(95));
        for (int i=0;i<100;i++) h.add(i*1_000_000L + 1);
        assertEquals(50,h.percentile(50));
        assertEquals(95,h.percentile(95));
        assertEquals(99,h.percentile(99));
        h.add(20_000_000_001L);
        assertEquals(1,h.overflow);
        assertEquals(20001,h.percentile(100));
    }

    @Test void absoluteScheduleIsIndependentOfExecutionTime() {
        long start = 123456789L;
        for (int i=0;i<4;i++) {
            assertEquals(STEP,deadline(start,i+4)-deadline(start,i));
            assertEquals(7200_000_000_000L,deadline(start,7200*80+i)-deadline(start,i));
        }
    }

    @Test void deferralPreservesEveryDeadlineAndBoundsBacklog() {
        var schedule = new EditSchedule();
        schedule.schedule(123);
        schedule.schedule(1_000_000_123L);
        assertEquals(123,schedule.dispatch());
        schedule.schedule(2_000_000_123L);
        assertEquals(1_000_000_123L,schedule.dispatch());
        assertEquals(2_000_000_123L,schedule.dispatch());
        assertThrows(AssertionError.class,schedule::dispatch);
        for (int i=0;i<4;i++) schedule.schedule(1_000_000_000L*i);
        assertThrows(AssertionError.class,() -> schedule.schedule(4_000_000_000L));
    }

    @Test void incompleteOrLateSamplesCannotPass() {
        var work = new Work();
        var ticks = Map.of("p99",35);
        Arrays.fill(work.moves,20);
        for (int i=0;i<1280;i++) work.lag.add(1);
        for (int i=0;i<16;i++) work.edits.add(150_000_000);
        for (int i=0;i<14*64-1;i++) work.pose.add(200_000_000);
        assertFalse(meetsTargets(work,1,false,ticks));
        work.pose.add(200_000_000);
        assertTrue(meetsTargets(work,1,false,ticks));
        assertFalse(meetsTargets(work,1,false,Map.of("p99",36)));
        work.invalid++;
        assertFalse(meetsTargets(work,1,false,ticks));
        work.invalid--;
        work.moves[63]--;
        assertFalse(meetsTargets(work,1,false,ticks));
    }
}
