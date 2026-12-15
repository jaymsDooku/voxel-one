package dev.jayms;

import static dev.jayms.ui.Controls.Action.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

import dev.jayms.ui.Controls;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RenderDebugTest {
    @Test
    void cyclesFromOffThroughCountersAndTint() {
        assertEquals(RenderDebug.STATS, RenderDebug.OFF.next());
        assertEquals(RenderDebug.LOD, RenderDebug.STATS.next());
        assertEquals(RenderDebug.OFF, RenderDebug.LOD.next());
    }

    @Test
    void bindingPersistsAndMigratesWithoutTakingCustomF3(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("controls.properties");
        assertEquals(GLFW_KEY_F3, new Controls(file).code(RENDER_DEBUG));
        Files.writeString(file, "DROP_ITEM=" + GLFW_KEY_F3);
        var controls = new Controls(file);
        assertEquals(GLFW_KEY_F3, controls.code(DROP_ITEM));
        assertNotEquals(GLFW_KEY_F3, controls.code(RENDER_DEBUG));
        assertEquals(GLFW_KEY_F9, controls.code(MAYOR_DASHBOARD));
        controls.bind(RENDER_DEBUG, -3);
        assertEquals(-3, new Controls(file).code(RENDER_DEBUG));
    }

    @Test
    void paletteCoversAllStepsAndStatsStartEmpty() {
        var root = new DistantTerrainPlan.Tile(0, 0, DistantTerrainPlan.ROOT_SIZE);
        assertEquals(root.step(), 1 << (RenderDebug.PALETTE.size() - 1));
        assertEquals(RenderDebug.PALETTE.size(), RenderDebug.PALETTE.stream().distinct().count());
        try (var renderer = new DistantTerrainRenderer(1)) {
            var stats = renderer.stats();
            assertEquals(0, stats.resident());
            assertEquals(0, stats.parentDraws());
            assertEquals(RenderDebug.PALETTE.size(), stats.lodDraws().size());
            assertEquals(stats.submitted(), stats.lodDraws().stream().mapToInt(i -> i).sum());
        }
    }
}
