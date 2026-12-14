package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.util.*;

class FrameBudgetTest {
    private final RenderSettings settings = new RenderSettings();
    private final FakeQueries gpu = new FakeQueries();

    @Test
    void busyFramesSkipQueriesWithoutBlockingOrReusingPendingIds() {
        try (var budget = new FrameBudget(gpu)) {
            assertTrue(Float.isNaN(budget.milliseconds()));
            for (int i = 0; i < 100; i++) {
                budget.begin(settings);
                budget.begin(settings);
                markAtmosphere(budget);
                budget.end();
                budget.end();
            }
            assertEquals(3, gpu.frames.size());
            assertEquals(12, gpu.stamps.size());
            assertEquals(0, budget.samples());
            assertEquals(0, budget.atmosphereSamples());
        }
        assertEquals(gpu.created, gpu.deleted.size());
    }

    @Test
    void completeAtmosphereDoesNotWaitForFrameOrCountSceneSetup() {
        try (var budget = new FrameBudget(gpu)) {
            fillSlots(budget);
            gpu.ready.addAll(gpu.stamps);
            budget.begin(settings);
            assertEquals(0, budget.samples());
            assertEquals(1, budget.atmosphereSamples());
            assertEquals(2, budget.tableLast());
            assertEquals(5, budget.atmosphereLast());
            assertEquals(.2f, budget.tableMilliseconds());
            assertEquals(.5f, budget.atmosphereMilliseconds());
            markAtmosphere(budget);
            assertEquals(16, gpu.stamps.size());
        }
    }

    @Test
    void partialTimestampsStayPendingWhileFrameTimingContinues() {
        try (var budget = new FrameBudget(gpu)) {
            fillSlots(budget);
            gpu.ready.addAll(gpu.stamps.subList(0, 3));
            gpu.ready.add(gpu.frames.get(0));
            budget.begin(settings);
            assertEquals(1, budget.samples());
            assertEquals(20, budget.milliseconds());
            markAtmosphere(budget);
            assertEquals(12, gpu.stamps.size());
            assertEquals(0, budget.atmosphereSamples());
            budget.end();
            gpu.ready.add(gpu.stamps.get(3));
            frames(budget, 3);
            assertEquals(1, budget.atmosphereSamples());
        }
    }

    @Test
    void scaleChangesOnlyOnScheduledFramesWithFreshResults() {
        settings.dynamicResolution = true;
        settings.targetFrameMillis = 10;
        try (var budget = new FrameBudget(gpu)) {
            frames(budget, 30);
            assertEquals(1, settings.renderScale);
            frames(budget, 1); // frame 30 has no available measurement
            gpu.immediate = true;
            frames(budget, 29);
            assertEquals(1, settings.renderScale);
            frames(budget, 1);
            assertEquals(.95f, settings.renderScale);
            settings.dynamicResolution = false;
            frames(budget, 30);
            assertEquals(.95f, settings.renderScale);
        }
    }

    @Test
    void scalingHonorsBothLimitsAndHysteresis() {
        gpu.immediate = true;
        settings.dynamicResolution = true;
        settings.renderScale = .75f;
        settings.minRenderScale = .73f;
        settings.maxRenderScale = .76f;
        try (var budget = new FrameBudget(gpu)) {
            settings.targetFrameMillis = 20;
            frames(budget, 31);
            assertEquals(.75f, settings.renderScale);
            settings.targetFrameMillis = 10;
            frames(budget, 30);
            assertEquals(.73f, settings.renderScale);
            settings.targetFrameMillis = 30;
            frames(budget, 30);
            assertEquals(.76f, settings.renderScale);
        }
    }

    @Test
    void closingAnOpenFrameEndsItsQueryBeforeDeletion() {
        try (var budget = new FrameBudget(gpu)) {
            budget.begin(settings);
        }
        assertEquals(0, gpu.active);
        assertEquals(gpu.created, gpu.deleted.size());
    }

    private void frames(FrameBudget budget, int count) {
        for (int i = 0; i < count; i++) {
            budget.begin(settings);
            budget.end();
        }
    }

    private void fillSlots(FrameBudget budget) {
        for (int i = 0; i < 3; i++) {
            budget.begin(settings);
            markAtmosphere(budget);
            budget.end();
        }
    }

    private void markAtmosphere(FrameBudget budget) {
        gpu.clock = 0;
        budget.atmosphereMark(FrameBudget.TABLE_START);
        gpu.clock = 2_000_000;
        budget.atmosphereMark(FrameBudget.TABLE_END);
        gpu.clock = 12_000_000;
        budget.atmosphereMark(FrameBudget.SKY_START);
        gpu.clock = 15_000_000;
        budget.atmosphereMark(FrameBudget.SKY_END);
    }

    private static final class FakeQueries implements FrameQueries {
        final Map<Integer, Long> pending = new HashMap<>();
        final List<Integer> frames = new ArrayList<>(), stamps = new ArrayList<>();
        final Set<Integer> ready = new HashSet<>(), deleted = new HashSet<>();
        int created, active;
        long clock;
        boolean immediate;

        public int create() {
            return ++created;
        }

        public void beginElapsed(int id) {
            assertEquals(0, active, "Nested elapsed query");
            assertFalse(pending.containsKey(id));
            frames.add(id);
            active = id;
        }

        public void endElapsed() {
            assertNotEquals(0, active);
            pending.put(active, 20_000_000L);
            active = 0;
        }

        public void stamp(int id) {
            stamps.add(id);
            assertNull(pending.put(id, clock), "Overwrote an unread timestamp");
        }

        public boolean available(int id) {
            return immediate || ready.contains(id);
        }

        public long result(int id) {
            assertTrue(available(id), "Read an unavailable GPU result");
            ready.remove(id);
            return pending.remove(id);
        }

        public void delete(int id) {
            assertNotEquals(active, id);
            assertTrue(deleted.add(id), "Deleted a query twice");
        }
    }
}
