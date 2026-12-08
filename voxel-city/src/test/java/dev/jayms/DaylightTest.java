package dev.jayms;

import dev.jayms.net.city.GameConfig;
import dev.jayms.render.Daylight;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DaylightTest {
    @Test void fixedSandboxUsesConfiguredHourWithoutAdvancing() {
        var noon=new GameConfig(false,false,1200,12);
        var night=new GameConfig(false,false,1200,0);
        assertTrue(Daylight.at(noon,0).sun().y>.9);
        assertTrue(Daylight.at(night,0).sun().y<-.9);
        assertEquals(Daylight.at(night,0),Daylight.at(night,1e8));
        assertEquals(Daylight.at(new GameConfig(true,false,1200,18),0),Daylight.at(new GameConfig(false,false,1200,18),0));
    }
    @Test void cycleAndFixedClockShareSolarDirection() {
        assertEquals(Daylight.at(new GameConfig(false,true,1200,6),300),Daylight.at(new GameConfig(false,false,1200,12),0));
        assertTrue(Daylight.at(new GameConfig(false,false,1200,6),0).sun().x>.9);
        assertTrue(Daylight.at(new GameConfig(false,false,1200,18),0).sun().x<-.9);
    }
}
