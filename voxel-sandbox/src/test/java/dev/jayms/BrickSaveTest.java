package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.net.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BrickSaveTest {
    @TempDir Path root;

    @Test void migrateLegacyBatchUndoSaveAndRejectInterruptedOrCorruptInput() throws Exception {
        var path = root.resolve("world.dat");
        var stone = new Protocol.Edit(-3,20,-3,Blocks.STONE);
        try (var out = new DataOutputStream(Files.newOutputStream(path))) {
            out.writeInt(8);
            out.writeLong(42);
            out.writeInt(6);
            new dev.jayms.net.model.ModelLibrary().write(out);
            new Inventory().write(out);
            out.writeByte(19);
            out.writeInt(1);
            stone.write(out);
            out.writeInt(0);
        }
        var game = new SurvivalWorld(path,1);
        var air = new Protocol.Edit(-3,20,-3,0);
        var led = BrickEdits.fine(-1,24,-1,Blocks.piece(Blocks.LED,4),0x12abcd);
        var undo = game.edits.applyBatch(BrickEdits.Frame.delta(6,1,List.of(air,led)),6,game.models);
        game.save();
        var loaded = new SurvivalWorld(path,1);
        assertEquals(42,loaded.seed);
        assertEquals(19,loaded.health);
        assertEquals(List.of(air,led),List.copyOf(loaded.edits.values()));
        assertEquals(3,loaded.edits.revision());
        undo.restore();
        game.save();
        loaded = new SurvivalWorld(path,1);
        assertEquals(List.of(stone),List.copyOf(loaded.edits.values()));
        assertEquals(4,loaded.edits.revision());
        byte[] saved = Files.readAllBytes(path);
        Files.write(path.resolveSibling("world.dat.tmp"),new byte[]{1,2});
        assertEquals(4,new SurvivalWorld(path,1).edits.revision());
        WorldVoxels.remember(game.edits,new Protocol.Edit(0,0,0,9));
        assertThrows(IOException.class,game::save);
        assertArrayEquals(saved,Files.readAllBytes(path));
        for (int length : new int[]{saved.length-10,saved.length-1,saved.length+1}) {
            Files.write(path,Arrays.copyOf(saved,length));
            assertThrows(IOException.class,() -> new SurvivalWorld(path,1));
        }
        saved[saved.length-5] ^= 1;
        Files.write(path,saved);
        assertThrows(IOException.class,() -> new SurvivalWorld(path,1));
    }
}
