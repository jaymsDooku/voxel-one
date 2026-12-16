package dev.jayms.render;

import static dev.jayms.render.GpuPassTrace.Pass.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.*;
import org.junit.jupiter.api.Test;

class GpuPassTraceTest {
    private final Fake gpu = new Fake();
    private final StringWriter csv = new StringWriter();

    private GpuPassTrace trace() {
        return new GpuPassTrace(gpu, 64, new PrintWriter(csv),UUID.randomUUID());
    }

    private void draw(GpuPassTrace trace, int frame) {
        trace.beginFrame(true, frame, 4);
        trace.begin(FAR);
        trace.end(FAR);
    }

    @Test void delayedColdResultMayArriveAfterWarmOne() {
        try (var trace = trace()) {
            trace.beginFrame(false, 9, 0);
            trace.begin(FAR);
            trace.end(FAR);
            gpu.ready(0, 10);
            draw(trace, 1);
            gpu.ready(2, 75);
            gpu.ready(3, 81);
            draw(trace, 2);
            assertTrue(csv.toString().contains("warm,1,4,FAR,ok,1,75,81,6"));
            assertFalse(csv.toString().contains("cold,9,0,FAR,"));
            gpu.ready(1, 29);
        }
        assertTrue(csv.toString().contains("cold,9,0,FAR,ok,3,10,29,19"));
        assertTrue(csv.toString().contains("warm,2,4,FAR,tail,1,-,-,-"));
        assertTrue(csv.toString().contains("warm,1,4,SEED,absent,0,-,-,-"));
        assertEquals(1+3*values().length,csv.toString().lines().count());
    }

    @Test void saturationIsLocalAndCloseReleasesAllIdsOnce() {
        var trace = trace();
        int count = gpu.live.size();
        for (int i=1; i<=GpuPassTrace.DEPTH+1; i++) draw(trace,i);
        trace.begin(POST);
        trace.end(POST);
        assertEquals(2*(GpuPassTrace.DEPTH+1),gpu.stamps.size());
        assertEquals(count,gpu.created);
        trace.close();
        trace.close();
        assertTrue(gpu.live.isEmpty());
        assertEquals(1,csv.toString().lines().filter(l -> l.contains("FAR,dropped")).count());
        assertTrue(csv.toString().contains("POST,tail"));
    }

    @Test void invalidAndIncompletePairsNeverBecomeDurations() {
        try (var trace = trace()) {
            draw(trace,1);
            gpu.ready(0,23);
            gpu.ready(1,12);
            trace.begin(DETAIL);
            gpu.ready(2,10);
            draw(trace,2);
            gpu.ready(3,30);
            gpu.ready(4,30);
        }
        assertEquals(3,csv.toString().lines().filter(l -> l.contains(",invalid,")).count());
        assertFalse(csv.toString().contains(",ok,"));
    }

    @Test void unsupportedDoesNoGpuWork() {
        try (var trace = new GpuPassTrace(gpu,0,new PrintWriter(csv),UUID.randomUUID())) {
            draw(trace,1);
        }
        assertEquals(0,gpu.created);
        assertEquals(values().length,csv.toString().lines().filter(l -> l.contains(",unsupported,")).count());
    }

    @Test void partialAllocationCleansUp() {
        gpu.failAt = 4;
        assertThrows(IllegalStateException.class,this::trace);
        assertTrue(gpu.live.isEmpty());
    }

    private static final class Fake implements FrameQueries {
        final Set<Integer> live = new HashSet<>(), pending = new HashSet<>();
        final List<Integer> stamps = new ArrayList<>();
        final Map<Integer, Long> results = new HashMap<>();
        int created, failAt;

        public int create() {
            if (++created == failAt) return 0;
            live.add(created);
            return created;
        }
        public void beginElapsed(int id) { fail(); }
        public void endElapsed() { fail(); }
        public void stamp(int id) {
            assertTrue(live.contains(id) && pending.add(id));
            stamps.add(id);
        }
        void ready(int index, long timestamp) { results.put(stamps.get(index),timestamp); }
        public boolean available(int id) {
            assertTrue(pending.contains(id));
            return results.containsKey(id);
        }
        public long result(int id) {
            assertTrue(available(id));
            pending.remove(id);
            return results.remove(id);
        }
        public void delete(int id) { assertTrue(live.remove(id)); }
    }
}
