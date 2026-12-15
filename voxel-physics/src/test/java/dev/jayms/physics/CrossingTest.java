package dev.jayms.physics;

import java.util.*;
import org.junit.jupiter.api.Test;
import static dev.jayms.physics.CrossingInputs.TICKS;
import static dev.jayms.physics.Crossing.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

class CrossingTest {
    @Test void sameInputsFromHeadlessAndThreeRenderClocks() throws Exception {
        var expected = new ArrayList<String>();
        for (var mode : Crossing.Mode.values()) {
            expected.clear();
            try (var c = new Crossing(mode,false,true)) {
                var diagnostics = new PhysicsDiagnostics();
                while (!c.done()) {
                    c.step(0,0,diagnostics);
                    expected.add(CrossingReplay.hash(c));
                    assertEquals(0,diagnostics.latest().ccdUnservedSeconds());
                    assertEquals(0,c.highRoom());
                    if (mode!=OVERLOADED) {
                        assertEquals(0,c.flood());
                        assertEquals(0,c.obstruction());
                        assertEquals(0,c.detached());
                    }
                }
                CrossingReplay.report(c,expected.get(TICKS-1));
                assertTrue(c.truck.body.position.x>13);
                assertTrue(c.peakLoad>(mode==EMPTY ? 11_000 : 19_000));
                assertEquals(mode==OVERLOADED,c.peakUtilization>1);
                if (mode==OVERLOADED) {
                    assertEquals(StructuralLoads.Mode.BENDING,c.failure.mode());
                    assertTrue(c.failedAt>0 && c.failedAt<c.blockedAt);
                    assertEquals(18,c.detached());
                    assertEquals(1,c.physics.bodies.stream().filter(b -> b==c.slab).count());
                    assertTrue(c.flood()>1);
                }
            }
            for (int fps : new int[]{30,60,144}) try (var c = new Crossing(mode,false,true)) {
                var clock = new PhysicsClock();
                long previous = 0;
                for (int frame=1; frame<=7*fps; frame++) {
                    long now = frame*1_000_000_000L/fps;
                    clock.advance(now-previous,false,tick -> {
                        c.step(-1,1,null); // Replay ignores live controls.
                        try { assertEquals(expected.get((int)tick),CrossingReplay.hash(c),mode+" tick "+tick); }
                        catch (java.io.IOException e) { throw new AssertionError(e); }
                    });
                    previous = now;
                }
                assertEquals(TICKS,c.tick);
                assertEquals(0,clock.deferredTicks());
            }
        }
    }

    @Test void onlySubmergedDebrisChangesFlow() throws Exception {
        try (var c = new Crossing(OVERLOADED,false,true);
             var clear = new Crossing(OVERLOADED,false,false)) {
            while (!c.done()) {
                c.step(0,0,null);
                clear.step(0,0,null);
                assertEquals(c.failedAt,clear.failedAt);
                assertEquals(c.detached(),clear.detached());
                assertEquals(c.truck.body.position,clear.truck.body.position);
                assertEquals(0,clear.flood());
                assertEquals(0,clear.obstruction());
                if (c.slab!=null) assertEquals(c.slab.position,clear.slab.position);
                if (c.blockedAt<0) {
                    assertArrayEquals(c.water.river.depth,clear.water.river.depth);
                    assertEquals(0,c.obstruction());
                }
                assertTrue(Math.abs(clear.water.error())<.001);
            }
            assertTrue(c.water.peakBlocked>5 && c.water.peakBlocked<=6);
            assertTrue(c.water.peak>clear.water.peak+.3);
            assertTrue(c.water.through<clear.water.through*.5);
            assertTrue(c.water.exported<clear.water.exported);
            assertEquals(0,c.highRoom());
        }
    }

    @Test void manualControlsPauseAndResetDoNotReuseAReleasedDeck() throws Exception {
        try (var scene = new PhysicsScene()) {
            scene.scene = 6;
            scene.paused = true;
            scene.step(PhysicsClock.DT,1,null,false);
            assertEquals(0,scene.crossing().tick);
            scene.paused = false;
            for (int i=0; i<400; i++) scene.step(PhysicsClock.DT,0,null,false);
            assertEquals(18,scene.crossing().detached());
            scene.restartCrossing(OVERLOADED,true);
            var c = scene.crossing();
            assertEquals(0,c.tick);
            assertEquals(0,c.detached());
            assertEquals(0,c.flood());
            assertSame(c.physics,scene.activeWorld());
            for (int i=0; i<180; i++) scene.step(PhysicsClock.DT,0,null,false);
            float start = c.truck.body.position.x;
            for (int i=0; i<120; i++) scene.step(PhysicsClock.DT,1,null,false);
            assertTrue(c.truck.body.position.x>start+.5);
            assertNotNull(CrossingReplay.hash(c));
        }
    }
}
