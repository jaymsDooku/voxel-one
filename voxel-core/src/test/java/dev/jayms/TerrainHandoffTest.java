package dev.jayms;

import dev.jayms.DistantTerrainPlan.Tile;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** One clock tick per colour pass. Selection, upload and stats have no clock. */
class TerrainHandoffTest {
    private static final Tile PARENT = new Tile(-32,-32,32);
    private static final long START = 8_000_000_000_000L;
    private final TerrainTransitions fades = new TerrainTransitions();
    private final DistantTerrainPlan near = plan(-16);
    private final DistantTerrainPlan far = plan(256);
    private final Set<Tile> ready = new HashSet<>(near.tiles());

    private static DistantTerrainPlan plan(int position) {
        return new DistantTerrainPlan(position,position,.012f,800,true,0,1024,12);
    }

    private static List<Tile> children(Tile p) {
        int x=p.x(), z=p.z(), s=p.size()/2;
        return List.of(new Tile(x,z,s),new Tile(x+s,z,s),new Tile(x,z+s,s),new Tile(x+s,z+s,s));
    }

    private Set<Tile> cut(DistantTerrainPlan plan) {
        var selected=new HashSet<>(plan.select(ready));
        int roots=plan.roots().size();
        assertEquals(roots*1024L*1024,selected.stream().mapToLong(t -> (long)t.size()*t.size()).sum());
        return selected;
    }

    private void frame(Set<Tile> cut,long millis) {
        fades.begin(cut,ready::contains,t -> true,START+millis*1_000_000);
        // Only the region under inspection passes the frustum in this fixture.
        if (cut.contains(PARENT)) fades.submitted(PARENT);
        for (Tile child:children(PARENT)) if (cut.contains(child)) fades.submitted(child);
    }

    private void checkFade(float fraction,boolean refining) {
        assertEquals(Set.of(PARENT),fades.parents());
        var extras=new ArrayList<Tile>();
        fades.appendExtras(extras);
        assertEquals(refining ? List.of(PARENT) : children(PARENT),extras);
        assertEquals(fraction,fades.threshold(PARENT),1e-6);
        for (Tile child:children(PARENT)) {
            assertEquals(PARENT,TerrainTransitions.parent(child));
            assertEquals(fraction,fades.threshold(child),1e-6);
            // The fragment shader discards the opposite half-open interval.
            for (int i=0;i<256;i++) {
                float dither=i/256f;
                boolean parentVisible=dither>=fades.threshold(PARENT);
                boolean childVisible=dither<fades.threshold(child);
                assertNotEquals(parentVisible,childVisible);
            }
        }
    }

    private void settled() {
        assertTrue(fades.parents().isEmpty());
        var extras=new ArrayList<Tile>();
        fades.appendExtras(extras);
        assertTrue(extras.isEmpty());
        assertEquals(1,fades.threshold(PARENT));
        for (Tile child:children(PARENT)) assertEquals(1,fades.threshold(child));
    }

    @Test void timingEditsRetireStaleFamiliesAndOffUsesOpaqueCut() {
        ready.addAll(far.tiles());
        fades.durationMillis(1000);
        frame(cut(far),0);
        frame(cut(near),10);
        fades.durationMillis(1000);
        frame(cut(near),510);
        checkFade(.5f,true);
        fades.durationMillis(0);
        settled();
        frame(cut(far),600);
        frame(cut(near),700);
        settled();
        fades.durationMillis(100);
        frame(cut(far),800);
        frame(cut(near),900);
        checkFade(0,true);
        frame(cut(near),1000);
        settled();
    }

    @Test void delayedSiblingsHoldParentUntilFirstRenderedReplacementAndNeverRestart() {
        ready.removeAll(children(PARENT));
        long ms=0;
        for (Tile child:children(PARENT)) {
            var selected=cut(near);
            assertTrue(selected.contains(PARENT));
            frame(selected,ms);
            settled();
            ready.add(child);
            ms+=1000;
        }
        // Read-only selection can happen arbitrarily early and repeatedly.
        assertTrue(cut(near).containsAll(children(PARENT)));
        frame(cut(near),ms+3000);
        checkFade(0,true);
        frame(cut(near),ms+3200);
        checkFade(.5f,true);
        frame(cut(near),ms+3399);
        checkFade(.9975f,true);
        frame(cut(near),ms+3400);
        settled();
        frame(cut(near),ms+8000);
        settled();
    }

    @Test void cachedCameraApproachRetreatAndReturnShareTheSameThreshold() {
        ready.addAll(far.tiles());
        var coarse=cut(far);
        var fine=cut(near);
        assertTrue(coarse.contains(PARENT));
        assertTrue(fine.containsAll(children(PARENT)));
        frame(coarse,0);
        frame(fine,3000);
        checkFade(0,true);
        frame(coarse,3200);
        checkFade(.5f,false);
        frame(fine,3300);
        checkFade(.25f,true);
        frame(fine,3600);
        settled();
        // A later retreat without retained children can use the parent alone.
        ready.removeAll(children(PARENT));
        frame(cut(far),4000);
        settled();
        ready.addAll(children(PARENT));
        frame(cut(near),5000);
        checkFade(0,true);
        frame(coarse,5100);
        checkFade(.25f,false);
        frame(coarse,5200);
        settled();
    }

    @Test void evictionReplacementAndJumpNeverResurrectAnExpiredFamily() {
        ready.addAll(far.tiles());
        for (Tile removed:List.of(PARENT,children(PARENT).get(0))) {
            frame(cut(far),0);
            frame(cut(near),100);
            checkFade(0,true);
            ready.remove(removed);
            frame(cut(near),200);
            settled();
            ready.add(removed);
            fades.reset();
        }
        frame(cut(far),0);
        frame(cut(near),100);
        fades.invalidate(children(PARENT).get(2));
        frame(cut(near),200);
        settled();
        frame(cut(far),300);
        fades.reset();
        frame(cut(near),400);
        settled();
        frame(cut(far),500);
        fades.invalidate(PARENT);
        frame(cut(near),600);
        settled();
    }

    @Test void staleBlockedAndProvisionalMeshesCannotParticipate() {
        var cache=new DistantTerrainCache(384);
        cache.replan(near,-16,-16,384);
        var child=children(PARENT).get(0);
        for (Tile tile:List.of(PARENT,child)) {
            cache.measure(tile,1024);
            cache.invalidateEdits(tile::equals,ready);
            if (tile.step()==1) ready.remove(tile);
            fades.submitted(PARENT);
            fades.begin(cut(near),t -> ready.contains(t) && cache.current(t),t -> true,START);
            settled();
            ready.add(tile);
            cache.retired(tile);
            cache.block(tile);
            fades.submitted(PARENT);
            fades.begin(cut(near),cache::current,t -> true,START);
            settled();
            cache.invalidate(tile::equals);
        }
        var root=near.roots().get(0).tile();
        cache.covered(root,1000);
        assertFalse(cache.current(root));
    }

    @Test void nestedSplitOrUnsafeMaskFallsBackToTheSelectedCut() {
        Tile grandparent=TerrainTransitions.parent(PARENT);
        fades.submitted(grandparent);
        frame(cut(near),0);
        settled();
        var rows=new int[16];
        rows[0]=1;
        var root=new Tile(-1024,-1024,1024);
        assertFalse(DistantTerrainRenderer.canFade(root,rows,-2,-2));
        assertTrue(DistantTerrainRenderer.canFade(root,rows,0,0));
        assertTrue(DistantTerrainRenderer.canFade(PARENT,rows,-2,-2));
        rows[0]=rows[1]=3;
        assertFalse(DistantTerrainRenderer.canFade(PARENT,rows,-2,-2));
        var rootCut=Set.copyOf(children(root));
        fades.submitted(root);
        fades.begin(rootCut,t -> true,t -> DistantTerrainRenderer.canFade(t,rows,0,0),START);
        assertEquals(Set.of(root),fades.parents());
        fades.begin(rootCut,t -> true,t -> DistantTerrainRenderer.canFade(t,rows,-2,-2),START+1);
        settled();
    }

    @Test void historyIsLimitedToTheLastSubmittedCut() {
        for (int i=0;i<128;i++) {
            var tile=new Tile(-i*1024,0,1024);
            fades.begin(Set.of(tile),t -> true,t -> true,START+i);
            assertTrue(fades.parents().isEmpty());
            fades.submitted(tile);
            fades.begin(Set.copyOf(children(tile)),t -> true,t -> true,START+i);
            assertEquals(Set.of(tile),fades.parents());
        }
    }
}
