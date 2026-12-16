package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.DistantTerrainPlan.Tile;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import org.junit.jupiter.api.Test;

class TerrainTransitionTest {
    @Test
    void renderedSiblingGroupFadesOnlyWithItsParent() {
        var parent = new Tile(-32, -32, 32);
        var first = new Tile(-32, -32, 16);
        var last = new Tile(-16, -16, 16);
        var children = Set.of(first, last, new Tile(-16, -32, 16), new Tile(-32, -16, 16));
        var ready = new HashSet<>(children);
        ready.add(parent);
        var fades = new TerrainTransitions();
        fades.submitted(parent);
        fades.begin(children, ready::contains, t -> true, 0);
        assertEquals(Set.of(parent), fades.parents());
        for (var child : children) assertEquals(0, fades.threshold(child));
        fades.begin(children, ready::contains, t -> true, 100_000_000L);
        assertEquals(.25f, fades.threshold(parent));
        for (var child : children) assertEquals(.25f, fades.threshold(child));
        fades.begin(children, ready::contains, t -> true, 400_000_000L);
        assertTrue(fades.parents().isEmpty());

        var missing = new TerrainTransitions();
        missing.submitted(parent);
        missing.begin(children, children::contains, t -> true, 0);
        assertTrue(missing.parents().isEmpty());
        for (var child : children) assertEquals(1, missing.threshold(child));
    }

    @Test void nearFamilyMustIncludeFourDirectChildrenBeforeFading() {
        var parent = new DistantTerrainPlan.Tile(-32,-32,32);
        var selected = new HashSet<DistantTerrainPlan.Tile>();
        for (int x=-32;x<0;x+=16) for (int z=-32;z<0;z+=16) {
            var tile = new DistantTerrainPlan.Tile(x,z,16);
            assertTrue(DistantTerrainRenderer.nearFamily(tile,-3,-5));
            selected.add(tile);
        }
        assertTrue(DistantTerrainRenderer.siblingsSelected(selected,parent));
        selected.remove(new DistantTerrainPlan.Tile(-16,-16,16));
        assertFalse(DistantTerrainRenderer.siblingsSelected(selected,parent));
        assertFalse(DistantTerrainRenderer.nearFamily(parent,128,128));
    }

    private static boolean covers(MeshData mesh, float nx, float x, float y, float z) {
        float[] v = mesh.vertices();
        for (int i=0;i<v.length;i+=36) {
            if (v[i+3] != nx || v[i] != x) continue;
            float minY = Math.min(v[i+1],v[i+19]), maxY = Math.max(v[i+1],v[i+19]);
            float minZ = Math.min(v[i+2],v[i+20]), maxZ = Math.max(v[i+2],v[i+20]);
            if (minY <= y && maxY >= y && minZ <= z && maxZ >= z) return true;
        }
        return false;
    }

    @Test void clippedParentMeetsDetailedNeighborInsideTile() {
        var terrain = Terrain.detailed(748291,8,AlpineSettings.Season.WINTER);
        var mesh = new DistantTerrainMesher(terrain,List.of()).build(new DistantTerrainPlan.Tile(32,-480,32));
        float detailedTop = terrain.surfaceUnits(47,-480,15,8)/16f;
        assertEquals(217f,detailedTop);
        assertTrue(covers(mesh,-1,16,detailedTop+.125f,.5f));
    }

    @Test void cliffCutOpensTheExposedWallBelowItsLip() {
        var terrain = Terrain.detailed(748291,8,AlpineSettings.Season.SUMMER);
        var cut = new Protocol.Edit(-224,107,-736,Blocks.AIR,2,3,2,1);
        var tile = new DistantTerrainPlan.Tile(-224,-736,16);
        var original = new DistantTerrainMesher(terrain,List.of()).build(tile);
        var edited = new DistantTerrainMesher(terrain,List.of(cut)).build(tile);
        assertTrue(covers(original,1,1,107.625f,.375f));
        assertFalse(covers(edited,1,1,107.625f,.375f));
        assertTrue(covers(edited,1,.75f,107.625f,.375f));
    }

    @Test void mixedCellKeepsItsOriginalLedColour() {
        var terrain = Terrain.detailed(748291,8,AlpineSettings.Season.WINTER);
        var led = new Protocol.Edit(-16,250,-480,Blocks.LED).withColor(0x10ff20);
        var cut = new Protocol.Edit(-16,250,-480,Blocks.AIR,2,3,2,1);
        var mesh = new DistantTerrainMesher(terrain,List.of(led,cut))
                .build(new DistantTerrainPlan.Tile(-16,-480,16));
        float[] v = mesh.vertices();
        boolean seen = false;
        for (int i=0;i<v.length;i+=9) {
            if (v[i+1] < 250) continue;
            assertEquals(16/255f,v[i+6],1e-5);
            assertEquals(1f,v[i+7],1e-5);
            assertEquals(32/255f,v[i+8],1e-5);
            seen = true;
        }
        assertTrue(seen);
    }
}
