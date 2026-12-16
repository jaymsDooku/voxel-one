package dev.jayms.render;

import dev.jayms.ui.Controls;
import dev.jayms.ui.LodHud;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static dev.jayms.render.GraphicsProfile.*;
import static dev.jayms.render.GraphicsProfile.Key.*;
import static dev.jayms.render.GraphicsTransactionTest.*;
import static dev.jayms.ui.Controls.Action.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

class LodHudTest {
    private final LodHud hud = new LodHud();
    private final GraphicsProfile original = preset(Preset.HIGH).with(Key.AA, "MSAA4");
    private final Capabilities cap = new Capabilities(2,4096,16,List.of());
    private final Store store = new Store();

    @Test void migrateAndRemap(@TempDir Path directory) throws Exception {
        var path = directory.resolve("controls.properties");
        assertEquals(GLFW_KEY_F2, new Controls(path).code(LOD_HUD));
        Files.writeString(path, "FORWARD="+GLFW_KEY_F2);
        var controls = new Controls(path);
        assertTrue(controls.matches(FORWARD, GLFW_KEY_F2));
        assertFalse(controls.matches(LOD_HUD, GLFW_KEY_F2));
        controls.bind(LOD_HUD, -3);
        assertEquals(-3, new Controls(path).code(LOD_HUD));
    }

    @Test void editsAreReversibleAndSaveOnlyWorldWithoutRendererReplacement() {
        var active = new Resource();
        try (var transaction = new GraphicsTransaction<>(active,original,cap,new Display(),
                p -> fail("reallocated renderer"),store,r -> fail("published renderer"))) {
            hud.open(original);
            hud.key(GLFW_KEY_F,GLFW_RELEASE);
            assertSame(original,hud.profile());
            hud.key(GLFW_KEY_F,GLFW_PRESS);
            var fine = hud.profile();
            assertEquals(3,fine.integer(LOD));
            assertEquals(64,fine.integer(FULL_RADIUS));
            hud.key(GLFW_KEY_TAB,GLFW_PRESS);
            assertSame(original,hud.profile());
            assertFalse(hud.save(transaction));
            assertNull(store.saved);
            assertSame(fine,hud.profile());
            hud.key(GLFW_KEY_R,GLFW_PRESS);
            assertEquals(128,hud.profile().integer(TERRAIN_CACHE));
            assertEquals("MSAA4",hud.profile().get(AA));
            hud.close();
            assertSame(original,transaction.requested());
            hud.open(original);
            hud.key(GLFW_KEY_LEFT,GLFW_REPEAT);
            store.fail=true;
            assertFalse(hud.save(transaction));
            assertTrue(hud.open());
            assertSame(original,transaction.requested());
            store.fail=false;
            assertTrue(hud.save(transaction));
            assertFalse(hud.open());
            assertEquals(original.with(LOD,"8"),store.saved);
            assertEquals("MSAA2",transaction.effective().get(AA));
            assertTrue(transaction.saveTerrain(store.saved.with(AA,"OFF").with(DISPLAY_MODE,"BORDERLESS")));
            assertEquals(original.with(LOD,"8"),store.saved);
            assertFalse(active.closed);
        }
    }

    @Test void pendingDisplayTestCannotBeSavedByPanel() {
        try (var t = new GraphicsTransaction<>(new Resource(),original,cap,new Display(),
                p -> new Resource(),store,r -> {})) {
            assertTrue(t.apply(original.with(DISPLAY_MODE,"BORDERLESS"),0));
            assertFalse(t.saveTerrain(original.with(LOD,"2")));
            assertSame(original,store.saved);
            assertTrue(t.pending());
        }
    }

    @Test void scaledClicksAndScrollReachEveryWorldOption() {
        for (int[] viewport : List.of(new int[]{640,480,1},new int[]{1280,960,2},new int[]{1920,1080,1})) {
            int w=viewport[0], h=viewport[1];
            hud.density(viewport[2]);
            hud.open(original);
            var l=hud.layout(w,h);
            assertTrue((l.y()+142+l.visible()*27+92)*l.scale()<=h);
            assertTrue(l.x()>=0);
            click(l,w,h,212,155);
            assertEquals(8,hud.profile().integer(LOD));
            click(l,w,h,318,155);
            assertEquals(12,hud.profile().integer(LOD));
            click(l,w,h,215,119);
            assertTrue(hud.colours());
            var changed=EnumSet.noneOf(Key.class);
            int count=(int)Arrays.stream(Key.values()).filter(k->k.tab==Tab.WORLD).count();
            for (int i=0; i<count; i++) {
                l=hud.layout(w,h);
                int y=155+(i-hud.offset())*27;
                assertTrue(y<142+l.visible()*27);
                var before=hud.profile();
                click(l,w,h,212,y);
                if (hud.profile()==before) click(l,w,h,318,y);
                for (var k:Key.values()) if (!before.get(k).equals(hud.profile().get(k)))
                    assertTrue(k.tab==Tab.WORLD && changed.add(k));
                hud.scroll(-1);
            }
            assertEquals(count,changed.size());
            assertEquals(LodHud.Command.CANCEL,click(l,w,h,90,142+l.visible()*27+67));
            assertEquals(LodHud.Command.SAVE,click(l,w,h,258,142+l.visible()*27+67));
            assertEquals(LodHud.Command.NONE,click(l,w,h,-1,155));
            assertEquals(LodHud.Command.UNHANDLED,hud.key(GLFW_KEY_F10,GLFW_PRESS));
        }
    }

    private LodHud.Command click(LodHud.Layout l,int w,int h,int x,int y) {
        return hud.click((l.x()+x)*l.scale(),(l.y()+y)*l.scale(),w,h);
    }

    @Test void terrainSaveKeepsLocalGraphicsEvenWhenSessionOverridesDiffer(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("graphics.properties");
        original.save(file);
        var session = original.with(AA,"OFF").with(SCALE,"0.5").with(LOD,"2");
        var local = GraphicsProfile.localPreferences(file).profile();
        local.withTerrainFrom(session).save(file);
        assertEquals(original.with(LOD,"2"), GraphicsProfile.localPreferences(file).profile());
    }

    @Test void allChoicesRoundTripAndOldProfilesKeepDefaults(@TempDir Path dir) throws Exception {
        var options=original.properties();
        for (Key k:Key.values()) if (k.tab==Tab.WORLD) {
            options.remove(k.name());
            for (String value:k.values) {
                var profile=original.with(k,value);
                assertEquals(profile,parse(profile.properties()));
            }
            assertThrows(IllegalArgumentException.class,()->original.with(k,"-1"));
        }
        var migrated=parse(options);
        assertEquals(400,migrated.integer(TRANSITION));
        assertEquals(32,migrated.integer(FULL_RADIUS));
        var profile=original.with(SLOPE_LIGHT,"25").with(GROUND_TEXTURE,"0").with(SHADOW_DISTANCE,"64");
        var file=dir.resolve("graphics.properties");
        profile.save(file);
        assertEquals(profile,GraphicsProfile.load(file).profile());
        var settings=new RenderSettings();
        settings.terrain(profile);
        assertEquals(.75f,settings.slopeReduction);
        assertEquals(1,settings.textureReduction);
        assertEquals(64,settings.shadowDistance);
        settings.terrain(migrated);
        assertEquals(0,settings.slopeReduction);
        assertEquals(0,settings.textureReduction);
    }
}
