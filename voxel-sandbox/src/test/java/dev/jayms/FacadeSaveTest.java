package dev.jayms;

import dev.jayms.net.*;
import dev.jayms.net.model.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FacadeSaveTest {
    @Test void rendererSelectionPreservesAuthoritativeBytesAndColdReload(@TempDir Path root) throws Exception {
        var path=root.resolve("world.dat");
        var game=new SurvivalWorld(path,748291);
        var base=ModelGenerators.arcadeWindow();
        game.createModel(base);
        int type=game.models.find(base);
        var edit=new Protocol.Edit(-12,75,4,type);
        WorldVoxels.remember(game.edits,edit);
        game.save();
        byte[] expected=Files.readAllBytes(path);
        for(boolean enabled:new boolean[]{true,false}) {
            var loaded=new SurvivalWorld(path,123);
            assertEquals(type,loaded.models.find(base));
            assertEquals(edit,loaded.edits.get(edit.cellKey()));
            var registered=loaded.models.get(type).definition();
            assertEquals(base.fingerprint(),registered.fingerprint());
            var selected=CosmeticFacade.select(registered,enabled,1<<20);
            assertEquals(enabled ? 32 : 16,selected.voxels().size());
            assertEquals(16,loaded.models.get(type).definition().voxels().size());
            loaded.save();
            assertArrayEquals(expected,Files.readAllBytes(path));
        }
    }
}
