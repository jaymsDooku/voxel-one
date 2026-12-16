package dev.jayms;

import dev.jayms.DistantTerrainPlan.*;
import dev.jayms.render.GraphicsProfile;
import java.util.*;
import org.junit.jupiter.api.Test;
import static dev.jayms.render.GraphicsProfile.Key.*;
import static org.junit.jupiter.api.Assertions.*;

class TerrainTuningTest {
    private final GraphicsProfile standard=GraphicsProfile.preset(GraphicsProfile.Preset.BALANCED);

    private DistantTerrainPlan ortho(GraphicsProfile p, double error) {
        return new DistantTerrainPlan(0,0,.006f,800,true,0,1024,p.number(LOD),t->error,Tuning.from(p));
    }

    private int step(DistantTerrainPlan plan, int x) {
        return plan.select(new HashSet<>(plan.tiles())).stream()
                .filter(t->t.x()<=x && x<t.x()+t.size() && t.z()==0).findFirst().orElseThrow().step();
    }

    @Test void defaultsAndAdaptiveControls() {
        assertEquals(Tuning.DEFAULT,Tuning.from(standard));
        var refine=standard.with(RELIEF,"REFINE");
        assertEquals(8,step(ortho(standard,0),256));
        assertEquals(4,step(ortho(refine,0),256));
        assertEquals(2,step(ortho(refine,20),256));
        assertEquals(4,step(ortho(standard.with(RELIEF,"OFF"),20),256));
        assertEquals(4,step(ortho(standard,5.5),256));
        assertEquals(2,step(ortho(standard.with(SPLIT_MARGIN,"0"),5.5),256));
        assertEquals(4,step(ortho(standard.with(MAX_STEP,"4"),0),256));
        assertEquals(1,step(ortho(standard.with(EXACT_RADIUS,"256"),-240),-240));
        assertEquals(0,Tuning.from(standard.with(LOOKAHEAD,"0")).lead(32));
        assertEquals(-48,Tuning.from(standard.with(LOOKAHEAD,"48")).lead(-16));
        assertTrue(DistantTerrainRenderer.fullDetail(false,64,64));
        assertFalse(DistantTerrainRenderer.fullDetail(false,65,64));
        assertTrue(DistantTerrainRenderer.fullDetail(true,72,64));
    }

    @Test void lowerPixelTargetsPreserveTheSixPixelBaselineBeyondTheDenseBand() {
        var fine = standard.with(LOD,"2");
        assertEquals(1,step(ortho(fine,Double.NaN),160));
        assertEquals(2,step(ortho(fine,Double.NaN),256));
        assertEquals(2,step(ortho(standard.with(LOD,"6"),Double.NaN),256));
        var capped = new DistantTerrainPlan(0,0,.003f,800,true,0,1024,2,t->Double.NaN,Tuning.from(fine));
        assertEquals(4,step(capped,256));
    }

    @Test void finestTargetRetainsWholeRootsAndBoundedAdmission() {
        var p=standard.with(LOD,"2").with(MAX_STEP,"4").with(EXACT_RADIUS,"256");
        var plan=new DistantTerrainPlan(-16,16,1.43f,1080,false,0,2048,2,t->0,Tuning.from(p));
        var cache=new DistantTerrainCache(64);
        cache.replan(plan,-16,16,64);
        assertTrue(cache.deferred()>0);
        assertTrue(cache.limit()<=cache.maxTiles());
        var ready=new HashSet<Tile>();
        for (int i=0;i<cache.limit();i++) ready.add(cache.tile(i));
        var visible=plan.select(ready);
        assertEquals(25L*1024*1024,visible.stream().mapToLong(t->(long)t.size()*t.size()).sum());
        assertTrue(visible.stream().anyMatch(t->t.step()>4));
        assertTrue(plan.select(new HashSet<>(plan.tiles())).stream().allMatch(t->t.step()<=4));
        assertTrue(plan.tiles().size()<12000);
    }
}
