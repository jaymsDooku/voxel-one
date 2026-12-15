package dev.jayms;

import dev.jayms.net.city.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class DurableCityTest {
    @Test void lateEncodingUsesCapturedHistoryBucketsAndFrame(@TempDir Path directory) throws Exception {
        var ground = new CityTestFixtures.Ground();
        var city = new CitySimulation(new GameConfig(true,true,60,0),ground,ground.terrain,null);
        city.collectHistory();
        city.advance(1);
        var image = city.capture();
        var first = directory.resolve("first");
        var second = directory.resolve("second");
        image.save(first);
        city.advance(1);
        image.save(second);
        assertEquals(-1,Files.mismatch(first,second));
        assertEquals(-1,Files.mismatch(directory.resolve("first.history"),directory.resolve("second.history")));
        assertTrue(city.frame().elapsed() > CitySimulation.load(first).elapsed());
    }
}
