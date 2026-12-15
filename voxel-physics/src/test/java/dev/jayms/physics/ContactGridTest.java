package dev.jayms.physics;

import java.util.*;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.IndependentIslands.box;
import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assertions.*;

class ContactGridTest {
    @Test void jointCreatesContactAcrossCellsAndWithinOneCell() {
        for (float start : new float[]{5, 1.5f}) {
            var world = new PhysicsWorld();
            world.gravity.zero();
            var wall = box(.5f, 0, 0, 0);
            var anchor = box(-1, 0, 0, 0);
            var cargo = box(start, 0, 0, 1);
            world.bodies.addAll(List.of(wall, anchor, cargo));
            world.joints.add(new Constraints.Distance(anchor, cargo, 2.25f, 0, false));
            var d = new PhysicsDiagnostics();
            world.step(DT, d, 0);
            assertEquals(0, d.latest().ccdImpacts());
            assertTrue(d.latest().samples().stream().anyMatch(pair -> pair.a() == 0 && pair.b() == 2));
        }
    }

    @Test void cachedQueryTracksLiveSearchSpanAndRebuildOrder() {
        var grid = new ContactGrid(new SpatialGrid<>(2));
        var left = box(-1, 0, 0, 1);
        var right = box(1, 0, 0, 1);
        var extra = box(1, 0, 0, 1);
        var bodies = new ArrayList<>(List.of(left, right, extra));
        grid.prepare(bodies, 0);
        assertEquals(List.of(left), List.copyOf(grid.query(0, left.bounds())));
        grid.prepare(bodies, 0);
        left.position.x = 1;
        // A previous correction moved the querying body after the pass began.
        assertEquals(List.of(right, extra), List.copyOf(grid.query(0, left.bounds())));
        grid.prepare(bodies, 0);
        assertEquals(bodies, List.copyOf(grid.query(0, left.bounds())));
        Collections.reverse(bodies);
        grid.prepare(bodies, 0);
        assertEquals(bodies, List.copyOf(grid.query(0, left.bounds())));
        grid.prepare(bodies, 1);
        assertEquals(List.of(right, left), List.copyOf(grid.query(0, left.bounds())));
        grid.finish();
    }

    @Test void denseAndLargeQueriesNeverTruncateOrReuseOldMembership() {
        var grid = new ContactGrid(new SpatialGrid<>(2));
        var bodies = new ArrayList<RigidBody>();
        for (int n : new int[]{33, 2049, 3}) {
            bodies.clear();
            for (int i = 0; i < n; i++) bodies.add(box(0, 0, 0, 1));
            for (int pass = 0; pass < 2; pass++) {
                grid.prepare(bodies, 0);
                assertEquals(bodies, List.copyOf(grid.query(0, bodies.get(0).bounds())));
            }
        }
        grid.finish();
    }

    @Test void correctionExposesALaterCandidateInTheSameIteration() {
        var world = new PhysicsWorld();
        world.iterations = 1;
        world.gravity.zero();
        var cargo = box(.8f,1,1,1);
        var left = box(.3f,1,1,0);
        var right = box(1.8f,1,1,0);
        world.bodies.addAll(List.of(cargo,left,right));
        assertFalse(cargo.bounds().expanded(.002f).overlaps(right.bounds()));
        var diagnostics = new PhysicsDiagnostics();
        world.step(DT,diagnostics,0);
        assertEquals(0, diagnostics.latest().ccdImpacts());
        assertEquals(List.of(1,2),diagnostics.latest().samples().stream().map(p -> p.b()).toList());
    }
}
