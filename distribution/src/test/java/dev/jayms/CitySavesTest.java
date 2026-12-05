package dev.jayms;

import dev.jayms.net.*;
import dev.jayms.net.city.*;
import java.io.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class CitySavesTest {
    @TempDir Path folder;
    @Test void separateSlotsAndLegacySave() throws Exception {
        Path original = folder.resolve("offline-city.dat");
        new LocalGame(original, 42).save();
        Files.writeString(CitySaves.sidecar(original, ".jeep"), "synthetic vehicle");
        var saves = new CitySaves(original);
        Path copy = saves.create("Harbour", original, 99);
        Path fresh = saves.create("Hills", null, 99);
        assertEquals(42, new LocalGame(copy, 0).seed);
        assertEquals(99, new LocalGame(fresh, 0).seed);
        assertEquals("synthetic vehicle", Files.readString(CitySaves.sidecar(copy, ".jeep")));
        assertFalse(Files.exists(CitySaves.sidecar(fresh, ".jeep")));
        assertEquals(3, saves.list().size());
        assertEquals(3, new CitySaves(fresh).list().size());
        assertThrows(java.io.IOException.class, () -> saves.create("harbour", null, 0));
        assertThrows(java.io.IOException.class, () -> saves.create("../escape", null, 0));
        assertThrows(java.io.IOException.class, () -> saves.create("Original city", null, 0));
        assertEquals(42, new LocalGame(original, 0).seed);
    }
    @Test void failedCopyCleansSlotAndPreservesSource() throws Exception {
        Path original = folder.resolve("offline-city.dat");
        Files.writeString(original, "invalid world");
        var saves = new CitySaves(original);
        assertThrows(java.io.IOException.class, () -> saves.create("Broken", original, 0));
        assertFalse(Files.exists(folder.resolve("city-saves/Broken")));
        assertEquals("invalid world", Files.readString(original));
        Path fresh = saves.create("Broken", null, 7);
        CitySaves.validate(fresh, 0);
    }

    @Test void namedSaveInstallsOnceCopiesAndPreservesOriginalAndElapsedTime() throws Exception {
        Path original=folder.resolve("offline-city.dat"); new LocalGame(original,42).save();
        byte[] before=Files.readAllBytes(original); var store=new CitySaves(original);
        store.ensureStressGrid(42); var entry=store.list().stream().filter(e->e.name().equals(StressGrid.NAME)).findFirst().orElseThrow();
        var frame=CitySimulation.load(CitySaves.sidecar(entry.world(),".city"));
        assertEquals(StressGrid.standard(),frame.stressGrid()); assertEquals(1000000,frame.zones().size());
        var local=new LocalGame(entry.world(),0); var terrain=new Terrain(local.seed); terrain.stressGrid(frame.stressGrid());
        local.startGame(GameConfig.cityGame(),new CitySimulation.Ground() {
            public int type(int x,int y,int z) { return terrain.block(x,y,z); }
            public void apply(List<Protocol.Edit> edits) { for(var edit:edits) assertTrue(edit.valid()); }
            public boolean occupied(int x,int y,int z,int width,int depth) { return false; }
        });
        for(int i=0;i<100;i++) local.city.advance(.1);
        var route=local.city.route(8,24,StressGrid.MIN_X+StressGrid.EXTENT-2,StressGrid.MIN_Z+StressGrid.EXTENT-2);
        assertFalse(route.isEmpty(),"Running city simulation routes across the generated road grid");
        assertTrue(route.size()<40000,"Route work follows distance, not grid area");
        assertEquals(new Polygon.Cell(StressGrid.MIN_X+StressGrid.EXTENT-2,StressGrid.MIN_Z+StressGrid.EXTENT-2),route.get(route.size()-1));
        local.save(); double elapsed=local.city.frame().elapsed(); assertTrue(elapsed>=9.9);
        assertFalse(local.city.frame().citizens().isEmpty());
        assertFalse(local.city.frame().economy().plots().isEmpty());
        store.ensureStressGrid(99);
        assertEquals(elapsed,CitySimulation.load(CitySaves.sidecar(entry.world(),".city")).elapsed());
        Path copy=store.create("Grid Copy",entry.world(),99); CitySaves.validate(copy,0);
        var loaded=CitySimulation.load(CitySaves.sidecar(copy,".city"));
        assertEquals(frame.stressGrid(),loaded.stressGrid()); assertEquals(elapsed,loaded.elapsed());
        assertEquals(frame.zones(),loaded.zones());
        assertThrows(IOException.class,()->store.createStressGrid(99));
        assertArrayEquals(before,Files.readAllBytes(original));
        assertTrue(Files.size(CitySaves.sidecar(copy,".city"))<100000);
    }

    @Test void version14CannotSilentlyDropGridAndVersion15RejectsBadGrade() throws Exception {
        var store=new CitySaves(folder.resolve("offline-city.dat")); var world=store.createStressGrid(42);
        var frame=CitySimulation.load(CitySaves.sidecar(world,".city"));
        assertThrows(IOException.class,()->frame.write(new DataOutputStream(new ByteArrayOutputStream()),14));
        byte[] bytes=Files.readAllBytes(CitySaves.sidecar(world,".city"));
        java.nio.ByteBuffer.wrap(bytes).putInt(bytes.length-4,65);
        Files.write(CitySaves.sidecar(world,".city"),bytes);
        assertThrows(IOException.class,()->CitySaves.validate(world,42));
        assertThrows(IOException.class,()->StressGrid.read(new DataInputStream(new ByteArrayInputStream(new byte[3]))));
    }

    @Test void version16StressSnapshotAndOlderStressSaveBothLoad() throws Exception {
        var store=new CitySaves(folder.resolve("original.dat"));
        var world=store.createStressGrid(42);
        var original=CitySimulation.load(CitySaves.sidecar(world,".city"));
        var path=folder.resolve("stress-v16.city");
        try(var out=new DataOutputStream(Files.newOutputStream(path))) {
            out.writeInt(0x43495440);original.write(out,16);
        }
        var loaded=CitySimulation.load(path);
        assertEquals(original.stressGrid(),loaded.stressGrid());
        assertEquals(1_000_000,loaded.zones().size());
        assertEquals(original,loaded);
        try(var in=new DataInputStream(Files.newInputStream(CitySaves.sidecar(world,".city")))) {
            assertEquals(0x4349543F,in.readInt());
        }
        assertEquals(original,CitySimulation.load(CitySaves.sidecar(world,".city")));
    }
}
