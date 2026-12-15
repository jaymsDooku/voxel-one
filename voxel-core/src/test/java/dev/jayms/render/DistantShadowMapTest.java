package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.WorldBounds;
import dev.jayms.render.DistantShadowMap.Key;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class DistantShadowMapTest {
    private static WorldBounds bounds(int x) {
        return new WorldBounds(x-2048, -2048, x+2048, 2048);
    }

    @Test void enclosesFullHeightAndHorizonEvenAtZenith() {
        for (Vector3f sun : new Vector3f[]{new Vector3f(0,1,0), new Vector3f(1,.02f,1).normalize(),
                new Vector3f(-.5f,.5f,-.5f).normalize()}) {
            var matrix = Key.of(null, 1, bounds(-4096), sun).matrix(1024);
            for (int x : new int[]{-6144,-2048}) for (int z : new int[]{-2048,2048})
                for (int y : new int[]{-32,256}) {
                    var p = matrix.transformPosition(new Vector3f(x,y,z));
                    assertTrue(Math.abs(p.x)<1 && Math.abs(p.y)<1 && Math.abs(p.z)<1);
                }
            assertTrue(matrix.transformPosition(new Vector3f(sun)).z
                    < matrix.transformPosition(new Vector3f()).z);
        }
    }

    @Test void stableAnchorThrottlesStreamingButRespondsToTeleportsAndNewLight() {
        var sun = new Vector3f(0,1,0);
        var key = Key.of(null, 1, bounds(0), sun);
        assertTrue(key.needsUpdate(null,0));
        assertEquals(key, Key.of(null,1,bounds(16),new Vector3f(.0001f,1,0)));
        assertFalse(key.needsUpdate(key,Long.MAX_VALUE));
        var edited = Key.of(null,2,bounds(0),sun);
        assertFalse(edited.needsUpdate(key,249_999_999L));
        assertTrue(edited.needsUpdate(key,250_000_000L));
        assertTrue(Key.of(null,1,bounds(256),sun).needsUpdate(key,0));
        assertTrue(Key.of(null,1,bounds(0),new Vector3f(.6f,.8f,0)).needsUpdate(key,0));
        assertFalse(DistantShadowMap.active(true,1,-.01f));
        assertFalse(DistantShadowMap.active(true,0,1));
        assertFalse(DistantShadowMap.active(false,1,1));
        assertTrue(DistantShadowMap.active(true,1,1));
    }
}
