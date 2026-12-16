package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import java.util.*;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

class SharedDetailTest {
    private final SharedDetail work = new SharedDetail();
    private final Map<ChunkPos,Chunk> loaded = new LinkedHashMap<>();
    private final Set<ChunkPos> mask = new HashSet<>();
    private final FrustumIntersection frustum = new FrustumIntersection(
            new Matrix4f().ortho(-32,32,-32,32,-32,32));

    private ChunkPos add(int x, int y, int z) {
        var p = new ChunkPos(x,y,z);
        loaded.put(p,new Chunk());
        mask.add(new ChunkPos(x,0,z));
        return p;
    }

    @Test void exactOrderAndIdentityIncludeMeshlessNegativeAndTouchingBounds() {
        var first = add(1,0,-1);
        add(3,0,0); // Outside.
        var second = add(-3,1,0); // Touches x=-32.
        add(0,0,1);
        mask.remove(new ChunkPos(0,0,1));
        var third = add(1,-1,-1);
        try (var ignored = work) {
            work.collect(loaded,mask,frustum);
            assertEquals(3,work.size);
            int i=0;
            for (var p : List.of(first,second,third)) {
                assertSame(p,work.positions[i]);
                assertSame(loaded.get(p),work.chunks[i++]);
            }
            assertEquals(5,work.savedVisits);
            assertEquals(0,work.savedProbes);
        }
        assertCleared();
    }

    @Test void nextFrameUsesReplacementRemovalAndChangedMask() {
        var p = add(0,1,0);
        var removed = add(1,1,1);
        try (var ignored = work) {
            work.collect(loaded,mask,frustum);
            work.visible[0] = false;
        }
        loaded.remove(removed);
        var fresh = new Chunk();
        loaded.put(p,fresh);
        try (var ignored = work) {
            work.collect(loaded,mask,frustum);
            assertEquals(1,work.size);
            assertSame(fresh,work.chunks[0]);
            assertTrue(work.visible[0]);
        }
        mask.clear();
        try (var ignored = work) {
            work.collect(loaded,mask,frustum);
            assertEquals(0,work.size);
        }
        assertCleared();
    }

    @Test void failureAfterPartialSelectionReleasesReferences() {
        add(0,0,0);
        add(1,0,1);
        var failing = new HashSet<>(mask) {
            @Override public boolean contains(Object key) {
                if (work.size>0) throw new IllegalStateException("mask failure");
                return super.contains(key);
            }
        };
        assertThrows(IllegalStateException.class, () -> {
            try (var ignored = work) {
                work.collect(loaded,failing,frustum);
            }
        });
        assertCleared();
    }

    @Test void overflowRejectedBeforeSelectionAndCapacityNeverGrows() {
        var c = new Chunk();
        for (int i=0;i<SharedDetail.LIMIT;i++) loaded.put(new ChunkPos(0,i,0),c);
        assertTrue(work.fits(loaded.size()));
        loaded.put(new ChunkPos(0,-1,0),c);
        assertFalse(work.fits(loaded.size()));
        assertThrows(IllegalArgumentException.class, () -> work.collect(loaded,mask,frustum));
        assertEquals(SharedDetail.LIMIT,work.chunks.length);
        assertCleared();
    }

    private void assertCleared() {
        assertEquals(0,work.size);
        assertTrue(Arrays.stream(work.positions).allMatch(Objects::isNull));
        assertTrue(Arrays.stream(work.chunks).allMatch(Objects::isNull));
    }
}
