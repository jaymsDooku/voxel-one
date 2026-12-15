package dev.jayms.physics;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScalingTest {
    @Test void mixedWorkRemainsWithinTheRouteAndWaterBounds() throws Exception {
        for (int count : new int[]{1, 2, 4}) DistrictWorkload.verify(count);
    }

    @Test void noContextUsesCpuAndPreservesPins() {
        try (var compute = new ComputeParticles()) {
            assertFalse(compute.available());
            for (int count : new int[]{63,64,65,1024}) ParticleComparison.compare(compute, count, false);
        }
    }

    @Test void scratchResetsAndPreservesFirstCandidateOrder() {
        var grid = new SpatialGrid<RigidBody>(2);
        var a = IndependentIslands.box(-2, 0, 0, 0);
        var b = IndependentIslands.box(-2, 0, 0, 0);
        var c = IndependentIslands.box(20, 0, 0, 0);
        var scratch = new LinkedHashSet<RigidBody>();
        grid.rebuild(List.of(a,b,c), RigidBody::bounds);
        assertEquals(List.of(a,b), List.copyOf(grid.query(a.bounds(), scratch)));
        assertEquals(List.of(c), List.copyOf(grid.query(c.bounds(), scratch)));
        grid.rebuild(List.of(b,a), RigidBody::bounds);
        assertEquals(List.of(b,a), List.copyOf(grid.query(a.bounds(), scratch)));
    }

    @Test void workersJoinAndRestoreTheSameOrderedState() throws Exception {
        for (int width : new int[]{2,4}) try (var islands = new IndependentIslands(4, width)) {
            islands.compare();
        }
        assertThrows(IllegalArgumentException.class, () -> new IndependentIslands(16, 8));
    }
}
