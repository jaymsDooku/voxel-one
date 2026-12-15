package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class SimplePostTest {
    @Test void onlyEffectiveScreenEffectsRequireTheFullPass() {
        var s=new RenderSettings();
        s.ao=s.contactShadows=s.reflections=s.screenGi=s.taa=false;
        // Volumetrics, bloom and auto exposure are enabled by default.
        assertTrue(TemporalPost.canCopy(s,true,true,false));
        assertFalse(TemporalPost.canCopy(s,false,true,false));
        s.volumetrics=false;
        assertTrue(TemporalPost.canCopy(s,false,true,false));
        assertFalse(TemporalPost.canCopy(s,true,false,true));
        s.taa=true;
        assertTrue(TemporalPost.canCopy(s,true,false,false));
        assertFalse(TemporalPost.canCopy(s,true,true,false));
        s.ao=true;
        assertFalse(TemporalPost.canCopy(s,true,false,false));
        s.ao=false;
        s.contactShadows=true;
        assertFalse(TemporalPost.canCopy(s,true,false,false));
        s.contactShadows=false;
        s.reflections=true;
        assertFalse(TemporalPost.canCopy(s,true,false,false));
        s.reflections=false;
        s.screenGi=true;
        assertFalse(TemporalPost.canCopy(s,true,false,false));
    }
}
