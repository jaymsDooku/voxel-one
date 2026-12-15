package dev.jayms.ui;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.city.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ScopedDashboardTest {
    private static final int AGENT = RegionalPopulation.AGENT_ID_BASE;

    private static CityFrame frame(CityFrame.Scene scene) {
        var city = CityFrame.empty(GameConfig.cityGame());
        var citizens = List.of(
                new CityFrame.Citizen(1,"First",0,0,0,0,0,0,40,50,0,0,0,"Resting"),
                new CityFrame.Citizen(2,"Second",0,8,20,24,0,0,40,50,0,0,0,"Resting"));
        var population = new RegionalPopulation.State(0,1,
                List.of(new RegionalPopulation.Group(1,1,0,1,98,8,20,24,0,0,40,100,0,0,1,1)),
                List.of(new RegionalPopulation.Agent(AGENT,1,false,false,40,50,0,0,0),
                        new RegionalPopulation.Agent(AGENT+1,1,false,false,40,50,8,24,0)));
        return new CityFrame(city.config(),0,List.of(),List.of(),List.of(),citizens,List.of(),
                city.economy(),city.addresses(),city.agriculture(),population,city.aviation(),
                city.railway(),null,city.wear(),scene);
    }

    @Test void inspectionUsesCurrentPositionsWhileTablesRetainEveryone() {
        var full = frame(null);
        var scoped = frame(new CityFrame.Scene(Set.of(2,AGENT+1),false,Map.of()));
        var empty = frame(new CityFrame.Scene(Set.of(),false,Map.of()));
        var ui = new MayorDashboard();
        ui.show();
        ui.tab = 2;
        ui.layoutCitizens(scoped,720);
        assertEquals(ui.rows(full),ui.rows(scoped));
        assertEquals(2,ui.rows(scoped).size());
        assertEquals(100,scoped.population().population());
        assertEquals(CityMetrics.from(full),CityMetrics.from(scoped));
        var selected = new ArrayList<Integer>();
        ui.click(50,250,1280,720,scoped,selected::add);
        ui.click(50,280,1280,720,scoped,selected::add);
        // The scene may change between drawing the row and receiving the click.
        ui.click(50,280,1280,720,empty,selected::add);
        ui.click(50,250,1280,720,full,selected::add);
        assertEquals(List.of(2,1),selected);
        ui.tab = 6;
        selected.clear();
        ui.click(630,180,1280,720,scoped,selected::add);
        ui.click(630,180,1280,720,empty,selected::add);
        ui.click(630,180,1280,720,full,selected::add);
        assertEquals(List.of(AGENT+1,AGENT),selected);
    }
}
