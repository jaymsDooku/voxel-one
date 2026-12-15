import dev.jayms.*;
import dev.jayms.net.*;
import dev.jayms.net.city.GameConfig;
import dev.jayms.player.Player;
import dev.jayms.render.GraphicsProfile;
import dev.jayms.ui.*;
import org.joml.Vector3f;
import java.nio.file.*;
import java.util.List;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Opt-in production streaming and F3 replay. See docs/density.md. */
public class DensityReplay implements Main.FrameObserver {
    private static final int WARMUP = 178, FRAMES = 32;
    private final Main game = new Main();
    private final Path output;
    private final boolean bridge;
    private final int width, height;
    private long handle;
    private int frame, waited;
    private final boolean settle = Boolean.getBoolean("density.settle");

    public static void main(String[] args) throws Exception {
        if ((args.length != 2 && args.length != 4) || !List.of("bridge", "fragment").contains(args[1]))
            throw new IllegalArgumentException("NEW_DIRECTORY bridge|fragment [width height]");
        Path output = Files.createDirectory(Path.of(args[0]).toAbsolutePath());
        System.setProperty("user.home", Files.createDirectory(output.resolve("home")).toString());
        var replay = new DensityReplay(output, args);
        replay.game.run(replay);
        if (replay.frame != WARMUP + FRAMES) throw new AssertionError("Incomplete replay");
    }

    private DensityReplay(Path output, String[] args) throws Exception {
        this.output = output;
        bridge = args[1].equals("bridge");
        width = args.length == 4 ? Integer.parseInt(args[2]) : 960;
        height = args.length == 4 ? Integer.parseInt(args[3]) : 540;
        GraphicsProfile.preset(GraphicsProfile.Preset.LOW)
                .with(GraphicsProfile.Key.TERRAIN_CACHE, "256")
                .with(GraphicsProfile.Key.SHADOWS, "MEDIUM")
                .with(GraphicsProfile.Key.SHADOW_DISTANCE, "64")
                .save(Controls.directory().resolve("graphics.properties"));
        set("offlineSave", output.resolve("sandbox.dat"));
        set("seed", 748291L);
        set("requestedGenerator", 3);
        set("gameConfig", GameConfig.sandbox());
        set("renderOnlyReplay", true);
        ((EngineEditor) get("engineEditor")).open = false;
    }

    private Object get(String name) throws Exception {
        var field = Main.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(game);
    }

    private void set(String name, Object value) throws Exception {
        var field = Main.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(game, value);
    }

    public void started(Main g) throws Exception {
        handle = ((dev.jayms.window.Window) get("window")).getHandle();
        glfwSetWindowSizeLimits(handle, 320, 240, GLFW_DONT_CARE, GLFW_DONT_CARE);
        glfwSetWindowSize(handle, width, height);
        set("isometric", false);
        World w = (World) get("world");
        if (bridge) {
            for (int i = -48; i < 48; i++) for (int k = 0; k < 6; k++) {
                int x = -512 + i, z = -840 + k;
                for (int y = 63; y < 66; y++) w.apply(new Protocol.Edit(x, y, z, Blocks.BRICKS));
                if (Math.floorMod(i + 3, 32) < 6)
                    for (int y = w.terrain().surfaceHeight(x, z) + 1; y < 63; y++)
                        w.apply(new Protocol.Edit(x, y, z, Blocks.STONE));
            }
            for (int x = 2; x <= 3; x++) for (int z = 0; z <= 1; z++) for (int y = 21; y <= 26; y++)
                w.apply(new Protocol.Edit(x, y, z, Blocks.AIR));
        } else {
            Chunk chunk = new Chunk();
            int count = Integer.getInteger("density.blocks", 14);
            if (count < 1 || count > 28) throw new IllegalArgumentException("Expected 1 to 28 blocks");
            for (int block = 0; block < count; block++)
                for (int a = 0; a < 16; a++) for (int b = 0; b < 16; b++) for (int d = 0; d < 16; d++)
                    if ((a + b + d) % 2 == 0)
                        chunk.apply(new Protocol.Edit(-510 + block % 7, 76 + block / 7, -649,
                                Blocks.piece(Blocks.BRICKS, 4), 4, a, b, d));
            w.addChunk(ChunkPos.fromBlock(-510, 76, -649), chunk);
        }
        System.out.println("Density replay " + (bridge ? "bridge" : "fragment") + " " + glGetString(GL_RENDERER));
    }

    private void press(int key) {
        var callback = glfwSetKeyCallback(handle, null);
        glfwSetKeyCallback(handle, callback);
        callback.invoke(handle, key, 0, GLFW_PRESS, 0);
        callback.invoke(handle, key, 0, GLFW_RELEASE, 0);
    }

    public void beforeFrame(Main g) throws Exception {
        ((ControlsMenu) get("menu")).open = false;
        int i = frame - WARMUP;
        float x = (bridge ? -511.5f : -504f) + Math.max(0, i) / 16f;
        Player player = new Player(new Vector3f(x, 78, -639.5f), -90, -12, (Camera) get("camera"));
        player.toggleFlight();
        set("player", player);
        if (i == 0 && Boolean.getBoolean("record")) press(GLFW_KEY_F10);
        if (i == 0 || i == 14 || i == 28) press(GLFW_KEY_F3);
    }

    public void afterFrame(Main g) throws Exception {
        if (glGetError() != GL_NO_ERROR) throw new AssertionError("GL error at " + frame);
        int i = frame - WARMUP;
        if (i == -1 && !bridge && settle) {
            var world = (World) get("world");
            var pos = ChunkPos.fromBlock(-510, 76, -649);
            var chunk = world.getLoadedChunks().get(pos);
            var column = new ChunkPos(pos.chunkX(), 0, pos.chunkZ());
            var pipeline = (dev.jayms.render.RenderPipeline) get("rendering");
            if (chunk == null || chunk.dirty() || chunk.getMesh() == null
                    || !world.renderedColumns().contains(column)
                    || (chunk.brickTexture() != null ? pipeline.traversedChunks == 0
                            : pipeline.submittedDetailQuads < chunk.installedQuads())) {
                if (++waited > 1200) throw new AssertionError("Fragment column did not settle");
                return;
            }
            System.out.println("Extra warmup " + waited + ", fragment pages " + chunk.meshPages().size()
                    + ", quads " + chunk.installedQuads() + ", coarse " + chunk.coarseMesh()
                    + ", traversed " + pipeline.traversedChunks);
        }
        if (i == 12 || i == 26) {
            RenderDebug expected = i == 12 ? RenderDebug.STATS : RenderDebug.LOD;
            if (get("renderDebug") != expected) throw new AssertionError("F3 mode");
            var lines = List.of((String[]) get("debugLines"));
            Files.write(output.resolve(expected + ".txt"), lines);
            System.out.println("Frame " + frame + " " + lines);
        }
        if (i == 30 && Boolean.getBoolean("record")) press(GLFW_KEY_F10);
        if (++frame == WARMUP + FRAMES) {
            if (get("renderDebug") != RenderDebug.OFF) throw new AssertionError("F3 off");
            glfwSetWindowShouldClose(handle, true);
        }
    }
}
