package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.file.*;

class OfflineWorldCompatibilityTest {
    @TempDir Path temp;

    @Test
    void saveVersionAndLegacyMigration() throws Exception {
        Path current = temp.resolve("new.dat");
        LocalGame newWorld = new LocalGame(current, 42);
        newWorld.save();
        assertEquals(Terrain.CURRENT_VERSION, new LocalGame(current, 9).generatorVersion);
        Path old = temp.resolve("legacy.dat");
        try (var out = new DataOutputStream(Files.newOutputStream(old))) {
            out.writeInt(3);
            out.writeLong(42);
            new Inventory().write(out);
            out.writeByte(20);
            out.writeInt(0);
            out.writeInt(0);
        }
        LocalGame migrated = new LocalGame(old, 9);
        assertEquals(Terrain.LEGACY_VERSION, migrated.generatorVersion);
        Terrain before = new Terrain(42, Terrain.LEGACY_VERSION);
        migrated.save();
        LocalGame restored = new LocalGame(old, 9);
        Terrain after = new Terrain(restored.seed, restored.generatorVersion);
        for (int x = -40; x < 40; x++) assertEquals(before.column(x, 12), after.column(x, 12));
        assertThrows(IllegalArgumentException.class, () -> new Terrain(42, 99));
    }

    @Test void versionTwoOfflineWorldKeepsItsGeneratorAfterReload() throws Exception {
        Path save=temp.resolve("synthetic-v2.dat");
        new LocalGame(save,42).save();
        byte[] data=Files.readAllBytes(save);
        java.nio.ByteBuffer.wrap(data).putInt(12,2);
        Files.write(save,data);
        var game=new LocalGame(save,99);
        assertEquals(42,game.seed); assertEquals(2,game.generatorVersion);
        game.save();
        var restored=new LocalGame(save,99);
        assertEquals(2,restored.generatorVersion);
        assertEquals(new Geography(42).fields(0,300),new Terrain(restored.seed,restored.generatorVersion).fields(0,300));
    }

    @Test
    void localSaveRetainsRgbAndMigratesV5() throws Exception {
        var save = temp.resolve("new.dat");
        var game = new LocalGame(save, Terrain.DEFAULT_SEED);
        var edit = new Protocol.Edit(8, 70, 24, Blocks.LED).withColor(0x00f123);
        game.inventory.add(Blocks.LED, 1);
        assertTrue(game.edit(edit, 0, 0));
        game.save();
        var reload = new LocalGame(save, 0);
        assertEquals(edit, reload.edits.get(edit.key()));
        var old = temp.resolve("old.dat");
        try (var out = new DataOutputStream(Files.newOutputStream(old))) {
            out.writeInt(5);
            out.writeLong(Terrain.DEFAULT_SEED);
            new ModelLibrary().write(out);
            new Inventory().write(out);
            out.writeByte(20);
            out.writeInt(1);
            out.writeInt(8);
            out.writeInt(70);
            out.writeInt(24);
            out.writeInt(Blocks.piece(Blocks.STONE, 1));
            out.writeByte(1);
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
            out.writeInt(0);
        }
        var migrated = new LocalGame(old, 0);
        assertEquals(1, migrated.edits.size());
        migrated.save();
        assertEquals(migrated.edits, new LocalGame(old, 0).edits);
    }

    @Test
    void customModelsAreImmutableDeduplicatedAndSavedOffline() throws Exception {
        ModelLibrary library = new ModelLibrary();
        var definition = ModelGenerators.flowerPot();
        assertEquals(8, library.register(definition, "alice").id());
        definition.voxels().set(0, 0, 0, 0xffabcdef);
        var custom = library.register(definition, "alice");
        assertEquals(9, custom.id());
        assertEquals(9, library.register(definition, "bob").id());
        definition.voxels().set(0, 0, 0, 0);
        assertEquals(0xffabcdef, custom.definition().voxels().get(0, 0, 0));
        LocalGame game = new LocalGame(temp.resolve("world.dat"), 42);
        game.createModel(custom.definition());
        int type = game.inventory.type(0);
        assertEquals(9, type);
        assertTrue(game.edit(new Protocol.Edit(1, 40, 1, type), 0, 0));
        game.save();
        var loaded = new LocalGame(temp.resolve("world.dat"), 999);
        assertEquals(
                custom.definition().fingerprint(),
                loaded.models.get(type).definition().fingerprint());
        assertEquals(type, loaded.edits.get("1,40,1").type());
    }
}
