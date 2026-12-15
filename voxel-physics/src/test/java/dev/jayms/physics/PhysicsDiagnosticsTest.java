package dev.jayms.physics;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class PhysicsDiagnosticsTest {
    private static final float DT = PhysicsClock.DT;

    @Test void overloadPauseAndDrainKeepExactTime() {
        var clock = new PhysicsClock();
        var seen = new ArrayList<Long>();
        clock.advance(1_000_000_000L, false, seen::add);
        assertEquals(List.of(0L, 1L, 2L, 3L, 4L), seen);
        assertEquals(5, clock.executed());
        assertEquals(115, clock.deferredTicks());
        clock.advance(1_000_000_000L, true, seen::add);
        assertEquals(0, clock.executed());
        assertEquals(115, clock.deferredTicks());
        for (int i = 0; i < 23; i++) clock.advance(0, false, seen::add);
        assertEquals(0, clock.deferredTicks());
        assertEquals(120, seen.size());
        for (int i = 0; i < 120; i++) assertEquals((long)i, seen.get(i));
        clock.advance(8_333_333, false, seen::add);
        assertEquals(0, clock.executed());
        clock.advance(1, false, seen::add);
        assertEquals(1, clock.executed());
        assertEquals(80, clock.remainderUnits());
        assertThrows(IllegalArgumentException.class, () -> clock.advance(-1, false, seen::add));
    }

    @Test void replayObserversDoNotChangeHashesEventsOrSnapshotRestoration() {
        for (var world : List.of(PhysicsFixtures.stack(), PhysicsFixtures.bridge())) {
            var baseline = new PhysicsReplay(world, 5);
            baseline.submit(new PhysicsReplay.Impulse(0, 2, 1, 1, .03f, 0, 0));
            baseline.submit(new PhysicsReplay.Impulse(225, 2, 2, 2, .02f, 0, 0));
            var initial = baseline.snapshot();
            var expected = new ArrayList<PhysicsReplay.Tick>();
            for (int tick = 0; tick < 360; tick++) expected.add(baseline.step());
            for (int fps : new int[]{30, 60, 144}) {
                var replay = initial.restore();
                var d = new PhysicsDiagnostics();
                replay.diagnostics(d);
                long previous = 0;
                int count = 0;
                for (int frame = 1; frame <= fps * 3; frame++) {
                    long now = frame * 1_000_000_000L / fps;
                    var result = replay.advance(now - previous);
                    previous = now;
                    for (var tick : result.ticks()) assertEquals(expected.get(count++), tick);
                    if (count > 0) assertEquals(count - 1, d.latest().index());
                    if (frame == fps + 1) {
                        replay = replay.snapshot().restore();
                        replay.diagnostics(d);
                    }
                }
                assertEquals(360, count);
                assertTrue(d.worst().totalNanos() >= d.latest().totalNanos());
            }
            var replay = initial.restore();
            var observer = new PhysicsDiagnostics();
            replay.diagnostics(observer);
            for (int i = 0; i < 24; i++) {
                var frame = replay.advance(i == 0 ? 1_000_000_000L : 0);
                assertEquals(expected.subList(i * 5, i * 5 + 5), frame.ticks());
                assertEquals(115 - i * 5, frame.deferredTicks());
            }
            var last = observer.latest();
            assertEquals(expected.get(120), replay.snapshot().restore().step());
            assertSame(last, observer.latest());
        }
    }

    @Test void contactSamplesAreBoundedAndKeepStableParentIds() {
        var world = new PhysicsWorld();
        var d = new PhysicsDiagnostics();
        world.bodies.add(new RigidBody(new Vector3f(35, -.5f, 0), new Vector3f(40, .5f, 2), 0));
        for (int i = 0; i < 34; i++)
            world.bodies.add(new RigidBody(new Vector3f(i*2, .49f, 0), new Vector3f(.5f), 1));
        world.step(DT, d, 27);
        var t = d.latest();
        assertEquals(PhysicsDiagnostics.MAX_SAMPLES, t.samples().size());
        assertTrue(t.truncated());
        assertTrue(t.contactVisits() >= 34);
        var c = t.samples().get(0);
        assertEquals(0, c.a());
        assertTrue(c.b() >= 1 && c.b() <= 34);
        assertEquals(-1, c.ny());
        assertEquals((c.b() - 1) * 2, c.x(), .001);
        assertEquals(0, c.y(), .02);
        assertEquals(t.totalNanos(), t.nanos().values().stream().mapToLong(Long::longValue).sum());
        assertEquals(EnumSet.allOf(PhysicsDiagnostics.Phase.class), t.nanos().keySet());
        assertTrue(t.totalNanos() > 0);
        assertThrows(UnsupportedOperationException.class, () -> t.samples().clear());
        world.bodies.remove(1);
        world.step(DT, d, 28);
        assertEquals(2, d.latest().bodyIds().get(1));
        for (var contact : d.latest().samples()) {
            assertNotEquals(1, contact.b());
            assertEquals((contact.b() - 1) * 2, contact.x(), .001);
        }
        assertEquals(1, t.bodyIds().get(1));
    }

    @Test void detachedCompoundSamplesReferToParentAndChild() throws Exception {
        try (var scene = new PhysicsScene()) {
            var d = new PhysicsDiagnostics();
            scene.physics.step(DT, d, 0);
            int count = d.latest().bodyIds().size();
            scene.destroySupport();
            var compound = scene.physics.bodies.get(scene.physics.bodies.size() - 1);
            assertEquals(28, compound.children.size());
            compound.velocity.y = -240;
            scene.physics.step(DT, d, 1);
            var sample = d.latest().samples().stream()
                    .filter(c -> c.a() == 0 && c.b() == count).findFirst().orElseThrow();
            assertEquals(1, sample.y(), .001);
            assertTrue(sample.childB() >= 0 && sample.childB() < compound.children.size());
            assertEquals(-1, sample.ny());
        }
    }

    @Test void impactAtActualPoseAndCcdExhaustionAreIndependentOfClock() {
        var w = new PhysicsWorld();
        var d = new PhysicsDiagnostics();
        w.gravity.zero();
        for (float x : new float[]{-1.001f, 1.001f, 0}) {
            var box = new RigidBody(new Vector3f(x, 0, 0), new Vector3f(.5f), x == 0 ? 1 : 0);
            box.restitution = 1;
            w.bodies.add(box);
        }
        w.bodies.get(2).velocity.x = 120;
        w.step(DT, d, 0);
        assertEquals(PhysicsWorld.CCD_LIMIT, d.latest().ccdImpacts());
        assertTrue(d.latest().ccdUnservedSeconds() > 0);
        assertEquals(.501f, d.latest().samples().get(0).x(), .00001f);
        assertEquals(1, d.latest().samples().get(0).nx());
        w.bodies.get(2).velocity.zero();
        w.step(DT, d, 1);
        assertEquals(0, d.latest().ccdUnservedSeconds());
    }

    @Test void headlessTraceReportsEveryTickAndIdleFrames() throws Exception {
        var bytes = new ByteArrayOutputStream();
        var out = new PrintStream(bytes);
        PhysicsTrace.run(new String[]{"1", "1000000000"}, out);
        var rows = bytes.toString().lines().toList();
        assertEquals(5, rows.size());
        for (int i = 0; i < 5; i++) {
            String line = rows.get(i);
            assertTrue(line.contains("\"tick\":" + i + ","));
            assertTrue(line.contains("\"deferredTicks\":115,"));
            assertTrue(line.contains("\"ccdLimit\":256,"));
            for (var p : PhysicsDiagnostics.Phase.values())
                assertTrue(line.contains("\"" + p.name().toLowerCase(Locale.ROOT) + "\":"));
        }
        bytes.reset();
        PhysicsTrace.run(new String[]{"1", "1"}, out);
        assertTrue(bytes.toString().contains("\"tick\":null"));
    }
}
