import dev.jayms.*;
import dev.jayms.net.*;
import dev.jayms.net.city.GameConfig;
import dev.jayms.player.Player;
import dev.jayms.render.*;
import dev.jayms.ui.*;
import static dev.jayms.DenseDistrict.*;
import org.joml.FrustumIntersection;
import java.io.*;
import java.lang.management.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** End-to-end city route. Measurements never grant hardware qualification. */
public final class DenseCityReplay implements Main.FrameObserver {
    private static final long START=System.nanoTime();
    private static final int WIDTH=Integer.getInteger("width",1920),HEIGHT=Integer.getInteger("height",1080);
    private static final int SECONDS=Integer.getInteger("seconds",120);
    private static final boolean RECORD=Boolean.getBoolean("record"), PLAY=Boolean.getBoolean("interactive");
    private static final int ACTIONS=Integer.getInteger("actions",SECONDS>=120 ? 5 : 3);
    private static final double MS=1e6;
    private static final boolean PROFILE=Boolean.getBoolean("gpuProfile");
    private PrintWriter intervals;
    private java.lang.reflect.Method traceFrame;
    private final Properties metadata=new Properties();
    private final Properties sceneStats=new Properties();
    private final Schedule schedule;
    private View point;
    private int actionIndex;
    private static final boolean BACKLOG=Boolean.getBoolean("backlog");
    private final Map<Chunk,Mesh> pendingBacklog=new LinkedHashMap<>();
    private int backlogReplaced,peakWaiting,peakQueued,lastReplacement;
    private ByteBuffer pixels;
    private final Main game=new Main();
    private final PrintWriter frames,edits;
    private final Path save;
    private final String expected;
    private final ByteBuffer pixel=ByteBuffer.allocateDirect(4);
    private final List<Long> durations=new ArrayList<>(),visibility=new ArrayList<>();
    private final List<BufferPoolMXBean> pools=ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class);
    private long handle,last,warm,actionStart,peakHeap,peakDirect,peakMesh,peakTerrain,peakTargets;
    private int cold,action,coveredPhases;
    private boolean ready,done,awaitingRender;
    private long draws,triangles,detailUpload;
    private World world;
    private SurvivalWorld local;
    private DetailedMeshScheduler detail;
    private DistantTerrainRenderer distant;
    private RenderPipeline pipeline;
    // The same source can run against a client predating the experimental shader.
    private boolean depthRequested;
    private java.lang.reflect.Field opaqueChunks,opaqueQuads,lateSky,depthPages,depthQuads;
    private java.lang.reflect.Method simplePost;
    private WorldVoxels.History.Undo undo;
    private Player player;
    private long minimumLive=Long.MAX_VALUE;
    private int wrong,missing,failures,seams,collisions;

    // Null schedule preserves the elapsed-time route, including interactive and F10 runs.
    record Schedule(int frames,int actions,boolean reference) {
        static Schedule parse(Properties options) {
            String value=options.getProperty("frames");
            String capture=options.getProperty("reference","false");
            if (!capture.equals("true") && !capture.equals("false"))
                throw new IllegalArgumentException("Expected reference=true or false");
            if (value==null && capture.equals("false")) return null;
            if (options.containsKey("seconds") || Boolean.parseBoolean(options.getProperty("interactive"))
                    || Boolean.parseBoolean(options.getProperty("record")))
                throw new IllegalArgumentException("Fixed replay conflicts with seconds, interactive or record");
            return new Schedule(positive("frames",value),positive("actions",options.getProperty("actions","5")),
                    Boolean.parseBoolean(capture));
        }

        private static int positive(String key,String value) {
            if (value==null || !value.matches("[1-9][0-9]{0,6}") || Integer.parseInt(value)>1_000_000)
                throw new IllegalArgumentException("Expected "+key+" in 1..1000000");
            return Integer.parseInt(value);
        }

        Schedule {
            if (actions<3 || actions%2==0 || actions*10>frames*3)
                throw new IllegalArgumentException("Expected odd actions >=3 fitting the first 30% of frames");
            int mask=0;
            for (int i=0;i<frames;i++) mask|=1<<DenseDistrict.camera(i/(float)frames).segment();
            if (mask!=ROUTE_MASK) throw new IllegalArgumentException("frames must cover every segment");
        }

        int index(int action) {
            return (int)(3L*frames*action/(10L*actions));
        }

        boolean start(int i,int completed,boolean pending) {
            if (completed==actions) return false;
            if (i/(float)frames>=.34f || (pending && completed+1<actions && i>=index(completed+1))
                    || (!pending && i>index(completed)))
                throw new AssertionError("Missed edit deadline at frame "+i+" for action "+completed);
            return !pending && i==index(completed);
        }
    }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        var schedule=Schedule.parse(System.getProperties());
        if (PROFILE && (schedule==null || schedule.reference()))
            throw new IllegalArgumentException("gpuProfile requires fixed frames without reference images");
        if (ACTIONS<3 || ACTIONS%2==0) throw new IllegalArgumentException("Expected an odd action count >=3");
        if (args.length!=1 || SECONDS<8) throw new IllegalArgumentException("Expected NEW_DIRECTORY and seconds >= 8");
        var dir=Files.createDirectory(Path.of(args[0]).toAbsolutePath());
        System.setProperty("user.home",Files.createDirectory(dir.resolve("home")).toString());
        try(var frames=new PrintWriter(Files.newBufferedWriter(dir.resolve("frames.csv")));
            var edits=new PrintWriter(Files.newBufferedWriter(dir.resolve("edits.csv")));
            var intervals=PROFILE ? new PrintWriter(Files.newBufferedWriter(dir.resolve("gpu.csv"))) : null) {
            var r=new DenseCityReplay(dir,frames,edits,schedule);
            r.intervals=intervals;
            try {
                r.game.run(r);
            } finally {
                try(var out=Files.newOutputStream(dir.resolve("run.properties"))) {
                    r.metadata.store(out,"DenseCityReplay");
                }
            }
            if (PLAY) return;
            if ((PROFILE && intervals.checkError()) || !r.done || frames.checkError() || edits.checkError()) throw new AssertionError("Incomplete replay");
            r.report();
        }
    }

    private DenseCityReplay(Path dir,PrintWriter frames,PrintWriter edits,Schedule schedule) throws Exception {
        this.schedule=schedule;
        if (BACKLOG) {
            if (schedule==null || schedule.actions()!=3)
                throw new IllegalArgumentException("Backlog requires fixed frames and three actions");
            metadata.setProperty("backlog","six-resident-meshes-per-action-v1");
        }
        this.frames=frames;
        this.edits=edits;
        frames.println("phase,frame,elapsed_ns,wall_ns,x,y,z,active_chunks,active_cells,logical_nodes,active_windows,"
                +"installed_quads,installed_bytes,visible_chunks,submitted_detail_quads,submitted_detail_bytes,"
                +"draws,triangles,far_submitted,far_deferred,temp_roots,missing_area,mesh_bytes,far_cpu_charged,"
                +"heap_used,direct_used,pending_pages,detail_upload_bytes,far_upload_bytes,"
                +"segment,yaw,pitch,render_width,render_height,gpu_samples,gpu_smoothed_ms,"
                +"shadows_last_ms,probes_last_ms,terrain_last_ms,water_last_ms,post_last_ms,"
                +"atmosphere_samples,atmosphere_smoothed_ms,table_smoothed_ms,atmosphere_last_ms,table_last_ms,"
                +"timing_valid,opaque_detail_chunks,opaque_detail_quads,late_sky,simple_post,depth_requested,depth_pages,depth_quads");
        edits.println("action,operation,elapsed_ns,latency_ns,r,g,b,start_index,visible_index,timing_valid");
        save=dir.resolve("district.dat");
        var state=create(save);
        metadata.setProperty("input_sha",digest(state));
        metadata.setProperty("fixture_ns",""+(System.nanoTime()-START));
        metadata.setProperty("seed",""+SEED);
        metadata.setProperty("generator",""+VERSION);
        metadata.setProperty("revision",System.getProperty("revision","unspecified"));
        metadata.setProperty("mode",PROFILE?"gpu":schedule==null?"seconds":reference()?"reference":"frames");
        metadata.setProperty("timing_valid",""+timingValid());
        metadata.setProperty(schedule==null?"seconds":"frames",""+(schedule==null?SECONDS:schedule.frames()));
        metadata.setProperty("actions",""+ACTIONS);
        System.out.printf("revision=%s seed=%d V%d input_bytes=%d input_sha=%s fixture_ms=%.2f%n",
                System.getProperty("revision","unspecified"),SEED,VERSION,Files.size(save),metadata.getProperty("input_sha"),
                (System.nanoTime()-START)/MS);
        WorldVoxels.remember(state.edits,BLUE);
        expected=digest(state);
        metadata.setProperty("simple_post_override",System.getProperty("voxel.simplePost","default"));
        metadata.setProperty("late_sky_override",System.getProperty("voxel.lateSky","default"));
        GraphicsProfile.preset(GraphicsProfile.Preset.LOW)
                .with(GraphicsProfile.Key.CLOUDS,Boolean.getBoolean("clouds")?"ON":"OFF")
                .with(GraphicsProfile.Key.HORIZON,"512").with(GraphicsProfile.Key.AA,"OFF")
                .with(GraphicsProfile.Key.SHADOWS,"OFF").with(GraphicsProfile.Key.VSYNC,"OFF")
                .with(GraphicsProfile.Key.DETAIL,"64").with(GraphicsProfile.Key.AUTO_EXPOSURE,"OFF")
                .save(Controls.directory().resolve("graphics.properties"));
        set("offlineSave",save);
        set("seed",SEED);
        set("requestedGenerator",VERSION);
        set("gameConfig",GameConfig.sandbox());
        set("renderOnlyReplay",!PLAY);
        ((EngineEditor)get("engineEditor")).open=false;
    }

    private boolean reference() {
        return schedule!=null && schedule.reference();
    }

    private boolean timingValid() {
        return !PROFILE && !reference() && !RECORD && !PLAY;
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
        glfwSetWindowSize(handle,WIDTH,HEIGHT);
        set("isometric",false);
        ((ControlsMenu)get("menu")).open=false;
        world=(World)get("world");
        local=(SurvivalWorld)get("local");
        detail=(DetailedMeshScheduler)get("detailedMeshes");
        distant=(DistantTerrainRenderer)get("distant");
        pipeline=(RenderPipeline)get("rendering");
        try {
            lateSky=RenderPipeline.class.getField("lateSky");
        } catch (NoSuchFieldException previousClient) {
            if (Boolean.getBoolean("voxel.lateSky")) throw previousClient;
        }
        try {
            simplePost=RenderPipeline.class.getMethod("simplePost");
        } catch (NoSuchMethodException previousClient) {
            if (Boolean.getBoolean("voxel.simplePost")) throw previousClient;
        }
        try {
            depthPages=RenderPipeline.class.getField("depthPages");
            depthQuads=RenderPipeline.class.getField("depthQuads");
            try {
                depthRequested=RenderPipeline.class.getField("detailDepth").getBoolean(pipeline);
            } catch (NoSuchFieldException optInClient) {
                depthRequested=Boolean.getBoolean("voxel.detailDepth");
            }
        } catch (NoSuchFieldException previousClient) {
            if (Boolean.getBoolean("voxel.detailDepth")) throw previousClient;
        }
        boolean requested=Boolean.getBoolean("voxel.opaqueDetail");
        metadata.setProperty("opaque_detail_requested",""+requested);
        try {
            opaqueChunks=RenderPipeline.class.getField("opaqueDetailChunks");
            opaqueQuads=RenderPipeline.class.getField("opaqueDetailQuads");
        } catch (NoSuchFieldException previousClient) {
            if (requested) throw previousClient;
        }
        System.out.printf("renderer=%s vendor=%s gl=%s forced33=%b os=%s arch=%s cpus=%d java=%s max_heap=%d "
                +"size=%dx%d %s timing_valid=%b LOW horizon=512 detail=64 AA/shadow/autoExposure/vsync=off record=%b%n",
                glGetString(GL_RENDERER),glGetString(GL_VENDOR),glGetString(GL_VERSION),Boolean.getBoolean("voxel.gl33"),
                System.getProperty("os.name"),System.getProperty("os.arch"),Runtime.getRuntime().availableProcessors(),
                System.getProperty("java.version"),Runtime.getRuntime().maxMemory(),WIDTH,HEIGHT,
                schedule==null?"seconds="+SECONDS:schedule,timingValid(),RECORD);
        for (var key:List.of("os.name","os.arch","os.version","java.version","java.vm.name"))
            metadata.setProperty(key,System.getProperty(key));
        metadata.setProperty("gl_renderer",glGetString(GL_RENDERER));
        metadata.setProperty("gl_vendor",glGetString(GL_VENDOR));
        metadata.setProperty("gl_version",glGetString(GL_VERSION));
        metadata.setProperty("forced33",""+Boolean.getBoolean("voxel.gl33"));
        metadata.setProperty("cpus",""+Runtime.getRuntime().availableProcessors());
        metadata.setProperty("max_heap",""+Runtime.getRuntime().maxMemory());
        metadata.setProperty("width",""+WIDTH);
        metadata.setProperty("height",""+HEIGHT);
        metadata.setProperty("record",""+RECORD);
        for (var name:List.of("voxel.visibility","voxel.brickTraversal","voxel.experimentalGpuDraw","traceRGB"))
            metadata.setProperty(name,System.getProperty(name,"default"));
        var effective=((GraphicsController)get("graphics")).transaction.effective();
        for(var key:GraphicsProfile.Key.values()) {
            metadata.setProperty("graphics."+key,effective.get(key));
            System.out.print(key+"="+effective.get(key)+" ");
        }
        System.out.println();
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            metadata.setProperty("os_visible_memory_bytes",""+os.getTotalMemorySize());
            System.out.println("os_visible_memory_bytes="+os.getTotalMemorySize());
        }
        if (PLAY) return;
        if (PROFILE) {
            // Preserve source compatibility with clients predating pass capture for ordinary comparisons.
            traceFrame=RenderPipeline.class.getMethod("traceFrame",boolean.class,int.class,int.class);
            var runId=UUID.randomUUID();
            metadata.setProperty("run_id",runId.toString());
            int bits=(int)RenderPipeline.class.getMethod("startTrace",PrintWriter.class,UUID.class)
                    .invoke(pipeline,intervals,runId);
            metadata.setProperty("timestamp_bits",""+bits);
            metadata.setProperty("detail_depth",""+depthRequested);
            metadata.setProperty("voxel.skipEmptyClouds",System.getProperty("voxel.skipEmptyClouds","true"));
        }
        long preload=System.nanoTime();
        world.stream(8.5f,24.5f,81);
        System.out.println(audit(world,local));
        long fixed=count(world,true).occupied();
        if (fixed!=3_007_365_056L) throw new AssertionError("Unexpected fixed occupancy "+fixed);
        metadata.setProperty("fixed_occupied",""+fixed);
        seams=DenseDistrict.checkRoad(world);
        collisions=checkRoute(world);
        System.out.println("seam_samples="+seams+" collision_samples="+collisions);
        // Charge explicit initial generation and real worker/GL jobs to cold time.
        var frustum=new FrustumIntersection();
        while(world.renderedColumns().size()<81 || detail.queued()!=0) {
            if (System.nanoTime()-preload>120_000_000_000L) throw new AssertionError("Cold detail timeout");
            detail.update(world,8.5f,24.5f,frustum,80,80,2_000_000L,2*1024*1024);
            glfwPollEvents();
            Thread.sleep(1);
        }
        metadata.setProperty("preload_ns",""+(System.nanoTime()-preload));
        System.out.printf("preload_ms=%.2f startup_to_preload_ms=%.2f%n",
                (System.nanoTime()-preload)/MS,(System.nanoTime()-START)/MS);
    }

    private boolean nearReady() {
        var columns=world.renderedColumns();
        for(int x=-3;x<=3;x++) for(int z=-2;z<=4;z++)
            if(!columns.contains(new ChunkPos(x,0,z))) return false;
        return true;
    }

    private void record() {
        var callback=glfwSetKeyCallback(handle,null);
        glfwSetKeyCallback(handle,callback);
        callback.invoke(handle,GLFW_KEY_F10,0,GLFW_PRESS,0);
        callback.invoke(handle,GLFW_KEY_F10,0,GLFW_RELEASE,0);
    }

    private void camera(float time) throws Exception {
        point=DenseDistrict.camera(time);
        player=new Player(point.position(),point.yaw(),point.pitch(),(Camera)get("camera"));
        player.toggleFlight();
        set("player",player);
        if (warm!=0) coveredPhases|=1<<point.segment();
    }

    public void beforeFrame(Main game) throws Exception {
        if (PLAY) return;
        long now=System.nanoTime();
        if (awaitingRender) throw new AssertionError("Frame skipped before render completion");
        if (last!=0) {
            long elapsed=now-last;
            if (warm!=0) durations.add(elapsed);
            sample(now,elapsed);
        }
        if (ready && warm==0) {
            metadata.setProperty("cold_frames",""+cold);
            warm=System.nanoTime();
            metadata.setProperty("startup_to_warm_ns",""+(warm-START));
            if (RECORD) record();
            System.out.printf("cold_frames=%d startup_to_warm_ms=%.2f%n",cold,(warm-START)/MS);
        }
        last=warm>now ? warm : now;
        int i=durations.size();
        float time=warm==0 ? 0 : schedule!=null ? i/(float)schedule.frames() : (float)((last-warm)/(SECONDS*1e9));
        if(time>=1) {
            if(RECORD) record();
            if (PROFILE) {
                RenderPipeline.class.getMethod("stopTrace").invoke(pipeline);
                if (glGetError()!=GL_NO_ERROR) throw new AssertionError("GL error closing GPU trace");
            }
            collectSceneStats();
            done=true;
            glfwSetWindowShouldClose(handle,true);
            return;
        }
        if(warm==0 && now-START>420_000_000_000L) throw new AssertionError("Cold settle timeout");
        awaitingRender=true;
        camera(time);
        if (PROFILE) traceFrame.invoke(pipeline,warm!=0,(warm==0?cold:i)+1,point.segment());
        if (warm!=0 && (schedule!=null ? schedule.start(i,action,actionStart!=0)
                : action<ACTIONS && actionStart==0 && time>=.30*action/ACTIONS && time<.34)) {
            if (BACKLOG) queueBacklog();
            actionIndex=i;
            actionStart=System.nanoTime();
            if(action%2==0) {
                undo=local.edits.applyBatch(BrickEdits.Frame.delta(VERSION,local.edits.revision(),List.of(BLUE)),
                        VERSION,local.models);
                world.apply(BLUE);
            } else {
                undo.restore();
                world.apply(local.edits.get(PANEL.key()));
            }
            var hit=BlockRaycaster.cast(world,player.eyePosition(),player.facingDirection(),6);
            if(hit==null || hit.x()!=6 || hit.y()!=28 || hit.z()!=17 || hit.normalZ()!=1
                    || Math.abs(hit.distance()-3.5f)>.001f) wrong++;
        }
    }

    // Eighteen distinct surrounding building chunks. Exclude the sign and its six neighbours.
    // Mark for ordinary scheduled replacement without changing the world or bypassing budgets.
    private void queueBacklog() {
        int[][] offsets=switch(action) {
            case 0 -> new int[][]{{1,-1},{1,0},{1,2}};
            case 1 -> new int[][]{{2,-1},{2,0},{2,1}};
            default -> new int[][]{{2,2},{2,3},{1,3}};
        };
        for (int side:new int[]{-1,1}) for (var offset:offsets) {
            var pos=new ChunkPos(side*offset[0],1,offset[1]);
            var chunk=world.getLoadedChunks().get(pos);
            if (chunk==null || chunk.dirty() || chunk.coarseMesh() || chunk.getMesh()==null)
                throw new AssertionError("Missing installed backlog mesh "+pos);
            pendingBacklog.put(chunk,chunk.getMesh());
            chunk.markDirty();
        }
    }

    private void checkBacklog() {
        peakWaiting=Math.max(peakWaiting,detail.waiting());
        peakQueued=Math.max(peakQueued,detail.queued());
        var iterator=pendingBacklog.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry=iterator.next();
            var chunk=entry.getKey();
            if (world.getLoadedChunks().get(chunk.position())!=chunk || chunk.getMesh()==null || chunk.coarseMesh())
                throw new AssertionError("Backlog lost resident detail");
            if (chunk.dirty()) continue;
            if (chunk.getMesh()==entry.getValue()) throw new AssertionError("Missing replacement");
            iterator.remove();
            backlogReplaced++;
            lastReplacement=durations.size();
        }
    }

    // afterFrame sees the completed back buffer before window.swapBuffers().
    private void capture(int index) throws IOException {
        if (pixels==null) pixels=ByteBuffer.allocateDirect(Math.multiplyExact(Math.multiplyExact(WIDTH,HEIGHT),4));
        glReadBuffer(GL_BACK);
        glReadPixels(0,0,WIDTH,HEIGHT,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
        var image=new java.awt.image.BufferedImage(WIDTH,HEIGHT,java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y=0;y<HEIGHT;y++) for (int x=0;x<WIDTH;x++)
            image.setRGB(x,HEIGHT-1-y,pixels.getInt(4*(y*WIDTH+x))>>>8);
        var file=save.resolveSibling("reference-"+point.segment()+"-"+index+".png");
        if (!javax.imageio.ImageIO.write(image,"png",file.toFile())) throw new IOException("Missing PNG writer");
    }

    private int red,green,blue;
    private void readPanel() {
        glReadPixels(WIDTH/2+HEIGHT/32,HEIGHT/2,1,1,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
        red=pixel.get(0)&255;
        green=pixel.get(1)&255;
        blue=pixel.get(2)&255;
    }

    public void afterFrame(Main game) throws Exception {
        if (PLAY || done) return;
        if (!awaitingRender) throw new AssertionError("Unexpected render completion");
        if ((int)get("framebufferWidth")!=WIDTH || (int)get("framebufferHeight")!=HEIGHT)
            throw new AssertionError("Unexpected framebuffer dimensions");
        var chunk=world.getLoadedChunks().get(ChunkPos.fromBlock(6,28,17));
        if (warm==0) {
            cold++;
            readPanel();
            var far=distant.stats().streaming();
            ready=cold>=16 && far.provisional()==0 && far.cameraStep()==1 && nearReady() && !chunk.dirty()
                    && red>blue+20 && red>green+20;
            if (cold%30==0) System.out.printf("settle=%d cameraStep=%d rgb=%d,%d,%d near=%b%n",
                    cold,far.cameraStep(),red,green,blue,nearReady());
        } else if (actionStart!=0 && (schedule!=null ? point.segment()==0 : System.nanoTime()-warm<.34*SECONDS*1e9)) {
            readPanel();
            boolean add=action%2==0;
            if (Boolean.getBoolean("traceRGB")) System.out.printf("edit=%d pixel=%d,%d,%d xyz=%s dirty=%b coarse=%b%n",action,red,green,blue,player.position(),chunk.dirty(),chunk.coarseMesh());
            if (!chunk.dirty() && !chunk.coarseMesh() && chunk.getMesh()!=null
                    && (add ? blue>red+20 && blue>green+20 : red>blue+20 && red>green+20)) {
                long now=System.nanoTime();
                visibility.add(now-actionStart);
                edits.println(action+","+(add?"blue":"undo")+","+(now-warm)+","+(now-actionStart)+","+red+","+green+","+blue
                        +","+actionIndex+","+durations.size()+","+timingValid());
                if (world.regionValue(PANEL)!=WorldVoxels.encode(add ? BLUE : PANEL)) wrong++;
                action++;
                actionStart=0;
            }
        }
        if (BACKLOG && !pendingBacklog.isEmpty()) checkBacklog();
        if (reference() && warm!=0) {
            int next=durations.size()+1;
            if (next==schedule.frames() || DenseDistrict.camera(next/(float)schedule.frames()).segment()!=point.segment())
                capture(next-1);
        }
        draws=Mesh.drawCalls();
        triangles=Mesh.triangles();
        detailUpload=detail.uploadBytes;
        if(glGetError()!=GL_NO_ERROR) throw new AssertionError("GL error");
        awaitingRender=false;
    }

    private void sample(long now,long elapsed) throws ReflectiveOperationException {
        var live=count(world,false);
        var loaded=DensityStats.loaded(world,detail);
        var far=distant.stats();
        var s=far.streaming();
        var pos=player.position();
        long heap=Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory();
        long direct=pools.stream().mapToLong(BufferPoolMXBean::getMemoryUsed).sum();
        long meshes=Mesh.estimatedResidentBytes()+BrickTexture.residentBytes();
        long terrain=s.cpuCache()+s.cpuReady()+s.cpuReserved()+s.cpuScratch();
        peakHeap=Math.max(peakHeap,heap);
        peakDirect=Math.max(peakDirect,direct);
        peakMesh=Math.max(peakMesh,meshes);
        peakTargets=Math.max(peakTargets,pipeline.estimatedTargetBytes());
        peakTerrain=Math.max(peakTerrain,s.cpuPeak());
        if (warm!=0) minimumLive=Math.min(minimumLive,live.occupied());
        if (s.missingArea()!=0) missing++;
        if (loaded.absent()+loaded.retained()+loaded.coarse()+s.failures()>0) failures++;
        frames.println((warm==0?"cold":"warm")+","+(warm==0?cold:durations.size())+","+(now-(warm==0?START:warm))
                +","+elapsed+","+pos.x+","+pos.y+","+pos.z+","+live.chunks()+","+live.occupied()+","+live.nodes()
                +","+live.windows()+","+loaded.quads()+","+loaded.bytes()+","+pipeline.visibleChunks+","
                +pipeline.submittedDetailQuads+","+pipeline.submittedDetailBytes+","+draws+","+triangles
                +","+far.submitted()+","+far.deferred()+","+s.provisional()+","+s.missingArea()+","+meshes+","
                +terrain+","+heap+","+direct+","+detail.pendingPages()+","+detailUpload+","+far.uploadBytes()
                +","+point.segment()+","+point.yaw()+","+point.pitch()+","+pipeline.actualWidth()+","+pipeline.actualHeight()
                +","+pipeline.gpuSamples()+","+(pipeline.gpuSamples()==0?Float.NaN:pipeline.gpuMillis())
                +","+pipeline.shadowsGpuMillis()+","+pipeline.probesGpuMillis()+","+pipeline.terrainGpuMillis()
                +","+pipeline.waterGpuMillis()+","+pipeline.postGpuMillis()+","+pipeline.atmosphereGpuSamples()
                +(pipeline.atmosphereGpuSamples()==0 ? ",NaN,NaN,NaN,NaN" :
                  ","+pipeline.atmosphereGpuMillis()+","+pipeline.atmosphereTableGpuMillis()
                  +","+pipeline.atmosphereGpuLast()+","+pipeline.atmosphereTableGpuLast())
                +","+timingValid()+","+(opaqueChunks==null?0:opaqueChunks.getInt(pipeline))
                +","+(opaqueQuads==null?0:opaqueQuads.getLong(pipeline))
                +","+(lateSky!=null && lateSky.getBoolean(pipeline))
                +","+(simplePost!=null && (boolean)simplePost.invoke(pipeline))
                +","+depthRequested
                +","+(depthPages==null?0:depthPages.getInt(pipeline))
                +","+(depthQuads==null?0:depthQuads.getLong(pipeline)));
        if ((cold+durations.size())%100==0) frames.flush();
    }

    private static double p(List<Long> samples,int percentile) {
        return samples.isEmpty() ? Double.NaN : samples.get((samples.size()*percentile-1)/100)/MS;
    }

    private static void printLinuxField(String file,String field) {
        if (!Files.isReadable(Path.of(file))) return;
        try(var lines=Files.lines(Path.of(file))) {
            lines.filter(line->line.startsWith(field)).findFirst().ifPresent(System.out::println);
        } catch(IOException ignored) { System.out.println(field+" unavailable"); }
    }

    private void collectSceneStats() throws ReflectiveOperationException {
        boolean shared=Boolean.getBoolean("voxel.sharedDetail");
        sceneStats.setProperty("shared_requested",""+shared);
        try {
            var stats=(Map<?,?>)RenderPipeline.class.getMethod("detailStats").invoke(pipeline);
            stats.forEach((key,value)->sceneStats.setProperty(key.toString(),value.toString()));
        } catch (NoSuchMethodException previousClient) {
            if (shared) throw previousClient;
        }
        boolean requested=Boolean.getBoolean("voxel.directScene");
        sceneStats.setProperty("direct_requested",""+requested);
        try {
            for (String key:List.of("directFinishes","finishBlits","waterBlits","sceneBytes"))
                sceneStats.setProperty(key,""+RenderPipeline.class.getMethod(key).invoke(pipeline));
        } catch (NoSuchMethodException previousClient) {
            // Old clients have no counters. Never infer measurements from flags.
            if (requested) throw previousClient;
        }
    }

    private void report() throws Exception {
        if (BACKLOG) {
            System.out.printf("backlog_replaced=%d last_index=%d peak_waiting=%d peak_queued=%d%n",
                    backlogReplaced,lastReplacement,peakWaiting,peakQueued);
            if (backlogReplaced!=18 || !pendingBacklog.isEmpty() || peakWaiting==0 || peakQueued==0)
                throw new AssertionError("Backlog did not queue and drain");
        }
        Collections.sort(durations);
        Collections.sort(visibility);
        var loaded=new SurvivalWorld(save,0);
        boolean reload=BLUE.equals(loaded.edits.get(PANEL.key())) && expected.equals(digest(local)) && expected.equals(digest(loaded));
        System.out.printf("timing_valid=%b warm_frames=%d p50_ms=%.3f p95_ms=%.3f p99_ms=%.3f edits=%d edit_p95_ms=%.3f "
                +"minimum_active_cells=%d route_mask=%x wrong_hits=%d missing_frames=%d failed_frames=%d reload=%b save_sha=%s%n",
                timingValid(),durations.size(),p(durations,50),p(durations,95),p(durations,99),action,p(visibility,95),minimumLive,
                coveredPhases,wrong,missing,failures,reload,digest(loaded));
        System.out.printf("peak_heap=%d peak_buffer_pools=%d sampled_mesh_bricks=%d peak_charged_far_cpu=%d "
                +"peak_mesh_buffers=%d sampled_render_targets=%d timing_targets_met=%b "
                +"memory_scope=partial qualification=UNVERIFIED%n",peakHeap,peakDirect,peakMesh,peakTerrain,
                Mesh.peakResidentBytes(),peakTargets,timingValid() && action==ACTIONS && p(durations,95)<=16.7
                        && p(durations,99)<33.3 && p(visibility,95)<100);
        printLinuxField("/proc/cpuinfo","model name");
        printLinuxField("/proc/self/status","VmHWM");
        if (schedule!=null && durations.size()!=schedule.frames()) throw new AssertionError("Wrong frame count");
        if (!reload || action!=ACTIONS || wrong+missing+failures!=0 || minimumLive<=2_000_000_000L
                || coveredPhases!=ROUTE_MASK) throw new AssertionError("Incomplete functional coverage");

        // Only publish the completion marker after every functional gate and reload passed.
        var result=new Properties();
        result.putAll(sceneStats);
        result.setProperty("complete","true");
        if (BACKLOG) {
            result.setProperty("backlog_replaced",""+backlogReplaced);
            result.setProperty("backlog_last_index",""+lastReplacement);
            result.setProperty("backlog_peak_waiting",""+peakWaiting);
            result.setProperty("backlog_peak_queued",""+peakQueued);
        }
        result.setProperty("run_id",PROFILE ? metadata.getProperty("run_id") : UUID.randomUUID().toString());
        result.setProperty("seam_samples",""+seams);
        result.setProperty("collision_samples",""+collisions);
        result.setProperty("warm_frames",""+durations.size());
        result.setProperty("edits",""+action);
        result.setProperty("minimum_active_cells",""+minimumLive);
        result.setProperty("route_mask",Integer.toHexString(coveredPhases));
        result.setProperty("wrong_hits",""+wrong);
        result.setProperty("missing_frames",""+missing);
        result.setProperty("failed_frames",""+failures);
        result.setProperty("reload",""+reload);
        result.setProperty("save_sha",expected);
        try(var out=Files.newOutputStream(save.resolveSibling("report.properties"))) {
            result.store(out,"DenseCityReplay success");
        }
    }
}
