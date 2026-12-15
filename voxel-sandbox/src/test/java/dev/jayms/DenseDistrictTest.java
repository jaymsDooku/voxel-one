package dev.jayms;

import dev.jayms.net.*;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static dev.jayms.DenseDistrict.*;

class DenseDistrictTest {
    @Test void censusInteriorsSeamsEditsUndoAndReload(@TempDir Path dir) throws Exception {
        var path=dir.resolve("district.dat");
        var state=create(path);
        var initial=digest(state);
        try(var world=new World(state.seed,state.models,state.generatorVersion)) {
            for(var edit:state.edits.values()) world.apply(edit);
            world.stream(8,24,49);
            var census=count(world,true);
            assertEquals(490,census.chunks());
            assertEquals(608,census.windows());
            assertEquals(3_007_365_056L,census.occupied());
            assertTrue(audit(world,state).contains("authored_cells=117247936"));
            assertEquals(4097,checkRoute(world));
            assertEquals(128,checkRoad(world));
            assertEquals(Blocks.AIR,world.getBlock(8,28,17));
            assertEquals(Blocks.AIR,world.getBlock(8,28,12));
            assertEquals(Blocks.PLANKS,world.getBlock(8,31,12));
            var undo=state.edits.applyBatch(BrickEdits.Frame.delta(VERSION,state.edits.revision(),
                    List.of(BLUE)),VERSION,state.models);
            world.apply(BLUE);
            assertEquals(WorldVoxels.encode(BLUE),world.regionValue(PANEL));
            undo.restore();
            world.apply(state.edits.get(PANEL.key()));
            assertEquals(WorldVoxels.encode(PANEL),world.regionValue(PANEL));
            assertEquals(initial,digest(state));
            state.edits.applyBatch(BrickEdits.Frame.delta(VERSION,state.edits.revision(),
                    List.of(BLUE)),VERSION,state.models);
            state.save();
        }
        var reload=new SurvivalWorld(path,0);
        assertEquals(digest(state),digest(reload));
        assertNotEquals(initial,digest(reload));
        assertEquals(BLUE,reload.edits.get(PANEL.key()));
    }
}
