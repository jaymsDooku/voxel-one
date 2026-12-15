package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.city.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class PortBankTest {
    @Test void demolitionRestoresSubmergedBankWithValidEdits() {
        var terrain = Terrain.detailed(1,8,AlpineSettings.Season.SUMMER);
        var cells = new WorldVoxels(terrain);
        var ground = new CitySimulation.Ground() {
            public boolean occupied(int x,int y,int z,int w,int d) { return false; }
            public int type(int x,int y,int z) { return cells.type(x,y,z); }
            public void apply(List<Protocol.Edit> edits) {
                for (var e : edits) {
                    assertTrue(e.validFor(terrain.version),e.toString());
                    cells.apply(e);
                }
            }
        };
        var cfg = GameConfig.cityGame();
        var city = new CitySimulation(cfg,ground,terrain,new CityFrame(cfg,0,
                List.of(new CityFrame.Road(251,208,26)),List.of(),List.of(),List.of(),List.of()));
        var bank = cells.cell(251,14,214);
        assertEquals(Blocks.PARTIAL,cells.type(251,14,214));
        var port = new CityCommand(CityCommand.SPECIAL,SpecialBuildings.PORT,
                List.of(new Polygon.Point(251,210)),0,0);
        assertEquals("Permitted Coastal port",city.command(port,1,null));
        int id = city.frame().buildings().get(0).id();
        assertTrue(city.command(new CityCommand(CityCommand.DEMOLISH,id,List.of()),1,null).contains("demolished"));
        assertEquals(bank.leaves(),cells.cell(251,14,214).leaves());
    }
}
