package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class VisibilityPolicyTest {
    @Test void unsupportedAndManualModesRemainFailOpen() {
        for (var policy : new VisibilityPolicy[]{
                new VisibilityPolicy("force",false,false),
                new VisibilityPolicy("force",true,true),
                new VisibilityPolicy("off",true,false),
                new VisibilityPolicy("unknown",true,false)}) {
            assertFalse(policy.available());
            assertFalse(policy.select(true,Long.MAX_VALUE,10));
        }
        var force = new VisibilityPolicy("force",true,false);
        assertTrue(force.select(true,2049,1));
        assertFalse(force.select(false,200000,8));
    }

    @Test void measuredWorkRequiresConsecutiveFramesAndSeparateReleaseThreshold() {
        var auto = new VisibilityPolicy("auto",true,false);
        for (int i=0;i<10;i++) assertFalse(auto.select(true,10000,1));
        assertFalse(auto.select(true,65536,2));
        assertFalse(auto.select(true,65536,2));
        assertFalse(auto.select(true,65535,2));
        assertFalse(auto.select(true,65536,2));
        assertFalse(auto.select(true,65536,2));
        assertTrue(auto.select(true,65536,2));
        for (int i=0;i<5;i++) assertTrue(auto.select(true,0,0));
        assertTrue(auto.select(true,32768,2));
        for (int i=0;i<5;i++) assertTrue(auto.select(true,32767,2));
        assertFalse(auto.select(true,32767,2));
        for (int i=0;i<3;i++) auto.select(true,200000,8);
        assertFalse(auto.select(false,200000,8));
        assertFalse(auto.select(true,200000,8));
    }
}
