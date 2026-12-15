import dev.jayms.*;
import dev.jayms.net.*;
import dev.jayms.net.city.GameConfig;
import dev.jayms.net.model.*;
import dev.jayms.player.Player;
import dev.jayms.render.GraphicsProfile;
import dev.jayms.ui.*;
import org.joml.Vector3f;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Matched 1/16 and cosmetic 1/32 captures through the production Main renderer. */
public class ArchitectureReplay implements Main.FrameObserver {
    private static final String[] VIEW={"close","oblique","distant"};
    private static final int SAMPLES=48;
    private final Main game=new Main();
    private final Path output;
    private final int type;
    private final long original;
    private final long[] times=new long[SAMPLES];
    private final boolean cosmetic=Boolean.getBoolean("voxel.cosmetic32");
    private int view,frame=-120;
    private long handle,start,draws;
    private final List<String> rows=new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        if (args.length==3 && args[0].equals("compare")) {
            Path off=Path.of(args[1]),on=Path.of(args[2]);
            for (Path path:List.of(off,on))
                if (Files.mismatch(off.resolve("input.dat"),path.resolve("sandbox.dat"))!=-1)
                    throw new AssertionError("Save changed");
            double a=contrast(off),b=contrast(on);
            System.out.printf("close pier mean adjacent luma difference off=%.3f on=%.3f%n",a,b);
            if (!(b>a)) throw new AssertionError("No close contrast improvement");
            return;
        }
        if (args.length!=1) throw new IllegalArgumentException("Expected a new output directory");
        Path out=Files.createDirectory(Path.of(args[0]).toAbsolutePath());
        var model=ModelGenerators.arcadeWindow();
        try (var stream=new DataOutputStream(Files.newOutputStream(out.resolve("arcade.vxm")))) {
            model.write(stream);
        }
        if (Boolean.getBoolean("exportOnly")) return;
        System.setProperty("user.home",Files.createDirectory(out.resolve("home")).toString());
        var replay=new ArchitectureReplay(out,model);
        replay.game.run(replay);
        if (replay.view!=VIEW.length) throw new AssertionError("Incomplete replay");
        Files.write(out.resolve("frames.csv"),replay.rows);
    }

    // Fixed patch on the brick pier to the left of the central window.
    private static double contrast(Path path) throws Exception {
        var image=javax.imageio.ImageIO.read(path.resolve("close.png").toFile());
        double sum=0;
        for(int y=130;y<350;y++) for(int x=265;x<325;x++) {
            double value=luma(image.getRGB(x,y));
            sum+=Math.abs(value-luma(image.getRGB(x+1,y)))+Math.abs(value-luma(image.getRGB(x,y+1)));
        }
        return sum/(2*60*220);
    }

    private static double luma(int rgb) {
        return .2126*(rgb>>16&255)+.7152*(rgb>>8&255)+.0722*(rgb&255);
    }

    private ArchitectureReplay(Path out,ModelDefinition model) throws Exception {
        output=out;
        rows.add("camera,frame,wall_ns,draws,model_bytes");
        Path path=out.resolve("sandbox.dat");
        var save=new SurvivalWorld(path,748291,3);
        type=save.models.register(model,"offline").id();
        original=ModelMesher.preflight(model.voxels()).bytes();
        for (int x=6;x<=10;x++) for (int y=75;y<=77;y++)
            WorldVoxels.remember(save.edits,new Protocol.Edit(x,y,5,type));
        save.save();
        Files.copy(path,out.resolve("input.dat"));
        GraphicsProfile.preset(GraphicsProfile.Preset.LOW)
                .with(GraphicsProfile.Key.HORIZON,"512").with(GraphicsProfile.Key.AA,"OFF")
                .with(GraphicsProfile.Key.SHADOWS,"OFF").with(GraphicsProfile.Key.VSYNC,"OFF")
                .with(GraphicsProfile.Key.AUTO_EXPOSURE,"OFF")
                .save(Controls.directory().resolve("graphics.properties"));
        set("offlineSave",path);
        set("seed",748291L);
        set("requestedGenerator",3);
        set("gameConfig",GameConfig.sandbox());
        set("renderOnlyReplay",true);
        ((EngineEditor)get("engineEditor")).open=false;
    }

    private Object get(String name) throws Exception {
        var field=Main.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(game);
    }

    private void set(String name,Object value) throws Exception {
        var field=Main.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(game,value);
    }

    public void started(Main g) throws Exception {
        handle=((dev.jayms.window.Window)get("window")).getHandle();
        glfwSetWindowSizeLimits(handle,320,240,GLFW_DONT_CARE,GLFW_DONT_CARE);
        glfwSetWindowSize(handle,960,540);
        set("isometric",false);
        System.out.println("revision="+System.getProperty("revision","unknown")+" renderer="+glGetString(GL_RENDERER)
                +" GL="+glGetString(GL_VERSION)+" seed=748291 V3 960x540 LOW horizon=512 AA/shadow/vsync/autoExposure=off"
                +" cosmetic32="+cosmetic+" model="+type+" instances=15");
    }

    private void record() {
        var callback=glfwSetKeyCallback(handle,null);
        glfwSetKeyCallback(handle,callback);
        callback.invoke(handle,GLFW_KEY_F10,0,GLFW_PRESS,0);
        callback.invoke(handle,GLFW_KEY_F10,0,GLFW_RELEASE,0);
    }

    public void beforeFrame(Main g) throws Exception {
        ((ControlsMenu)get("menu")).open=false;
        float dx=view==1 ? 1.6f : 0, dz=view==0 ? 1.05f : view==1 ? 1.75f : 8;
        var location=new Vector3f(8.5f+dx,76.5f-Player.EYE_HEIGHT,5.6875f+dz);
        var player=new Player(location,(float)Math.toDegrees(Math.atan2(-dz,-dx)),0,(Camera)get("camera"));
        player.toggleFlight();
        set("player",player);
        if (Boolean.getBoolean("record") && (view==0 && frame==0 || view==2 && frame==SAMPLES)) record();
        start=System.nanoTime();
    }

    public void afterFrame(Main game) throws Exception {
        glFinish();
        long elapsed=System.nanoTime()-start;
        if (glGetError()!=GL_NO_ERROR) throw new AssertionError("GL error");
        long bytes=((VoxelModelRenderer)get("modelRenderer")).geometryBytes(type);
        if (frame>=0 && (bytes==0 || cosmetic!=(bytes>original))) throw new AssertionError("Unexpected model "+bytes);
        if (frame>=0 && frame<SAMPLES) {
            times[frame]=elapsed;
            draws+=Mesh.drawCalls();
            rows.add(VIEW[view]+","+frame+","+elapsed+","+Mesh.drawCalls()+","+bytes);
        }
        if (frame++==SAMPLES) {
            capture();
            Arrays.sort(times);
            System.out.printf("%s n=%d p50/95/99_ms=%.3f/%.3f/%.3f model_bytes=%d quads=%d scene_draws_mean=%.2f%n",
                    VIEW[view],SAMPLES,times[23]/1e6,times[45]/1e6,times[47]/1e6,bytes,bytes/168,draws/(double)SAMPLES);
            draws=0;
            frame=-12;
            if (++view==VIEW.length) glfwSetWindowShouldClose(handle,true);
        }
    }

    private void capture() throws Exception {
        int w=(int)get("framebufferWidth"),h=(int)get("framebufferHeight");
        if (w!=960 || h!=540) throw new AssertionError("Expected 960x540 framebuffer");
        var pixels=java.nio.ByteBuffer.allocateDirect(w*h*4);
        glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
        var image=new java.awt.image.BufferedImage(w,h,java.awt.image.BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<h;y++) for(int x=0;x<w;x++) {
            int i=(x+y*w)*4;
            image.setRGB(x,h-1-y,(pixels.get(i)&255)<<16|(pixels.get(i+1)&255)<<8|(pixels.get(i+2)&255));
        }
        javax.imageio.ImageIO.write(image,"png",output.resolve(VIEW[view]+".png").toFile());
    }
}
