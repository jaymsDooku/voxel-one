package dev.jayms;

import static dev.jayms.ui.Controls.Action.*;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL11.*;

import dev.jayms.net.*;
import dev.jayms.net.city.*;
import dev.jayms.net.model.*;
import dev.jayms.player.*;
import dev.jayms.ui.*;
import dev.jayms.render.*;
import dev.jayms.window.Window;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import java.util.*;

public class Main {
    /** Optional render-thread observer for reproducible application playtests. */
    public interface FrameObserver {
        default void started(Main game) throws Exception {}
        default void loading(Main game,String stage) throws Exception {}
        default void beforeFrame(Main game) throws Exception {}
        default void afterFrame(Main game) throws Exception {}
    }
    private FrameObserver frameObserver;
    private Window window;
    private GraphicsController graphics;
    private final LodHud lodHud = new LodHud();
    private boolean capturedBeforeLod;
    private final PerformanceRecorder performance=new PerformanceRecorder();
    private final double[] performanceSample=new double[PerformanceRecorder.Metric.values().length];
    private long updateNanos,streamNanos,renderNanos,overlayNanos,videoNanos;
    private long previousAllocation=-1,previousGcCount,previousGcMillis;
    private final java.util.List<java.lang.management.GarbageCollectorMXBean> gcBeans=java.lang.management.ManagementFactory.getGarbageCollectorMXBeans();
    private boolean renderOnlyReplay;
    private PerformanceRecorder.Route performanceRoute=PerformanceRecorder.Route.MANUAL;
    private final dev.jayms.recording.ScreenRecorder recorder =
            new dev.jayms.recording.ScreenRecorder(Controls.directory().resolve("recordings"));
    private MultiplayerClient network;
    private Controls controls;
    private ControlsMenu menu;
    private CitySaves citySaves;
    private java.nio.file.Path requestedSave;
    private Overlay overlay;
    private ShaderProgram shader;
    private dev.jayms.render.RenderPipeline rendering;
    private Camera camera;
    private final IsometricCamera overview = new IsometricCamera();
    private final IsometricOrbitDrag orbitDrag = new IsometricOrbitDrag();
    private boolean isometric;
    private Player player;
    private PlayerModel playerModel;
    private HorseModel horseModel;
    private PlaneModel planeModel;
    private RailwayModel railwayModel;
    private RoadMarkingModel roadMarkingModel;
    private ShipModel shipModel;
    private final ShippingRoutes shippingRoutes = new ShippingRoutes();
    private Jeep jeep;
    private dev.jayms.audio.VehicleAudio vehicleAudio;
    private JeepModel jeepModel;
    private java.nio.file.Path jeepSave() { return offlineSave.resolveSibling(offlineSave.getFileName()+".jeep"); }
    private FarmModels farmModels;
    private final CityTools cityTools = new CityTools();
    private final BuildingInfo buildingInfo = new BuildingInfo();
    private final MayorDashboard mayorDashboard = new MayorDashboard();
    private GameConfig gameConfig = GameConfig.sandbox();
    private ProductionCatalog productionCatalog = ProductionCatalog.cityGame();

    private CityFrame renderCity;

    private CityFrame city() {
        if (renderCity != null) return renderCity;
        return network == null ? local.city.frame() : network.city;
    }

    private int riderId() {
        return network == null ? 1000000 : network.id;
    }

    private void cityCommand(CityCommand command) {
        if (network == null) {
            notice = local.city.command(command, riderId(), player.pose(0));
            cityTools.roadResult(command, notice);
        } else if (!network.cityCommand(command, result -> cityTools.roadResult(command, result), player.pose(network.id))) {
            notice = network.notice().isBlank() ? "Disconnected: reconnect to use city tools" : network.notice();
            cityTools.roadResult(command, notice);
        }
    }

    private CityFrame.Horse riding() {
        return city().visibleHorses().stream()
                .filter(h -> h.rider() == riderId())
                .findFirst()
                .orElse(null);
    }

    private VoxelModelRenderer modelRenderer;
    private DistantTerrainRenderer distant;
    private final SceneryRenderer scenery = new SceneryRenderer();
    private final DetailedMeshScheduler detailedMeshes=new DetailedMeshScheduler();
    private ModelEditor editor;
    private final EngineEditor engineEditor = new EngineEditor();
    private LightColorMenu lightColors;
    private int modelResults;
    private World world;
    private InventoryHud inventoryHud = new InventoryHud();
    private LocalGame local;
    private int requestedGenerator = Terrain.CURRENT_VERSION;
    private long seed = Terrain.DEFAULT_SEED;
    private java.nio.file.Path offlineSave = Controls.directory().resolve("offline-world.dat");
    private double nextSave;
    private boolean captured = true, firstMouse = true;
    private double mouseX, mouseY, nextNetworkUpdate;
    private int framebufferWidth = 1280, framebufferHeight = 720;
    private double dashboardScale=dashboardScaleSetting();
    private static double dashboardScaleSetting(){try{double value=Double.parseDouble(System.getProperty("voxel.dashboard.scale","1"));return Double.isFinite(value)?Math.max(1,Math.min(1.5,value)):1;}catch(NumberFormatException invalid){return 1;}}
    private int dashboardWidth(){return Math.max(1,(int)(window.getSize()[0]/dashboardScale));}
    private int dashboardHeight(){return Math.max(1,(int)(window.getSize()[1]/dashboardScale));}
    private final Map<String, Protocol.Edit> predicted = new HashMap<>();
    private final Matrix4f projection = new Matrix4f(), view = new Matrix4f();
    private final FrustumIntersection frustum = new FrustumIntersection();
    private String notice = "";
    private final dev.jayms.physics.CityMissiles missiles = new dev.jayms.physics.CityMissiles();
    private boolean cheatMode;
    private int cheatVehicle;
    private int cheatSpawnCount;
    private Mesh bridgeCube;
    private boolean bridgeBlocked;
    private final List<Jeep> cheatParked = new ArrayList<>();
    private final List<Aviation.Plane> cheatPlanes = new ArrayList<>();

    private void dropCityMissile() {
        if (!cheatMode || network != null || local == null || !city().config().city()) {
            notice = "Missiles require offline City Builder cheat mode"; return;
        }
        Vector3f target;
        if (isometric) {
            int x=(int)Math.floor(overview.focusX()), z=(int)Math.floor(overview.focusZ());
            int y=world.getLoadedChunks().keySet().stream().filter(p -> p.chunkX()==Math.floorDiv(x,16) && p.chunkZ()==Math.floorDiv(z,16)).mapToInt(p -> p.chunkY()*16+15).max().orElse(world.terrain().maxY());
            while(y>Terrain.MIN_Y && (world.sample(x,y,z)==Blocks.AIR || world.sample(x,y,z)==Blocks.WATER)) y--;
            target=new Vector3f(x+.5f,y+1,z+.5f);
        } else {
            var hit=BlockRaycaster.cast(world,player.eyePosition(),player.facingDirection(),120);
            if(hit==null) { notice="Aim at loaded city terrain"; return; }
            target=new Vector3f(hit.x()+.5f,hit.y()+1,hit.z()+.5f);
        }
        if (!world.isLoaded((int)target.x,(int)target.y,(int)target.z)
                || !world.isLoaded((int)target.x,(int)target.y+28,(int)target.z)) {
            notice="Wait for the target area to load"; return;
        }
        if(player.position().distance(target)<20) { notice="Move at least 20 blocks from the target"; return; }
        notice=missiles.launch(target)?"Missile away!": "Wait for the current missile to land";
    }

    private void missileImpact(Vector3f origin) {
        for(var b:new ArrayList<>(city().buildings())) {
            int width=StructureBlueprint.width(b.type());
            int depth=b.type()==SpecialBuildings.AIRPORT?Aviation.depth(Aviation.runways(b)):StructureBlueprint.depth(b.type());
            float x=Math.max(b.x(),Math.min(origin.x,b.x()+width));
            float z=Math.max(b.z(),Math.min(origin.z,b.z()+depth));
            if(new Vector3f(x,origin.y,z).distanceSquared(origin)<=36)
                local.city.demolishForOfflineBlast(b.id());
        }
        notice="Missile impact: city structures and terrain destroyed";
    }

    private String cheatVehicleName() {
        int roads = dev.jayms.player.CargoVehicle.values().length;
        return cheatVehicle < roads ? dev.jayms.player.CargoVehicle.values()[cheatVehicle].label
                : cheatVehicle == roads ? "Passenger jet" : "Cargo carrier";
    }

    private void spawnCheatVehicle() {
        if (player.mounted() || jeep != null && jeep.driving()) {
            notice = "Exit your vehicle before spawning";
            return;
        }
        if (cheatSpawnCount >= 64) {
            notice = "Cheat vehicle limit: 64 per session";
            return;
        }
        var pos = player.position();
        var direction = player.facingDirection();
        direction.y = 0;
        if (direction.lengthSquared() < .001f) direction.set(0, 0, -1);
        direction.normalize();
        int roads = dev.jayms.player.CargoVehicle.values().length;
        float distance = cheatVehicle < roads ? dev.jayms.player.CargoVehicle.values()[cheatVehicle].halfLength + 4 : 16;
        var at = new Vector3f(pos).add(direction.mul(distance));
        int x = (int)Math.floor(at.x), z = (int)Math.floor(at.z);
        int y = (int)Math.floor(pos.y);
        while (y > Terrain.MIN_Y && world.isLoaded(x, y - 1, z) && world.getBlock(x, y - 1, z) == Blocks.AIR) y--;
        if (!world.isLoaded(x, y - 1, z) || world.getBlock(x, y - 1, z) == Blocks.AIR) {
            notice = "Spawn needs loaded ground nearby";
            return;
        }
        at.y = y + .01f;
        // Reject occupied or unloaded space before changing the current vehicle or world.
        int width = cheatVehicle < roads ? 3 : cheatVehicle == roads ? 18 : 4;
        int depth = cheatVehicle < roads ? (int)Math.ceil(dev.jayms.player.CargoVehicle.values()[cheatVehicle].halfLength * 2 + 2) : cheatVehicle == roads ? 22 : 6;
        int height = cheatVehicle < roads ? 4 : 8;
        for (int dx = -width; dx <= width; dx++) for (int dz = -depth; dz <= depth; dz++)
            for (int dy = 0; dy < height; dy++)
                if (!world.isLoaded(x + dx, y + dy, z + dz) || world.getBlock(x + dx, y + dy, z + dz) != Blocks.AIR) {
                    notice = "Clear a larger loaded area before spawning " + cheatVehicleName();
                    return;
                }
        var vehicles = new ArrayList<>(cheatParked);
        if (jeep != null) vehicles.add(jeep);
        for (var existing : vehicles) if (Math.abs(existing.position().x - at.x) < width + existing.type().halfLength
                && Math.abs(existing.position().z - at.z) < depth + existing.type().halfLength
                && Math.abs(existing.position().y - at.y) < height) {
            notice = "Spawn area overlaps a parked vehicle";
            return;
        }
        for (var plane : cheatPlanes) if (Math.abs(plane.x() - at.x) < width + 18 && Math.abs(plane.z() - at.z) < depth + 22) {
            notice = "Spawn area overlaps a passenger jet";
            return;
        }
        if (cheatVehicle < roads) {
            var fresh = new Jeep(at, player.yaw(), dev.jayms.player.CargoVehicle.values()[cheatVehicle]);
            if (fresh.collides(world, at)) { notice = "Vehicle spawn is obstructed"; return; }
            if (jeep != null) cheatParked.add(jeep);
            jeep = fresh;
        } else if (cheatVehicle == roads) {
            cheatPlanes.add(new Aviation.Plane(-100000 - cheatPlanes.size(), at.x, at.y, at.z, player.yaw(), 0, false));
        } else {
            if (local.span().pending()) { notice = "Wait for the bridge to settle"; return; }
            var batch = Shipping.carrier(x, y, z);
            if (!local.edits.canRememberAll(batch)) { notice = "World edit limit exceeded"; return; }
            for (var edit : batch) {
                world.apply(edit);
                WorldVoxels.remember(local.edits, edit);
            }
        }
        cheatSpawnCount++;
        notice = "Spawned " + cheatVehicleName() + (cheatVehicle < roads ? "; approach cab and press " + Controls.keyName(controls.code(JEEP)) : "; static asset");
    }

    private RenderDebug renderDebug = RenderDebug.OFF;
    private long debugRefresh;
    private double frameMillis;
    private final DensityStats densityStats = new DensityStats();
    private String[] debugLines;
    private DistantTerrainRenderer.Stats terrainStats;
    private int fps = -1, fpsFrames;
    private double fpsElapsed;

    public void run() throws Exception {
        run(null);
    }

    public void run(FrameObserver observer) throws Exception {
        Main active = this;
        while (true) {
            active.runOnce(observer);
            if (active.requestedSave == null) return;
            Main next = new Main();
            next.window = active.window;
            next.offlineSave = active.requestedSave;
            next.citySaves = active.citySaves;
            next.seed = active.seed;
            next.requestedGenerator = active.requestedGenerator;
            next.gameConfig = active.local.city.frame().config();
            next.productionCatalog = active.productionCatalog;
            active = next;
        }
    }

    private void runOnce(FrameObserver observer) throws Exception {
        frameObserver = observer;
        controls = new Controls(Controls.directory().resolve("controls.properties"));
        menu = new ControlsMenu(controls);
        if (window == null) {
            GLFWErrorCallback.createPrint(System.err).set();
            if (!glfwInit()) throw new IllegalStateException("Unable to initialize GLFW");
        }
        Throwable runFailure = null;
        try {
            if (window == null) init();
            else reuseWindow();
            initScene();
            if (vehicleAudio == null) vehicleAudio = new dev.jayms.audio.VehicleAudio();
            if (frameObserver != null) frameObserver.started(this);
            loop();
        } catch (Exception | Error error) {
            runFailure = error;
            throw error;
        } finally {
            try { cleanup(requestedSave != null); }
            catch (Exception | Error error) {
                if (runFailure != null) runFailure.addSuppressed(error);
                else throw error;
            }
        }
    }

    private void init() {
        window = new Window(framebufferWidth, framebufferHeight, "Voxel One | " + GameIdentity.of(gameConfig.city()).title, false, true);
        glfwSetWindowSizeLimits(window.getHandle(), 640, gameConfig.city() ? 640 : 480, GLFW_DONT_CARE, GLFW_DONT_CARE);
        window.center();
        window.setOpenGlContext();
        window.vSync();
        GL.createCapabilities();
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_CULL_FACE);
        glCullFace(GL_BACK);
        glClearColor(.48f, .72f, .92f, 1);
        configureFramebuffer();
        window.show();
    }

    private void reuseWindow() {
        window.setOpenGlContext();
        glfwSetWindowShouldClose(window.getHandle(), false);
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_CULL_FACE);
        glCullFace(GL_BACK);
        glClearColor(.48f, .72f, .92f, 1);
        configureFramebuffer();
    }

    private void configureFramebuffer() {
        glfwSetFramebufferSizeCallback(
                window.getHandle(),
                (handle, w, h) -> {
                    framebufferWidth = w;
                    framebufferHeight = h;
                    glViewport(0, 0, w, h);
                });
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var w = stack.mallocInt(1);
            var h = stack.mallocInt(1);
            glfwGetFramebufferSize(window.getHandle(), w, h);
            framebufferWidth = w.get(0);
            framebufferHeight = h.get(0);
            glViewport(0, 0, framebufferWidth, framebufferHeight);
        }
    }

    /** Startup keeps polling and drawing while the same bounded streaming path fills spawn.
     * Respawn/teleport during play use the regular frame loop and its solid loading boundary.
     */
    private void awaitInitialTerrain(float x,float y,float z)throws Exception {
        while(!world.nearbyReady(x,z,1)) {
            if(window.shouldClose()||glfwGetKey(window.getHandle(),GLFW_KEY_ESCAPE)==GLFW_PRESS)
                throw new java.util.concurrent.CancellationException("Terrain loading cancelled");
            world.streamAsync(x,y,z,2_000_000L);
            loadingFrame("terrain");
        }
    }

    private void loadingFrame(String stage)throws Exception{
        if(framebufferWidth>0&&framebufferHeight>0){
            org.lwjgl.opengl.GL30.glBindFramebuffer(org.lwjgl.opengl.GL30.GL_FRAMEBUFFER,0);glViewport(0,0,framebufferWidth,framebufferHeight);
            glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);overlay.begin(framebufferWidth,framebufferHeight);
            overlay.text(stage.equals("lighting")?"Loading nearby lighting...":"Loading nearby terrain...",24,40,2);
            overlay.text("Escape: cancel",24,72,1.3f);overlay.end();
            if(frameObserver!=null)frameObserver.loading(this,stage);
        }
        window.swapBuffers();window.pollEvents();java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
    }
    /** Keep input/window events responsive instead of rendering an unlit world
     * while the first detached field and bounded GPU transfers finish. */
    private void awaitInitialLighting()throws Exception{
        var p=new Vector3f(player.position());
        while(!rendering.nearLightingReady(world,p.x,p.z)){
            if(window.shouldClose()||glfwGetKey(window.getHandle(),GLFW_KEY_ESCAPE)==GLFW_PRESS)
                throw new java.util.concurrent.CancellationException("Lighting loading cancelled");
            long start=System.nanoTime();world.streamAsync(p.x,p.y,p.z,500_000L);rendering.prepareFocus(world,p.x,p.z);
            rendering.update(world,p.x,p.z,Math.max(0,rendering.ownerBudgetNanos-(System.nanoTime()-start)));
            loadingFrame("lighting");
        }
        rendering.resetFocus();
    }

    private void initScene() throws Exception {
        shader = new ShaderProgram("shaders/voxel.vert", "shaders/voxel.frag");
        var loaded=GraphicsController.load(Controls.directory().resolve("graphics.properties"));
        rendering = new dev.jayms.render.RenderPipeline(loaded.profile().effective(GraphicsController.capabilities()).profile(),shader);
        graphics=new GraphicsController(window,rendering,loaded,Controls.directory().resolve("graphics.properties"),next->rendering=next);
        graphics.initialize();
        menu.rendering = new dev.jayms.ui.RenderingMenu(() -> rendering);
        menu.rendering.sharedApply(graphics::applyLegacy);
        menu.graphics=new GraphicsMenu(graphics,performance,this::togglePerformance,this::graphicsDiagnostics);
        float[] scaleX={1},scaleY={1};glfwGetWindowContentScale(window.getHandle(),scaleX,scaleY);menu.graphics.density(Math.max(scaleX[0],scaleY[0]));inventoryHud.density(Math.max(scaleX[0],scaleY[0]));
        lodHud.density(Math.max(scaleX[0],scaleY[0]));
        glfwSetWindowContentScaleCallback(window.getHandle(),(handle,x,y)->{menu.graphics.density(Math.max(x,y));inventoryHud.density(Math.max(x,y));lodHud.density(Math.max(x,y));});
        overlay = new Overlay();
        camera = new Camera();
        playerModel = new PlayerModel();
        horseModel = new HorseModel();
        planeModel = new PlaneModel();
        railwayModel = new RailwayModel();
        roadMarkingModel = new RoadMarkingModel();
        shipModel = new ShipModel();
        farmModels = new FarmModels();
        if (network == null) {
            local = new LocalGame(offlineSave, seed, requestedGenerator);
            String assetNotice = dev.jayms.assets.AssetIntake.apply(Controls.directory(), GameIdentity.of(gameConfig.city()), offlineSave, local);
            if (!assetNotice.isEmpty()) notice = assetNotice;
            seed = local.seed;
        } else {
            seed = network.seed;
            network.subscribeBridges();
        }
        int generatorVersion = network == null ? local.generatorVersion : network.generatorVersion;
        world = new World(seed, network == null ? local.models : network.models, generatorVersion);
        if (network == null) {
            var saved = CitySimulation.load(CitySaves.sidecar(offlineSave,".city"));
            if (saved != null) world.terrain().stressGrid(saved.stressGrid());
        }
        modelRenderer = new VoxelModelRenderer(world.models());
        editor = new ModelEditor();
        lightColors = new LightColorMenu(Controls.directory().resolve("light-colour.properties"));
        for (var e : network == null ? local.edits.values() : network.initialEdits) world.apply(e);
        Protocol.Pose spawn =
                network == null
                        ? new Protocol.Pose(
                                0,
                                8.5f,
                                world.terrain().column(8, 24).height() + 1.01f,
                                24.5f,
                                -90,
                                -20)
                        : network.spawn;
        player =
                new Player(
                        new Vector3f(spawn.x(), spawn.y(), spawn.z()),
                        spawn.yaw(),
                        spawn.pitch(),
                        camera);
        awaitInitialTerrain(spawn.x(),spawn.y(),spawn.z());
        if (network == null) {
            int surface = world.terrain().maxY();
            while (surface > Terrain.MIN_Y && world.sample(8, surface, 24) == 0) surface--;
            player = new Player(new Vector3f(8.5f, surface + 1.01f, 24.5f), -90, -20, camera);
        }
        if (local != null) {
            jeep = Jeep.load(jeepSave(), world, player.position(),this::awaitInitialTerrain);
            jeepModel = new JeepModel();
            awaitInitialTerrain(player.position().x,player.position().y,player.position().z);
        }
        distant = new DistantTerrainRenderer(seed, generatorVersion);
        distant.update(world, player.position().x, player.position().z);
        if (local != null)
            local.startGame(
                    gameConfig,
                    new CitySimulation.Ground() {
                        public int type(int x, int y, int z) {
                            return world.sample(x, y, z);
                        }

                        public boolean playerOccupied(int x, int y, int z, int width, int depth) {
                            var p = player.position();
                            return local.city != null
                                    && p.x + .3 > x
                                    && p.x - .3 < x + width
                                    && p.z + .3 > z
                                    && p.z - .3 < z + depth
                                    && p.y + 1.8 > y
                                    && p.y < y + 7;
                        }

                        public boolean occupied(int x, int y, int z, int width, int depth) {
                            return playerOccupied(x, y, z, width, depth)
                                    || local.city != null
                                            && CityOccupancy.overlaps(
                                                    city(), x, y, z, width, 7, depth);
                        }

                        public void apply(List<Protocol.Edit> batch) {
                            if (!local.edits.canRememberAll(batch)) throw new IllegalStateException("World edit limit exceeded");
                            for (var edit : batch) {
                                world.apply(edit);
                                WorldVoxels.remember(local.edits, edit);
                            }
                        }
                    }, productionCatalog);
        if (city().config().city()) {
            isometric = true;
            overview.cityMode();
            overview.stressGrid(city().stressGrid() != null);
            overview.focus(16, 26, player.position().y);
        }
        player.resolvePenetration(world);
        if (local != null && city().config().city()) {
            if (citySaves == null) {
                citySaves = new CitySaves(offlineSave);
                citySaves.ensureStressGrid(seed);
            }
            menu.saves = new SavesMenu(citySaves, offlineSave, new SavesMenu.Actions() {
                public void save() throws Exception { saveCurrentSimulation(); }
                public String developStressGrid() { return local.city.developStressGrid(); }
                public void load(java.nio.file.Path path) throws Exception {
                    CitySaves.validate(path, seed);
                    saveCurrentSimulation();
                    requestedSave = path;
                    glfwSetWindowShouldClose(window.getHandle(), true);
                }
                public void create(String name, boolean copy) throws Exception {
                    saveCurrentSimulation();
                    java.nio.file.Path path = citySaves.create(name, copy ? offlineSave : null, seed, requestedGenerator);
                    load(path);
                }
            });
        }
        awaitInitialLighting();
        configureInput();
        setCaptured(true);
    }

    private void saveCurrentSimulation() throws java.io.IOException {
        local.save();
        if (jeep != null) jeep.save(jeepSave());
    }

    private boolean recordInput(int code) {
        if (!controls.matches(RECORD, code) || menu.open && menu.editing()) return false;
        if (code >= GLFW_KEY_SPACE
                && code < GLFW_KEY_ESCAPE
                && (menu.open && menu.saves != null && menu.saves.open
                        || mayorDashboard.open && mayorDashboard.searchFocus
                        || editor.open
                        || lightColors.open
                        || inventoryHud.open && inventoryHud.searchFocused())) return false;
        recorder.toggle(framebufferWidth, framebufferHeight);
        return true;
    }

    private void configureInput() {
        mayorDashboard.submit = this::cityCommand;
        glfwSetKeyCallback(
                window.getHandle(),
                (handle, key, scancode, action, mods) -> {
                    if (lodInput(key, action)) return;
                    if(action==GLFW_PRESS&&key==GLFW_KEY_F9&&(!city().config().city()||!controls.matches(MAYOR_DASHBOARD,key))&&!menu.editing()&&!editor.open&&!lightColors.open&&!mayorDashboard.open){togglePerformance();return;}
                    if (action == GLFW_PRESS && recordInput(key)) return;
                    if (engineEditor.open) {
                        if (action == GLFW_PRESS) {
                            if (controls.matches(ENGINE_EDITOR, key)) engineCommand(EngineEditor.Command.PLAY);
                            else engineCommand(engineEditor.key(key));
                        }
                        return;
                    }
                    if (buildingInfo.open) {
                        buildingInfo.key(key, action);
                        if (!buildingInfo.open) setCaptured(true);
                        return;
                    }
                    if (mayorDashboard.open) {
                        if (action == GLFW_PRESS
                                && (key == GLFW_KEY_ESCAPE
                                        || controls.matches(MAYOR_DASHBOARD, key)
                                                && (!mayorDashboard.searchFocus
                                                        || key >= GLFW_KEY_F1
                                                                && key <= GLFW_KEY_F25))) {
                            mayorDashboard.close();
                            setCaptured(true);
                        } else mayorDashboard.key(key, action);
                        return;
                    }
                    if (lightColors.open) {
                        if (action == GLFW_PRESS && controls.matches(LIGHT_COLOR, key))
                            lightColors.open = false;
                        else lightColors.key(key, action, mods);
                        if (!lightColors.open) setCaptured(true);
                        return;
                    }
                    if (editor.open) {
                        if (action == GLFW_PRESS && controls.matches(ENGINE_EDITOR, key)) {
                            openEngineWorkspace();
                            return;
                        }
                        if (action == GLFW_PRESS && controls.matches(MODEL_EDITOR, key))
                            editor.closeEditor();
                        else editor.key(key, action, mods);
                        if (!editor.open) setCaptured(true);
                        return;
                    }
                    if (menu.open) {
                        menu.key(key, action);
                        if (!menu.open) setCaptured(true);
                        return;
                    }
                    if(inventoryHud.open && (action==GLFW_PRESS||action==GLFW_REPEAT)) {
                        if(!inventoryHud.searchFocused() && controls.matches(INVENTORY,key)) inventoryHud.close();
                        else inventoryHud.key(key,inventory(),this::swapInventory,this::craft);
                        if(!inventoryHud.open) setCaptured(!isometric);
                        return;
                    }
                    if (action == GLFW_PRESS) {
                        if (isometric
                                && city().config().city()
                                && !engineEditor.open
                                && !menu.open
                                && !inventoryHud.open
                                && cityTools.key(key, this::cityCommand)) return;
                        input(key);
                    }
                });
        glfwSetCursorPosCallback(
                window.getHandle(),
                (handle, x, y) -> {
                    if (engineEditor.open) {
                        mouseX = x;
                        mouseY = y;
                        firstMouse = true;
                        return;
                    }
                    if (editor.open) {
                        int[] size = window.getSize();
                        editor.drag(
                                (float) x * framebufferWidth / size[0],
                                (float) y * framebufferHeight / size[1],
                                framebufferWidth,
                                framebufferHeight);
                    }
                    if (orbitDrag.active()) {
                        if (canOrbit()) orbitDrag.move(x, controls.sensitivity, overview);
                        else setCaptured(false);
                    }
                    if (captured && !firstMouse && jeep != null && jeep.driving())
                        jeep.mouse(world, (float)(x-mouseX)*controls.sensitivity);
                    if (captured && !firstMouse)
                        player.look(
                                (float) (x - mouseX) * controls.sensitivity,
                                (float) (mouseY - y) * controls.sensitivity);
                    mouseX = x;
                    mouseY = y;
                    firstMouse = !captured;
                });
        glfwSetMouseButtonCallback(
                window.getHandle(),
                (handle, button, action, mods) -> {
                    if(!captured) {
                        double[] cx={0},cy={0}; glfwGetCursorPos(handle,cx,cy);
                        mouseX=cx[0]; mouseY=cy[0];
                    }
                    if (lodInput(-button-1, action)) return;
                    if (button == GLFW_MOUSE_BUTTON_RIGHT
                            && action == GLFW_RELEASE
                            && orbitDrag.active()) {
                        setCaptured(false);
                        return;
                    }
                    if (action == GLFW_PRESS && recordInput(-button - 1)) return;
                    if (engineEditor.open) {
                        if (action == GLFW_PRESS && button == GLFW_MOUSE_BUTTON_LEFT) {
                            int[] size = window.getSize();
                            engineCommand(engineEditor.click((float) mouseX * framebufferWidth / size[0],
                                    (float) mouseY * framebufferHeight / size[1], framebufferWidth));
                        }
                        return;
                    }
                    if (button == GLFW_MOUSE_BUTTON_RIGHT && action == GLFW_PRESS && canOrbit()) {
                        orbitDrag.begin();
                        glfwSetInputMode(handle, GLFW_CURSOR, GLFW_CURSOR_DISABLED);
                        return;
                    }
                    if (buildingInfo.open) {
                        if (action == GLFW_PRESS && button == GLFW_MOUSE_BUTTON_LEFT) {
                            int[] size = window.getSize();
                            buildingInfo.click(
                                    (float) mouseX * framebufferWidth / size[0],
                                    (float) mouseY * framebufferHeight / size[1],
                                    framebufferWidth,
                                    framebufferHeight,
                                    city(),
                                    this::cityCommand);
                            if (!buildingInfo.open) setCaptured(true);
                        }
                        return;
                    }
                    if (mayorDashboard.open) {
                        if (action == GLFW_PRESS) {
                            if (button != GLFW_MOUSE_BUTTON_LEFT
                                    && controls.matches(MAYOR_DASHBOARD, -button - 1)) {
                                mayorDashboard.close();
                                setCaptured(true);
                                return;
                            }
                            if (button == GLFW_MOUSE_BUTTON_LEFT) {
                                mayorDashboard.click(
                                        (float)(mouseX/dashboardScale),
                                        (float)(mouseY/dashboardScale),
                                        dashboardWidth(),dashboardHeight(),city(),this::inspectCitizen);
                                if (!mayorDashboard.open) setCaptured(true);
                            }
                        }
                        return;
                    }
                    if (editor.open) {
                        if (action == GLFW_PRESS && controls.matches(ENGINE_EDITOR, -button - 1)) {
                            openEngineWorkspace();
                            return;
                        }
                        if (action == GLFW_PRESS && controls.matches(MODEL_EDITOR, -button - 1)) {
                            editor.closeEditor();
                            setCaptured(true);
                            return;
                        }
                        if (action == GLFW_RELEASE) editor.release();
                        else if (action == GLFW_PRESS) {
                            int[] size = window.getSize();
                            editor.click(
                                    button,
                                    (float) mouseX * framebufferWidth / size[0],
                                    (float) mouseY * framebufferHeight / size[1],
                                    framebufferWidth,
                                    framebufferHeight,
                                    this::createModel);
                        }
                        return;
                    }
                    if (lightColors.open) {
                        if (action == GLFW_PRESS && button == GLFW_MOUSE_BUTTON_LEFT) {
                            int[] size = window.getSize();
                            lightColors.click(
                                    (float) mouseX * framebufferWidth / size[0],
                                    (float) mouseY * framebufferHeight / size[1],
                                    framebufferWidth,
                                    framebufferHeight);
                            if (!lightColors.open) setCaptured(true);
                        }
                        return;
                    }
                    if (action != GLFW_PRESS) return;
                    if (inventoryHud.open) {
                        int[] size = window.getSize();
                        if (button == GLFW_MOUSE_BUTTON_LEFT)
                            inventoryHud.clickBatch(
                                    (float) mouseX * framebufferWidth / size[0],
                                    (float) mouseY * framebufferHeight / size[1],
                                    framebufferWidth,
                                    framebufferHeight,
                                    inventory(),
                                    (a, b) -> {
                                        if (network == null) local.inventory.swap(a, b);
                                        else network.swap(a, b);
                                    },
                                    this::craft);
                        return;
                    }
                    if (menu.open) {
                        int[] size = window.getSize();
                        menu.click(
                                button,
                                (float) mouseX * framebufferWidth / size[0],
                                (float) mouseY * framebufferHeight / size[1],
                                framebufferWidth,
                                framebufferHeight,
                                () -> glfwSetWindowShouldClose(handle, true));
                        if (!menu.open) setCaptured(true);
                        return;
                    }
                    if (isometric && city().config().city() && button == GLFW_MOUSE_BUTTON_LEFT) {
                        int[] size = window.getSize();
                        cityTools.click(
                                (float) mouseX * framebufferWidth / size[0],
                                (float) mouseY * framebufferHeight / size[1],
                                framebufferWidth,
                                framebufferHeight,
                                projection,
                                view,
                                city(),
                                this::cityCommand);
                        if (cityTools.tool == -1
                                && (cityTools.selectedBuilding != 0
                                        || cityTools.selectedPlot != 0)) {
                            buildingInfo.show(cityTools.selectedBuilding, cityTools.selectedPlot);
                            setCaptured(false);
                        }
                        if (cityTools.stressFocus >= 0) {
                            int plot = cityTools.stressFocus; cityTools.stressFocus=-1;
                            float x=StressGrid.MIN_X+StressGrid.ROAD+(plot%1000)*StressGrid.STRIDE+8,
                                  z=StressGrid.MIN_Z+StressGrid.ROAD+(plot/1000)*StressGrid.STRIDE+8;
                            player.position().set(x,city().stressGrid().grade()+1,z);
                            overview.focus(x,z,city().stressGrid().grade()+1);
                        }
                        if (cityTools.dashboardRequested) {
                            cityTools.dashboardRequested = false;
                            openMayorDashboard();
                        }
                        return;
                    }
                    if (!isometric
                            && city().config().city()
                            && button == GLFW_MOUSE_BUTTON_LEFT
                            && (mods & GLFW_MOD_ALT) != 0) {
                        if (cityTools.selectRay(
                                player.eyePosition(), player.facingDirection(), 12, city())) {
                            buildingInfo.show(cityTools.selectedBuilding, cityTools.selectedPlot);
                            setCaptured(false);
                        }
                        return;
                    }
                    input(-button - 1);
                });
        glfwSetCharCallback(
                window.getHandle(),
                (handle, character) -> {
                    if (lodHud.open()) return;
                    if (menu.open && menu.saves != null && menu.saves.open) menu.saves.character(character);
                    else if (mayorDashboard.open) mayorDashboard.character(character);
                    else if (editor.open) editor.character(character);
                    else if (lightColors.open) lightColors.character(character);
                    else if (inventoryHud.open) inventoryHud.character(character);
                });
        glfwSetScrollCallback(
                window.getHandle(),
                (handle, x, y) -> {
                    if (lodHud.open()) {
                        lodHud.scroll(y);
                        return;
                    }
                    if (engineEditor.open) return;
                    if (buildingInfo.open) {
                        buildingInfo.scroll(y);
                        return;
                    }
                    if (mayorDashboard.open) {
                        mayorDashboard.scroll(y);
                        return;
                    }
                    if (editor.open) {
                        int[] size = window.getSize();
                        editor.scroll(
                                (float) mouseX * framebufferWidth / size[0],
                                (float) mouseY * framebufferHeight / size[1],
                                y,
                                framebufferWidth,
                                framebufferHeight);
                    } else if (lightColors.open) return;
                    else if (menu.open) menu.scroll(y);
                    else if (isometric && !inventoryHud.open) overview.zoom(y);
                    else if (captured || inventoryHud.open) inventoryHud.scroll(y);
                });
        glfwSetWindowFocusCallback(
                window.getHandle(),
                (handle, focused) -> {
                    if (!focused) {
                        lodHud.close();
                        setCaptured(false);
                        inventoryHud.close();
                        if (engineEditor.open || editor.open
                                || lightColors.open
                                || mayorDashboard.open
                                || buildingInfo.open) return;
                        menu.open = true;
                        setCaptured(false);
                    }
                });
    }

    private Inventory inventory() {
        return network == null ? local.inventory : network.inventory;
    }

    private Map<Integer, ItemDrop> drops() {
        return network == null ? local.drops : network.drops;
    }

    private void createModel(ModelDefinition model) {
        try {
            if (network == null) {
                editor.message = local.createModel(model);
                local.save();
            } else if (network.createModel(model)) editor.message = "Creating model item...";
            else editor.message = "Disconnected: reconnect to create model items.";
        } catch (java.io.IOException e) {
            editor.message = e.getMessage();
        }
    }

    private void openMayorDashboard() {
        if (!city().config().city()) {
            notice = "Join Voxel City One to open the mayor dashboard.";
            return;
        }
        inventoryHud.close();
        mayorDashboard.show();
        setCaptured(false);
    }

    private void inspectCitizen(int id) {
        var citizen = city().visibleCitizens().stream().filter(c -> c.id() == id).findFirst().orElse(null);
        if (citizen == null) return;
        mayorDashboard.close();
        cityTools.key(GLFW_KEY_ESCAPE, this::cityCommand);
        cityTools.selectedCitizen = id;
        cityTools.selectedBuilding = cityTools.selectedPlot = 0;
        isometric = true;
        overview.focus(citizen.x(), citizen.z(), citizen.y());
        setCaptured(false);
    }

    private void swapInventory(int a,int b) {
        if(network==null) local.inventory.swap(a,b); else network.swap(a,b);
    }
    private void craft(int id,int quantity) {
        if(network==null) { notice=local.craft(id,quantity,player.pose(0)); inventoryHud.feedback(notice); }
        else { network.craft(id,quantity,player.pose(network.id)); inventoryHud.pending(network.craftPending()); }
    }
    private java.util.function.Predicate<Protocol.Edit> bridgeOccupancy() {
        var frame = city();
        return e -> player.overlaps(e.x(), e.y(), e.z()) || CityOccupancy.overlaps(frame, e) || vehicleOccupied(e);
    }

    private boolean vehicleOccupied(Protocol.Edit e) {
        if (jeep != null && nearVehicle(e, jeep)) return true;
        for (var parked : cheatParked) if (nearVehicle(e, parked)) return true;
        for (var plane : cheatPlanes)
            if (Math.abs(plane.x() - e.x()) < 24 && Math.abs(plane.z() - e.z()) < 24
                    && Math.abs(plane.y() - e.y()) < 10) return true;
        return false;
    }

    private static boolean nearVehicle(Protocol.Edit e, Jeep vehicle) {
        float radius = vehicle.type().halfLength + 2;
        return Math.abs(vehicle.position().x - e.x()) < radius && Math.abs(vehicle.position().z - e.z()) < radius
                && Math.abs(vehicle.position().y - e.y()) < 5;
    }

    private void renderBridge() {
        var remote = network == null ? null : network.displayedBridge(System.nanoTime());
        if (remote == null && (local == null || !local.span().pending() || bridgeBlocked)) return;
        var deck = remote == null ? local.span() : remote.deck();
        float dy = remote == null ? local.bridgeDisplacement() : remote.displacement();
        if (bridgeCube == null) {
            var chunk = new Chunk();
            chunk.setBlock(0, 0, 0, Blocks.STONE);
            chunk.generateMesh();
            bridgeCube = chunk.getMesh();
        }
        shader.setInt("uVertexColor", 0);
        shader.setInt("uInstanced", 0);
        shader.setInt("uLightingEnabled", 0);
        for (var e : deck.sources()) {
            var color = Blocks.color(e.type());
            shader.setVector3("uColor", color[0], color[1], color[2]);
            shader.setMatrix4("uModel", new Matrix4f().translation(e.x(), e.y() + dy, e.z()));
            bridgeCube.render();
        }
    }

    private void input(int code) {
        if(inventoryHud.open) {
            if(code==GLFW_KEY_ESCAPE||controls.matches(INVENTORY,code)) { inventoryHud.close(); setCaptured(!isometric); }
            return;
        }
        if (controls.matches(BRIDGE_LOAD, code)) {
            if (city().config().city() || !captured || isometric
                    || player.mounted() || jeep != null && jeep.driving() || renderOnlyReplay) {
                notice = "Load bridges on foot in Sandbox";
                return;
            }
            if (network != null) {
                var hit = BlockRaycaster.cast(world, player.eyePosition(), player.facingDirection(), 6);
                if (hit == null) notice = "Aim at a timber bridge within six blocks";
                else if (!network.loadBridge(player.pose(network.id),hit.x(),hit.y(),hit.z())) notice = network.notice();
                return;
            }
            try {
                local.loadBridge(world, local.span().lastId() + 1, player.eyePosition(), player.facingDirection(),
                        bridgeOccupancy());
                notice = "Timber bridge overloaded";
            } catch (java.io.IOException denied) {
                notice = denied.getMessage();
            }
            return;
        }
        if (controls.matches(RENDER_DEBUG, code)) {
            renderDebug = renderDebug.next();
            debugLines = null;
            return;
        }
        if(controls.matches(DROP_ITEM,code)&&captured) {
            if(network==null) notice=local.drop(inventoryHud.selected,player.pose(0));
            else network.drop(inventoryHud.selected,player.pose(network.id));
            return;
        }

        if (controls.matches(ENGINE_EDITOR, code)) {
            openEngineWorkspace();
            return;
        }
        if (controls.matches(CHEATS, code)) {
            if (network != null || local == null) { notice = "Cheat mode is available offline only"; return; }
            if (player.mounted() || jeep != null && jeep.driving()) { notice = "Exit your vehicle before changing cheat mode"; return; }
            cheatMode = !cheatMode;
            if (player.flying() != cheatMode) player.toggleFlight();
            notice = cheatMode ? "Cheat mode enabled: flight on" : "Cheat mode disabled: flight off";
            return;
        }
        if (controls.matches(CHEAT_MISSILE, code)) { dropCityMissile(); return; }
        if (controls.matches(CHEAT_SELECT, code) || controls.matches(CHEAT_SPAWN, code) || controls.matches(CHEAT_MONEY, code)) {
            if (!cheatMode || network != null || local == null) { notice = "Enter offline cheat mode first"; return; }
            if (controls.matches(CHEAT_SELECT, code)) {
                cheatVehicle = (cheatVehicle + 1) % (dev.jayms.player.CargoVehicle.values().length + 2);
                notice = "Selected " + cheatVehicleName();
            } else if (controls.matches(CHEAT_SPAWN, code)) spawnCheatVehicle();
            else if (!city().config().city()) notice = "City budget is available in Voxel City One";
            else if (local.city.economy.budget > 990000000) notice = "Cheat budget limit reached";
            else { local.city.economy.budget += 10000; notice = "Added $10,000 to city budget"; }
            return;
        }

        if (controls.matches(JEEP, code) && captured && jeep != null) {
            if (glfwGetKey(window.getHandle(), GLFW_KEY_LEFT_SHIFT)==GLFW_PRESS || glfwGetKey(window.getHandle(), GLFW_KEY_RIGHT_SHIFT)==GLFW_PRESS) {
                notice=jeep.cycleBody(world,player) ? "Vehicle: "+jeep.type().label : "Stop, exit, and leave clear space around the vehicle to change body";
                return;
            }
            if (!jeep.driving()) {
                Jeep nearest = jeep;
                for (var parked : cheatParked) if (player.position().distance(parked.seat()) < player.position().distance(nearest.seat())) nearest = parked;
                if (nearest != jeep) { cheatParked.remove(nearest); cheatParked.add(jeep); jeep = nearest; }
            }
            boolean ok = jeep.driving() ? jeep.exit(world, player) : jeep.enter(player);
            notice = ok ? (jeep.driving() ? "Driving "+jeep.type().label+": WASD + mouse, Ctrl boost, vehicle key exits when stopped" : "Left "+jeep.type().label)
                    : "Move within 4 blocks of the cab to enter; stop and leave room beside the vehicle to exit";
            return;
        }
        if (controls.matches(MAYOR_DASHBOARD, code)) {
            openMayorDashboard();
            return;
        }

        if (controls.matches(DISMOUNT, code) && riding() != null) {
            cityCommand(new CityCommand(CityCommand.RIDE, 0, List.of()));
            return;
        }
        if (controls.matches(LIGHT_COLOR, code)) {
            inventoryHud.close();
            lightColors.show();
            setCaptured(false);
            return;
        }
        if (controls.matches(MODEL_EDITOR, code)) {
            inventoryHud.close();
            BlockHit hit =
                    BlockRaycaster.cast(world, player.eyePosition(), player.facingDirection(), 6);
            if (hit != null) {
                var model = world.models().get(world.getBlock(hit.x(), hit.y(), hit.z()));
                if (model != null) editor.load(model.definition());
            }
            editor.open = true;
            setCaptured(false);
            return;
        }
        if (inventoryHud.open) {
            if (code == GLFW_KEY_ESCAPE || controls.matches(INVENTORY, code)) {
                inventoryHud.close();
                setCaptured(true);
            }
            return;
        }
        if (controls.matches(ISOMETRIC, code)) {
            isometric = !isometric;
            if (isometric) {
                if (city().config().city())
                    overview.focus(player.position().x, player.position().z, player.position().y);
                else overview.fit();
            }
            setCaptured(!isometric);
            return;
        }
        if (isometric) {
            if (controls.matches(ROTATE_LEFT, code)) {
                overview.rotate(-1);
                return;
            }
            if (controls.matches(ROTATE_RIGHT, code)) {
                overview.rotate(1);
                return;
            }
            if (controls.matches(ZOOM_IN, code)) {
                overview.zoom(1);
                return;
            }
            if (controls.matches(ZOOM_OUT, code)) {
                overview.zoom(-1);
                return;
            }
            if (controls.matches(FIT_VIEW, code)) {
                overview.fit();
                return;
            }
            if (controls.matches(VIEW, code)) {
                isometric = false;
                player.toggleView();
                setCaptured(true);
                return;
            }
        }
        if (controls.matches(INVENTORY, code)) {
            inventoryHud.toggle();
            setCaptured(false);
            return;
        }
        for (int i = 0; i < 9; i++)
            if (controls.matches(Controls.Action.values()[SLOT_1.ordinal() + i], code)) {
                inventoryHud.selected = i;
                return;
            }
        if (code == GLFW_KEY_ESCAPE || controls.matches(MENU, code)) {
            menu.toggle();
            setCaptured(!menu.open);
        } else if (controls.matches(CURSOR, code)) setCaptured(!captured);
        else if (captured) {
            if (jeep != null && jeep.driving() && (controls.matches(FLY, code)
                    || controls.matches(BREAK, code) || controls.matches(PLACE, code))) return;
            if (controls.matches(FLY, code)) player.toggleFlight();
            else if (controls.matches(VIEW, code)) player.toggleView();
            else if (controls.matches(BREAK, code)) interact(false);
            else if (controls.matches(PLACE, code)) interact(true);
        }
    }

    private void openEngineWorkspace() {
        if (editor.open) editor.closeEditor();
        inventoryHud.close();
        engineEditor.open = true;
        setCaptured(false);
    }

    private void engineCommand(EngineEditor.Command command) {
        if (command == EngineEditor.Command.NONE) return;
        engineEditor.open = false;
        if (command == EngineEditor.Command.MODEL) editor.open = true;
        setCaptured(command == EngineEditor.Command.PLAY);
    }

    private boolean lodInput(int code, int action) {
        if (!lodHud.open()) {
            if (action != GLFW_PRESS || !controls.matches(LOD_HUD, code)
                    || !freeView() || graphics.transaction.pending()) return false;
            capturedBeforeLod = captured;
            lodHud.open(graphics.transaction.requested());
            setCaptured(false);
            return true;
        }
        if (action == GLFW_RELEASE) return true;
        LodHud.Command command;
        if (code == -GLFW_MOUSE_BUTTON_LEFT-1) {
            int[] size = window.getSize();
            if (size[0] <= 0 || size[1] <= 0) return true;
            command = lodHud.click((float)mouseX*framebufferWidth/size[0],
                    (float)mouseY*framebufferHeight/size[1],framebufferWidth,framebufferHeight);
        } else if (action == GLFW_PRESS && controls.matches(LOD_HUD,code)) {
            command = LodHud.Command.CANCEL;
        } else command = lodHud.key(code,action);
        if (command == LodHud.Command.UNHANDLED) recordInput(code);
        if (command == LodHud.Command.CANCEL) lodHud.close();
        if (command == LodHud.Command.SAVE) lodHud.save(graphics.transaction);
        if (!lodHud.open()) setCaptured(capturedBeforeLod);
        return true;
    }

    private boolean canOrbit() {
        return isometric && freeView();
    }

    private boolean freeView() {
        return !lodHud.open()
                && !engineEditor.open
                && !menu.open
                && !inventoryHud.open
                && !editor.open
                && !lightColors.open
                && !mayorDashboard.open
                && !buildingInfo.open;
    }

    private void setCaptured(boolean value) {
        orbitDrag.end();
        value =
                value
                        && !isometric
                        && !lodHud.open()
                        && !engineEditor.open
                        && (editor == null || !editor.open)
                        && (lightColors == null || !lightColors.open)
                        && !mayorDashboard.open
                        && !buildingInfo.open;
        captured = value;
        firstMouse = true;
        glfwSetInputMode(
                window.getHandle(), GLFW_CURSOR, value ? GLFW_CURSOR_DISABLED : GLFW_CURSOR_NORMAL);
    }

    private void loop() throws Exception {
        densityStats.reset();
        double previous = glfwGetTime();
        while (!window.shouldClose()) {
            long frameStart=System.nanoTime();
            graphics.tick();
            Mesh.beginFrame();
            detailedMeshes.beginFrame();
            if (frameObserver != null) frameObserver.beforeFrame(this);
            double now = glfwGetTime();
            double frameElapsed = now - previous;
            float dt = (float) frameElapsed;
            frameMillis = frameElapsed * 1000;
            fpsElapsed += frameElapsed;
            if (fpsElapsed >= .5) {
                fps = (int) Math.round(fpsFrames / fpsElapsed);
                fpsFrames = 0;
                fpsElapsed = 0;
            }
            previous = now;
            // World changes are applied before physics, including collision recovery for late
            // edits.
            if (network != null) {
                network.poll(world::clearChunk,world::apply);
                predicted.entrySet().removeIf(e -> !network.pending(e.getValue()));
                if (!network.connected()) {
                    for (var e : predicted.values()) world.apply(e);
                    predicted.clear();
                }
                if (!network.notice().isEmpty()) notice = network.notice();
                if (network.modelResults != modelResults) {
                    modelResults = network.modelResults;
                    editor.message = network.modelMessage;
                }
            }
            if (network != null && network.respawn != null) {
                var p = network.respawn;
                // The normal streaming pass below uses the new spawn position.
                player = new Player(new Vector3f(p.x(), p.y(), p.z()), p.yaw(), p.pitch(), camera);
                network.respawn = null;
                notice = "You respawned. Your inventory was kept.";
            }
            if (local != null && !renderOnlyReplay && !engineEditor.open && !(menu.open && menu.saves != null && menu.saves.open)) local.city.advance(Math.min(dt, .25));
            if (local != null && !menu.open && !engineEditor.open) missiles.update(world,dt,this::missileImpact,edit -> {
                if (!local.edits.canRemember(edit)) { notice = "World edit limit exceeded"; return; }
                world.apply(edit);
                WorldVoxels.remember(local.edits,edit);
            });
            var horse = riding();
            if (network != null && network.strictMovement) {
                var correction = network.takeCorrection();
                if (correction != null) player.correct(correction.pose(), correction.mount() != 0);
            } else player.mount(
                    horse != null,
                    horse == null ? null : new Vector3f(horse.x(), horse.y(), horse.z()));
            if (canOrbit() && city().config().city()) {
                float speed = Math.min(dt, .1f) * 50 / Math.max(.25f, overview.zoom() / 64);
                float
                        f =
                                (controls.down(window.getHandle(), FORWARD) ? 1 : 0)
                                        - (controls.down(window.getHandle(), BACKWARD) ? 1 : 0),
                        r =
                                (controls.down(window.getHandle(), RIGHT) ? 1 : 0)
                                        - (controls.down(window.getHandle(), LEFT) ? 1 : 0);
                if (f != 0 || r != 0) overview.panRelative(r * speed, f * speed);
            }
            var location = player.position();
            float streamX = location.x, streamY = location.y, streamZ = location.z;
            if (isometric && city().config().city() && overview.focused()) {
                streamX = overview.focusX();
                streamY = overview.focusY();
                streamZ = overview.focusZ();
            }
            if (local != null && !renderOnlyReplay && !mayorDashboard.open)
                local.city.population.focusNear(streamX, streamZ);
            long streamingStart=System.nanoTime();
            world.streamAsync(streamX, streamY, streamZ, 500_000L);
            streamNanos=System.nanoTime()-streamingStart;
            float forward =
                    captured
                            ? (controls.down(window.getHandle(), FORWARD) ? 1 : 0)
                                    - (controls.down(window.getHandle(), BACKWARD) ? 1 : 0)
                            : 0;
            float right =
                    captured
                            ? (controls.down(window.getHandle(), RIGHT) ? 1 : 0)
                                    - (controls.down(window.getHandle(), LEFT) ? 1 : 0)
                            : 0;
            if (jeep != null && player.position().distance(jeep.position()) < 64) {
                jeep.step(world, dt, forward, right, captured && (glfwGetKey(window.getHandle(), GLFW_KEY_LEFT_CONTROL) == GLFW_PRESS
                        || glfwGetKey(window.getHandle(), GLFW_KEY_RIGHT_CONTROL) == GLFW_PRESS));
            }
            if (jeep != null && jeep.driving()) player.driveSeat(jeep.seat(), jeep.yaw());
            else player.step(
                    world,
                    dt,
                    forward,
                    right,
                    captured && controls.down(window.getHandle(), JUMP),
                    captured && controls.down(window.getHandle(), SPRINT),
                    captured && controls.down(window.getHandle(), DESCEND));
            if (local != null) {
                if (local.tick(
                        player.pose(0),
                        player.grounded(),
                        dt,
                        e -> world.sample(e.x(), e.y(), e.z()))) {
                    if (jeep != null) jeep.releaseDriver();
                    float y = world.terrain().column(8, 24).height() + 1.01f;
                    // The next frame prioritizes spawn; unloaded collision cells stay solid.
                    player = new Player(new Vector3f(8.5f, y, 24.5f), -90, -20, camera);
                    notice = "You respawned. Your inventory was kept.";
                }
                if (local.span().pending() && !renderOnlyReplay && !menu.open && !engineEditor.open) {
                    var state = local.tickBridge(world, dt, bridgeOccupancy());
                    if (state == LocalGame.BridgeState.SETTLED) notice = "Bridge debris settled";
                    if (state == LocalGame.BridgeState.BLOCKED && !bridgeBlocked)
                        notice = "Bridge waiting for clear, loaded landing";
                    bridgeBlocked = state == LocalGame.BridgeState.BLOCKED;
                }
                if (now >= nextSave) {
                    local.save();
                    if (jeep != null) jeep.save(jeepSave());
                    nextSave = now + 60;
                }
            }
            if (local != null) local.city.riderMoved(riderId(), player.pose(0));
            inventoryHud.prepareIcons(world.models());
            player.heldItem(inventory().type(inventoryHud.selected));
            player.heldColor(lightColors.color());
            player.updateCamera(world);
            if (network != null && now >= nextNetworkUpdate) {
                network.move(player.pose(network.id));
                nextNetworkUpdate = now + .05;
            }
            glfwSetWindowTitle(
                    window.getHandle(),
                    "Voxel One | " + GameIdentity.of(city().config().city()).title + " | "
                            + (network == null ? "Offline" : network.status())
                            + " | "
                            + (isometric
                                    ? "Isometric"
                                    : jeep != null && jeep.driving() ? "Driving "+jeep.type().label+" | " + player.cameraView()
                                    : player.mounted()
                                            ? "Riding horse | " + player.cameraView()
                                            : player.flying()
                                                    ? "Flying | " + player.cameraView()
                                                    : "Walking | " + player.cameraView())
                            + " | "
                            + (buildingInfo.open
                                    ? "Building information"
                                    : mayorDashboard.open
                                            ? "Mayor dashboard"
                                            : editor.open
                                                    ? "Model editor"
                                                    : menu.open
                                                            ? "Controls menu"
                                                            : inventoryHud.open
                                                                    ? "Inventory"
                                                                    : "Esc controls"));
            if (editor.open) glClearColor(.025f, .045f, .075f, 1);
            else glClearColor(.48f, .72f, .92f, 1);
            glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            Vector3f audioListener = new Vector3f(player.position());
            if (isometric && overview.focused()) audioListener.set(overview.focusX(), overview.focusY(), overview.focusZ());
            vehicleAudio.update(jeep, city(), audioListener, engineEditor.open || menu.open || editor.open
                    || framebufferWidth == 0 || framebufferHeight == 0, world.terrain().maxY());
            if (framebufferWidth > 0 && framebufferHeight > 0) {
                renderCity = network == null ? local.city.frame() : network.city;
                updateNanos=System.nanoTime()-frameStart-streamNanos;
                try {long stage=System.nanoTime();render();renderNanos=System.nanoTime()-stage;stage=System.nanoTime();renderOverlay();overlayNanos=System.nanoTime()-stage;}
                finally { renderCity = null; }
                if (frameObserver != null) frameObserver.afterFrame(this);
                long videoStart=System.nanoTime();recorder.capture(framebufferWidth, framebufferHeight);videoNanos=System.nanoTime()-videoStart;
                fpsFrames++;
            }
            window.swapBuffers();
            int cap=graphics.transaction.effective().integer(GraphicsProfile.Key.FRAME_CAP);
            if(cap>0){long wait=1_000_000_000L/cap-(System.nanoTime()-frameStart);if(wait>0)java.util.concurrent.locks.LockSupport.parkNanos(wait);}
            window.pollEvents();
            double millis=(System.nanoTime()-frameStart)/1e6;menu.graphics.frame((float)millis);
            densityStats.record(millis / 1000, detailedMeshes.uploadBytes);
            if(performance.active())recordPerformance(millis);
        }
    }

    private void render() {
        if (mayorDashboard.open) return;
        if (editor.open) {
            editor.renderPreview(shader, framebufferWidth, framebufferHeight);
            return;
        }
        var location = player.position();
        if (isometric && city().config().city() && overview.focused())
            location.set(overview.focusX(), location.y, overview.focusZ());
        rendering.startFrame();
        var lod = lodHud.open() ? lodHud.profile() : graphics.transaction.effective();
        distant.settings(lod);
        rendering.settings.terrain(lod);
        distant.update(world, location.x, location.z);
        if (isometric)
            projection.set(
                    overview.projection(distant.bounds(), framebufferWidth, framebufferHeight, world.terrain().maxY()));
        else
            projection
                    .identity()
                    .perspective(
                            (float) Math.toRadians(70),
                            (float) framebufferWidth / framebufferHeight,
                            .1f,
                            DistantTerrainPlan.RADIUS * 2);
        distant.screen(projection,framebufferHeight,isometric,(isometric ? overview.camera() : camera).position().y);
        view.set((isometric ? overview.camera() : camera).createViewMatrix());
        frustum.set(new Matrix4f(projection).mul(view));
        shader.bind();
        shader.setMatrix4("uProjection", projection);
        shader.setMatrix4("uView", view);

        shader.setInt("uVertexColor", 1);
        shader.setInt("uInstanced", 0);
        shader.setInt("uDistantTerrain", 0);
        shader.setInt("uFog", 1);
        shader.setVector3(
                "uCameraPosition", camera.position().x, camera.position().y, camera.position().z);
        // Build complete nearby columns first, including their offscreen chunks, before replacing
        // the background approximation. Air chunks consume neither GPU buffers nor mesh budget.
        int detailBlocks=lod.integer(GraphicsProfile.Key.DETAIL);
        int passBlocks=Math.max(detailBlocks,Math.max(rendering.settings.shadows?rendering.settings.shadowDistance:0,rendering.settings.reflections?112:0));
        rendering.prepareFocus(world,location.x,location.z);
        detailedMeshes.update(world,location.x,location.z,frustum,detailBlocks,passBlocks,Math.max(0,1_000_000L-streamNanos),2*1024*1024);
        rendering.time(
                city().config(),
                city().elapsed()
                        + (network == null
                                ? 0
                                : Math.min(1, (System.nanoTime() - network.cityReceived) / 1e9)));
        long ownerAllowance=rendering.ownerBudgetNanos;
        rendering.update(world, location.x, location.z,Math.max(0,ownerAllowance-streamNanos-detailedMeshes.totalNanos-rendering.focusNanos));
        rendering.renderShadows(world, modelRenderer, location, distant);
        rendering.beginWorld(
                framebufferWidth,
                framebufferHeight,
                projection,
                view,
                (isometric ? overview.camera() : camera).position(),
                isometric,
                shader);
        var detailed=distant.detailMask(world,location.x,location.z,detailBlocks);
        distant.debug(lodHud.open() ? (lodHud.colours() ? RenderDebug.LOD : RenderDebug.OFF)
                : debugVisible() ? renderDebug : RenderDebug.OFF);
        var density = AlpineScenery.Density.valueOf(lod.get(GraphicsProfile.Key.SCENERY));
        rendering.stableWorldTerrain(distant, world, detailed, frustum, shader,
                c -> scenery.submit(c,location.x,location.z,density));
        rendering.completeSky(shader);
        rendering.beginModels();
        scenery.render(shader);
        modelRenderer.render(world, frustum, shader);
        if (jeep != null) jeepModel.render(jeep, shader);
        for (var parked : cheatParked) jeepModel.render(parked, shader);
        for (var plane : cheatPlanes) planeModel.render(plane, shader);
        for (ItemDrop drop : drops().values())
            if (player.position().distanceSquared(drop.x(), drop.y(), drop.z()) < 10000)
                if (world.models().get(drop.type()) != null)
                    modelRenderer.renderDrop(drop, (float) glfwGetTime(), shader);
                else playerModel.renderDrop(drop, (float) glfwGetTime(), shader);
        farmModels.crops(city().agriculture(), shader);
        for (var cow : city().visibleCows()) {
            var pose =
                    new Protocol.Pose(
                            cow.id(),
                            cow.x(),
                            cow.y(),
                            cow.z(),
                            cow.yaw(),
                            0,
                            cow.phase(),
                            1,
                            false);
            if (network != null && network.cows.containsKey(cow.id()))
                pose = network.cows.get(cow.id()).sample(System.nanoTime());
            if (pose != null) farmModels.cow(cow, pose, shader);
        }
        for (var plane : Aviation.planes(city(), world.terrain().maxY())) planeModel.render(plane, shader);
        roadMarkingModel.render(city(), detailed, shader);
        railwayModel.render(city(), shader);
        for (var ship : shippingRoutes.ships(city(), world)) shipModel.render(ship, shader);
        for (var h : city().visibleHorses()) {
            Protocol.Pose p =
                    new Protocol.Pose(
                            h.id(),
                            h.x(),
                            h.y(),
                            h.z(),
                            h.yaw(),
                            0,
                            h.phase(),
                            h.rider() != 0 ? 1 : 0,
                            false);
            if (network != null && network.horses.containsKey(h.id()) && h.rider() != riderId())
                p = network.horses.get(h.id()).sample(System.nanoTime());
            if (h.rider() == riderId()) {
                var loc = player.position();
                p =
                        new Protocol.Pose(
                                h.id(),
                                loc.x,
                                loc.y - .75f,
                                loc.z,
                                player.yaw(),
                                0,
                                player.walkPhase(),
                                player.walkAmount(),
                                false);
            }
            if (p != null) horseModel.render(p, shader);
        }
        for (var c : city().visibleCitizens()) {
            if (c.activity().startsWith("Flying") || c.activity().startsWith("Boarding")) continue;
            Protocol.Pose p =
                    new Protocol.Pose(
                            c.id(),
                            c.x(),
                            c.y(),
                            c.z(),
                            c.yaw(),
                            0,
                            c.phase(),
                            c.activity().startsWith("Commuting")
                                            || c.activity().startsWith("Going")
                                            || c.activity().startsWith("Buying")
                                    ? 1
                                    : 0,
                            false);
            if (network != null && network.citizens.containsKey(c.id()))
                p = network.citizens.get(c.id()).sample(System.nanoTime());
            if (p != null)
                playerModel.renderCitizen(
                        p,
                        c.cohort(),
                        c.horse() != 0,
                        c.activity(),
                        city().elapsed()
                                + (network == null || !network.connected()
                                        ? 0
                                        : Math.min(
                                                .3,
                                                (System.nanoTime() - network.cityReceived) / 1e9)),
                        shader,
                        modelRenderer);
        }
        if (isometric || player.thirdPerson()) {
            if (player.mounted() || (jeep != null && jeep.driving())) playerModel.renderRider(player.pose(0), shader, modelRenderer);
            else playerModel.render(player.pose(0), shader, modelRenderer);
        }
        crowd = network == null ? CrowdView.EMPTY : CrowdView.draw(network, player.pose(network.id),
                System.nanoTime(), this::remoteMounted, playerModel, shader, modelRenderer);
        renderBridge();
        missiles.render(shader, (isometric ? overview.camera() : camera).position());
        if (jeep != null) jeepModel.glass(jeep, shader);
        for (var parked : cheatParked) jeepModel.glass(parked, shader);
        rendering.endModels();
        rendering.water(world,modelRenderer,projection,view,(isometric ? overview.camera() : camera).position());
        rendering.finish();
        if (!lodHud.open() && !isometric && !player.thirdPerson() && !(jeep != null && jeep.driving())) {
            glClear(GL_DEPTH_BUFFER_BIT);
            rendering.prepareHeld(shader);
            shader.setInt("uFog", 0);
            shader.setInt("uShadowEnabled", 0);
            shader.setInt("uHeld", 1);
            shader.setMatrix4(
                    "uProjection",
                    new Matrix4f()
                            .perspective(
                                    (float) Math.toRadians(70),
                                    (float) framebufferWidth / framebufferHeight,
                                    .03f,
                                    10));
            shader.setMatrix4("uView", new Matrix4f());
            playerModel.renderFirstPerson(player, shader, modelRenderer);
        }
    }

    private CrowdView crowd = CrowdView.EMPTY;

    private void renderOverlay() {
        if (lodHud.open()) {
            overlay.begin(framebufferWidth, framebufferHeight);
            lodHud.draw(overlay, framebufferWidth, framebufferHeight, distant.stats(), fps);
            overlay.end();
            return;
        }
        if (engineEditor.open) {
            overlay.begin(framebufferWidth, framebufferHeight);
            engineEditor.render(overlay, framebufferWidth, framebufferHeight, city(),
                    Controls.keyName(controls.code(ENGINE_EDITOR)), local != null);
            overlay.end();
            return;
        }
        if(network!=null&&network.serverProtocol<30&&network.connected()&&city().config().city())mayorDashboard.history.observe(city());
        if(mayorDashboard.open) {
            mayorDashboard.trends.hover((float)(mouseX/dashboardScale),(float)(mouseY/dashboardScale));
            mayorDashboard.trends.update(city(),local!=null&&local.city!=null?local.city.history:null,network);
        }
        overlay.begin(framebufferWidth, framebufferHeight);
        if (cheatMode) {
            overlay.text("CHEAT | " + Controls.keyName(controls.code(CHEAT_SELECT)) + ": select " + cheatVehicleName()
                    + " | " + Controls.keyName(controls.code(CHEAT_SPAWN)) + ": spawn", 20, 184, 1f, 1, .8f, .3f, 1);
            overlay.text(Controls.keyName(controls.code(CHEAT_MISSILE)) + ": city missile at view centre | "
                    + Controls.keyName(controls.code(CHEAT_MONEY)) + ": +$10,000 | "
                    + Controls.keyName(controls.code(CHEATS)) + ": leave", 20, 206, 1f, 1, .8f, .3f, 1);
        }
        if (mayorDashboard.open) {
            overlay.begin(dashboardWidth(),dashboardHeight());
            mayorDashboard.render(
                    overlay,
                    dashboardWidth(),
                    dashboardHeight(),
                    city(),
                    Controls.keyName(controls.code(MAYOR_DASHBOARD)),
                    network == null || network.connected());
            if (notice != null && !notice.isEmpty())
                overlay.text(
                        notice.length() > 120 ? notice.substring(0, 120) : notice, 24, 126, 1f);
            overlay.end();
            overlay.begin(framebufferWidth,framebufferHeight);
            renderFps();
            overlay.end();
            return;
        }
        if (buildingInfo.open) {
            buildingInfo.render(overlay, framebufferWidth, framebufferHeight, city());
            renderFps();
            overlay.end();
            return;
        }
        if (editor.open) {
            editor.render(overlay, framebufferWidth, framebufferHeight);
            renderFps();
            overlay.end();
            return;
        }
        if (network != null)
            for (var p : crowd.full()) {
                var remote = network.remotePlayers.get(p.id());
                float labelHeight = remoteMounted(p) ? 2.15f : PlayerDimensions.NAMEPLATE_HEIGHT;
                if (remote != null) nameplate(remote.name, new Vector3f(p.x(), p.y() + labelHeight, p.z()));
            }
        if (isometric || player.thirdPerson()) {
            float labelHeight = player.mounted() || (jeep != null && jeep.driving())
                    ? 2.15f : PlayerDimensions.NAMEPLATE_HEIGHT;
            nameplate(
                    network == null ? "Offline player" : network.username,
                    player.position().add(0, labelHeight, 0));
        }
        if (captured) {
            overlay.rectangle(
                    framebufferWidth / 2f - 7, framebufferHeight / 2f - 1, 14, 2, 1, 1, 1, .9f);
            overlay.rectangle(
                    framebufferWidth / 2f - 1, framebufferHeight / 2f - 7, 2, 14, 1, 1, 1, .9f);
        }
        overlay.rectangle(12, 12, 600, 52, .015f, .035f, .065f, .75f);
        overlay.text(
                (network == null ? "Offline" : network.status())
                        + " | "
                        + (isometric
                                ? "ISOMETRIC | 4096 x 4096 BLOCKS"
                                : jeep != null && jeep.driving() ? "DRIVING "+jeep.type().label+" | " + Controls.keyName(controls.code(JEEP)) + ": exit | " + Math.round(Math.abs(jeep.speed())*3.6f) + " km/h"
                                : player.mounted()
                                        ? "RIDING HORSE | H: dismount"
                                        : player.flying() ? "FLYING" : "WALKING"),
                22,
                22,
                1.8f);
        overlay.text(
                isometric
                        ? Controls.keyName(controls.code(ISOMETRIC))
                                + ": return | Wheel / "
                                + Controls.keyName(controls.code(ZOOM_IN))
                                + " / "
                                + Controls.keyName(controls.code(ZOOM_OUT))
                                + ": zoom | "
                                + Controls.keyName(controls.code(FIT_VIEW))
                                + ": fit | "
                                + Controls.keyName(controls.code(ROTATE_LEFT))
                                + " / "
                                + Controls.keyName(controls.code(ROTATE_RIGHT))
                                + ": rotate | Hold RMB + drag: orbit"
                        : jeep != null && jeep.driving() ? "W/S: drive / reverse | A/D + mouse: steer | Ctrl: boost"
                        : jeep != null && player.position().distance(jeep.position()) <= 5 ? Controls.keyName(controls.code(JEEP)) + ": enter "+jeep.type().label+" | Shift + vehicle key: change body | Esc: controls | " + Controls.keyName(controls.code(VIEW)) + ": camera"
                        : "Esc: controls | "
                                + Controls.keyName(controls.code(FLY))
                                + ": flight | "
                                + Controls.keyName(controls.code(VIEW))
                                + ": camera | "
                                + Controls.keyName(controls.code(ISOMETRIC))
                                + ": sky view | "
                                + Controls.keyName(controls.code(MODEL_EDITOR))
                                + ": models",
                22,
                44,
                1.5f);
        var pos = player.position();
        overlay.text(
                world.terrain()
                                .column((int) Math.floor(pos.x), (int) Math.floor(pos.z))
                                .biome()
                                .name()
                                .replace('_', ' ')
                        + " | Seed "
                        + seed,
                22,
                76,
                1.4f);
        int[] windowSize = window.getSize();
        inventoryHud.pending(network != null && network.craftPending());
        inventoryHud.feedback(notice);
        inventoryHud.render(
                overlay,
                inventory(),
                network == null ? local.health : network.health,
                framebufferWidth,
                framebufferHeight,
                controls,
                world.models(),
                (float) mouseX * framebufferWidth / windowSize[0],
                (float) mouseY * framebufferHeight / windowSize[1],
                !isometric);
        if(!city().config().city()&&!world.nearbyReady(player.position().x,player.position().z,0)&&!inventoryHud.open)
            overlay.text("Loading nearby terrain...",20,80,1.3f,1,.8f,.4f,1);
        if (!notice.isEmpty() && !inventoryHud.open && !(isometric && cityTools.displayingRepair(notice)))
            overlay.text(notice, 20, city().config().city() ? 132 : 99, 1.4f, 1, .8f, .4f, 1);
        if (!inventoryHud.open && Blocks.material(player.heldItem()) == Blocks.LED)
            overlay.text(
                    String.format(
                            "LED #%06X | %s: colour",
                            lightColors.color(), Controls.keyName(controls.code(LIGHT_COLOR))),
                    20,
                    framebufferHeight - 130,
                    1.4f);
        if (city().config().city() && !inventoryHud.open && !engineEditor.open
                && !menu.open && !lightColors.open)
        {
            cityTools.surface(world, world.editsVersion(), (x, z) -> {
                for (int y = world.terrain().maxY(); y >= Terrain.MIN_Y; y--)
                    if (world.sample(x, y, z) != 0) return y;
                return Terrain.MIN_Y;
            });
            cityTools.hover((float) mouseX * framebufferWidth / windowSize[0],
                    (float) mouseY * framebufferHeight / windowSize[1],
                    framebufferWidth, framebufferHeight, projection, view, city());
            cityTools.render(
                    overlay,
                    framebufferWidth,
                    framebufferHeight,
                    projection,
                    view,
                    city(),
                    isometric);
        }
        menu.render(overlay, framebufferWidth, framebufferHeight);
        lightColors.render(overlay, framebufferWidth, framebufferHeight);
        renderFps();
        if (debugVisible()) renderDebugPanel();
        else if(graphics.transaction.effective().on(GraphicsProfile.Key.DIAGNOSTICS)&&!menu.open){int y=52;for(String line:graphicsDiagnostics()){overlay.text(line,12,y,1.25f);y+=18;}}
        overlay.end();
    }

    private boolean debugVisible() {
        return renderDebug != RenderDebug.OFF && !menu.open && !inventoryHud.open && !lightColors.open
                && !buildingInfo.open && !editor.open && !engineEditor.open && !mayorDashboard.open;
    }

    private void renderDebugPanel() {
        long now = System.nanoTime();
        if (debugLines == null || now - debugRefresh >= 250_000_000L) {
            debugRefresh = now;
            terrainStats = distant.stats();
            var t = terrainStats;
            var stream=t.streaming();
            var loaded = DensityStats.loaded(world, detailedMeshes);
            var failures = detailedMeshes.failures();
            var window = densityStats.window();
            debugLines = new String[] {
                Controls.keyName(controls.code(RENDER_DEBUG)) + "   RENDER  /  "
                        + (renderDebug == RenderDebug.LOD ? "LOD COLOURS" : "STATISTICS")
                        + "   |   " + Controls.keyName(controls.code(LOD_HUD)) + "   Tune terrain",
                String.format(Locale.ROOT, "Frame %.2f ms  |  CPU render %.2f ms  |  GPU %s",
                        frameMillis, renderNanos / 1e6, duration(rendering.gpuMillis())),
                window.samples() == 0 ? "Frame percentiles unavailable" : String.format(Locale.ROOT,
                        "Last %d frames p50/95/99 ms  %.1f / %.1f / %.1f",
                        window.samples(), window.p50(), window.p95(), window.p99()),
                "Draws " + Mesh.drawCalls() + "  |  Triangles " + Mesh.triangles(),
                "Chunks " + world.getLoadedChunks().size() + "  |  Visible " + rendering.visibleChunks
                        + "  |  Occluded " + rendering.occludedChunks
                        + (rendering.traversedChunks > 0 ? "  |  Traced " + rendering.traversedChunks : "")
                        + (rendering.assistedChunks > 0 ? "  |  GPU tests " + rendering.assistedChunks : ""),
                "Loaded occupied fine cells " + loaded.occupied() + "  |  Logical SVO entries " + loaded.nodes(),
                String.format(Locale.ROOT, "Installed detail  %d quads / %.3f MiB", loaded.quads(),
                        loaded.bytes() / 1048576.),
                String.format(Locale.ROOT, "Submitted detail  %d quads / %.3f MiB", rendering.submittedDetailQuads,
                        rendering.submittedDetailBytes / 1048576.),
                "Failed now  |  Retained " + loaded.retained() + "  |  No detail " + loaded.absent()
                        + "  |  Coarse " + loaded.coarse(),
                "Failures total  |  Budget " + failures.budget() + "  Build " + failures.build()
                        + "  Upload " + failures.upload(),
                "Mesh jobs " + detailedMeshes.queued() + "  |  Waiting " + detailedMeshes.waiting()
                        + "  |  Oldest " + detailedMeshes.oldestMillis() + " ms",
                String.format(Locale.ROOT, "Detail upload %.2f ms  /  %d KiB",
                        detailedMeshes.uploadNanos / 1e6, detailedMeshes.uploadBytes / 1024)
                        + (window.samples() == 0 ? "  |  Rate unavailable" :
                            String.format(Locale.ROOT, "  |  %.2f MiB/s", window.uploadMiBps())),
                "DISTANT TERRAIN  /  Wanted " + t.wanted(),
                String.format(Locale.ROOT, "Resident %d / %d  |  %.2f / %d MiB",
                        t.resident(), t.maxTiles(), t.bytes() / 1048576.,
                        t.maxBytes() / 1048576),
                String.format(Locale.ROOT,"GPU reserved %.1f  |  Staging %.1f  |  Peak %.1f MiB",
                        stream.gpuReserved()/1048576.,stream.gpuStage()/1048576.,stream.gpuPeak()/1048576.),
                String.format(Locale.ROOT,"CPU MiB  cache+ready %.1f  reserved %.1f  scratch %.1f",
                        (stream.cpuCache()+stream.cpuReady())/1048576.,stream.cpuReserved()/1048576.,
                        stream.cpuScratch()/1048576.),
                "Temp roots " + stream.provisional() + "  |  Missing " + stream.missingArea()
                        + " blocks^2  |  Evicted " + stream.evictions(),
                "Pending " + t.pending() + " / " + DistantTerrainRenderer.MAX_PENDING
                        + "  |  Wait " + stream.oldestNanos()/1000000 + " ms  |  Deferred " + t.deferred() + (t.pressure() ? "  (pressure)" : ""),
                String.format(Locale.ROOT, "Last build %.2f ms  |  Upload %.2f ms / %d KiB",
                        t.lastBuildNanos() / 1e6, t.uploadNanos() / 1e6, t.uploadBytes() / 1024),
                "Selected " + t.selected() + "  |  Submitted " + t.submitted()
                        + "  |  Fade parents +" + t.parentDraws(),
                "Adaptive splits  |  Coarsened " + t.coarsened() + "  |  Refined " + t.refined(),
                "Bricks " + t.bricks() + "  |  Nodes 1/2/4/8 " + t.voxelNodes(),
                "Mixed splits " + t.descended() + "  |  Volume fallbacks " + t.fallback(),
                "Sun map  |  " + rendering.distantShadowStatus(),
                "SUBMITTED BY STEP  /  Near chunks use normal shading"
            };
        }
        float width = 310;
        for (String line : debugLines) width = Math.max(width, overlay.textWidth(line, 1));
        float rows = debugLines.length + (RenderDebug.PALETTE.size() + 1) / 2;
        float scale = Math.min(1.45f, Math.min((framebufferWidth - 40) / width,
                (framebufferHeight - 92) / (rows * 13)));
        if (scale <= 0) return;
        width *= scale;
        float x = framebufferWidth - width - 24, y = 76;
        overlay.rectangle(x - 10, y - 10, width + 20, rows * 13 * scale + 16,
                .015f, .035f, .065f, .91f);
        for (String line : debugLines) {
            overlay.text(line, x, y, scale);
            y += 13 * scale;
        }
        for (int i = 0; i < RenderDebug.PALETTE.size(); i++) {
            var c = RenderDebug.PALETTE.get(i);
            float left = x + (i % 2) * width / 2, top = y + (i / 2) * 13 * scale;
            overlay.rectangle(left, top, 8 * scale, 8 * scale, c.r(), c.g(), c.b(), 1);
            overlay.text((1 << i) + "  " + c.name() + "  " + terrainStats.lodDraws().get(i),
                    left + 12 * scale, top, scale);
        }
    }

    private static String duration(float value){return Float.isFinite(value)?String.format(java.util.Locale.ROOT,"%.2f ms",value):"unavailable";}
    private String[] graphicsDiagnostics(){return new String[]{
        "CPU render "+String.format(java.util.Locale.ROOT,"%.2f ms",renderNanos/1e6)+" | GPU "+duration(rendering.gpuMillis()),
        "Scene "+rendering.actualWidth()+"x"+rendering.actualHeight()+" | scale "+String.format(java.util.Locale.ROOT,"%.2f",rendering.settings.renderScale),
        "Draws "+Mesh.drawCalls()+" | triangles "+Mesh.triangles(),
        "Chunks "+world.getLoadedChunks().size()+" | visible "+rendering.visibleChunks+" | occluded "+rendering.occludedChunks,
        "Mesh jobs "+detailedMeshes.queued()+" | waiting "+detailedMeshes.waiting()+" | oldest "+detailedMeshes.oldestMillis()+" ms",
        "Heap "+((Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1048576)+" MB | geometry/targets ~"+((Mesh.estimatedResidentBytes()+rendering.estimatedTargetBytes())/1048576)+" MB (estimated)",
        performance.status(),detailedMeshes.error};}
    private void togglePerformance(){
        try{if(performance.active()){performance.stop();return;}
            String revision="unknown";try(var in=Main.class.getResourceAsStream("/build-info.properties")){if(in!=null){var p=new java.util.Properties();p.load(in);String candidate=p.getProperty("revision","");if(candidate.matches("[0-9a-f]{40}"))revision=candidate;}}
            var metadata=new PerformanceRecorder.Metadata(System.getProperty("os.name"),System.getProperty("os.arch"),glGetString(GL_RENDERER),glGetString(GL_VENDOR),glGetString(GL_VERSION),System.getProperty("java.version"),revision,Runtime.getRuntime().availableProcessors(),Runtime.getRuntime().maxMemory(),framebufferWidth,framebufferHeight,graphics.transaction.effective(),performanceRoute,"MANUAL");
            performance.start(Controls.directory().resolve("performance"),metadata,120);previousAllocation=-1;previousGcCount=gcCount();previousGcMillis=gcMillis();
        }catch(Exception e){notice="Could not start performance recording. Wait for export and try again.";}
    }
    private long gcCount(){long value=0;for(var bean:gcBeans)value+=Math.max(0,bean.getCollectionCount());return value;}
    private long gcMillis(){long value=0;for(var bean:gcBeans)value+=Math.max(0,bean.getCollectionTime());return value;}
    private long allocation(){try{var bean=java.lang.management.ManagementFactory.getThreadMXBean();if(bean instanceof com.sun.management.ThreadMXBean extended&&extended.isThreadAllocatedMemorySupported()){if(!extended.isThreadAllocatedMemoryEnabled())extended.setThreadAllocatedMemoryEnabled(true);return extended.getThreadAllocatedBytes(Thread.currentThread().getId());}}catch(Exception ignored){}return -1;}
    private void metric(PerformanceRecorder.Metric metric,double value){performanceSample[metric.ordinal()]=value;}
    private void recordPerformance(double wallMillis){
        java.util.Arrays.fill(performanceSample,Double.NaN);usingMetrics(wallMillis);
        performance.sample(performanceSample);
    }
    private void usingMetrics(double wallMillis){
        metric(PerformanceRecorder.Metric.FRAME_MS,wallMillis);metric(PerformanceRecorder.Metric.UPDATE_CPU_MS,updateNanos/1e6);metric(PerformanceRecorder.Metric.STREAM_CPU_MS,streamNanos/1e6);
        metric(PerformanceRecorder.Metric.RENDER_CPU_MS,renderNanos/1e6);metric(PerformanceRecorder.Metric.OVERLAY_CPU_MS,overlayNanos/1e6);metric(PerformanceRecorder.Metric.VIDEO_CAPTURE_CPU_MS,videoNanos/1e6);
        metric(PerformanceRecorder.Metric.MESH_OWNER_CPU_MS,detailedMeshes.totalNanos/1e6);
        metric(PerformanceRecorder.Metric.SKY_PENDING,rendering.skyPending());
        metric(PerformanceRecorder.Metric.SKY_CACHE_BYTES,rendering.skyCacheBytes());
        metric(PerformanceRecorder.Metric.SKY_WORKER_MS,rendering.skyWorkerNanos()/1e6);
        metric(PerformanceRecorder.Metric.LIGHTING_UPLOAD_BYTES,rendering.lightingUploadBytes);
        metric(PerformanceRecorder.Metric.LIGHTING_STORE_ALLOCATIONS,rendering.lightingStoreAllocations);
        metric(PerformanceRecorder.Metric.LIGHTING_STORE_CPU_MS,rendering.lightingStoreNanos/1e6);
        metric(PerformanceRecorder.Metric.SKY_BUILD_CPU_MS,rendering.skyBuildNanos/1e6);
        metric(PerformanceRecorder.Metric.LIGHTING_CPU_MS,rendering.lightingNanos/1e6);
        metric(PerformanceRecorder.Metric.LIGHTING_UPLOAD_CPU_MS,rendering.lightingUploadNanos/1e6);
        metric(PerformanceRecorder.Metric.SCENE_CPU_MS,rendering.sceneNanos/1e6);
        metric(PerformanceRecorder.Metric.SHADOW_CPU_MS,rendering.shadowCpuNanos/1e6);
        metric(PerformanceRecorder.Metric.PROBE_CPU_MS,rendering.probeCpuNanos/1e6);
        metric(PerformanceRecorder.Metric.TERRAIN_ATTACH_CPU_MS,world.streamAttachNanos/1e6);
        metric(PerformanceRecorder.Metric.TERRAIN_REPLAY_CPU_MS,world.streamReplayNanos/1e6);
        metric(PerformanceRecorder.Metric.TERRAIN_DISPOSE_CPU_MS,world.streamDisposeNanos/1e6);
        metric(PerformanceRecorder.Metric.TERRAIN_SCHEDULE_CPU_MS,world.streamRequestNanos/1e6);
        metric(PerformanceRecorder.Metric.TERRAIN_WORKER_MS,world.streamGenerationNanos/1e6);
        metric(PerformanceRecorder.Metric.TERRAIN_PENDING,world.terrainPending());
        metric(PerformanceRecorder.Metric.TERRAIN_OLDEST_MS,world.terrainOldestMillis());
        metric(PerformanceRecorder.Metric.SNAPSHOT_CPU_MS,detailedMeshes.snapshotNanos/1e6);metric(PerformanceRecorder.Metric.MESH_WORKER_MS,detailedMeshes.meshNanos/1e6);metric(PerformanceRecorder.Metric.UPLOAD_CPU_MS,detailedMeshes.uploadNanos/1e6);metric(PerformanceRecorder.Metric.UPLOAD_BYTES,detailedMeshes.uploadBytes);
        metric(PerformanceRecorder.Metric.GPU_FRAME_EMA_MS,rendering.gpuMillis());metric(PerformanceRecorder.Metric.GPU_SHADOW_LAST_MS,rendering.shadowsGpuMillis());metric(PerformanceRecorder.Metric.GPU_PROBE_LAST_MS,rendering.probesGpuMillis());metric(PerformanceRecorder.Metric.GPU_TERRAIN_LAST_MS,rendering.terrainGpuMillis());metric(PerformanceRecorder.Metric.GPU_WATER_LAST_MS,rendering.waterGpuMillis());metric(PerformanceRecorder.Metric.GPU_ATMOSPHERE_LAST_MS,rendering.atmosphereGpuSamples()>0?rendering.atmosphereGpuLast():Double.NaN);metric(PerformanceRecorder.Metric.GPU_POST_LAST_MS,rendering.postGpuMillis());
        metric(PerformanceRecorder.Metric.DRAWS,Mesh.drawCalls());metric(PerformanceRecorder.Metric.TRIANGLES,Mesh.triangles());metric(PerformanceRecorder.Metric.VISIBLE_CHUNKS,rendering.visibleChunks);metric(PerformanceRecorder.Metric.OCCLUDED_CHUNKS,rendering.occludedChunks);metric(PerformanceRecorder.Metric.LOADED_CHUNKS,world.getLoadedChunks().size());metric(PerformanceRecorder.Metric.MESH_JOBS,detailedMeshes.queued());metric(PerformanceRecorder.Metric.MESH_WAITING,detailedMeshes.waiting());metric(PerformanceRecorder.Metric.OLDEST_JOB_MS,detailedMeshes.oldestMillis());metric(PerformanceRecorder.Metric.DISTANT_TILES,distant.renderedTiles());
        metric(PerformanceRecorder.Metric.HEAP_USED_BYTES,Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory());metric(PerformanceRecorder.Metric.ESTIMATED_VRAM_BYTES,Mesh.estimatedResidentBytes()+rendering.estimatedTargetBytes());metric(PerformanceRecorder.Metric.RENDER_SCALE,rendering.settings.renderScale);
        long allocated=allocation();metric(PerformanceRecorder.Metric.ALLOCATION_BYTES,allocated<0||previousAllocation<0?Double.NaN:allocated-previousAllocation);previousAllocation=allocated;
        long count=gcCount(),millis=gcMillis();metric(PerformanceRecorder.Metric.GC_COUNT,count-previousGcCount);metric(PerformanceRecorder.Metric.GC_MS,millis-previousGcMillis);previousGcCount=count;previousGcMillis=millis;
        metric(PerformanceRecorder.Metric.VIDEO_ACTIVE,recorder.active()?1:0);
    }

    private void renderFps() {
        if (inventoryHud.open) return;
        String label = fps < 0 ? "FPS --" : "FPS " + fps;
        float scale = 1.6f, width = Math.max(100, overlay.textWidth(label, scale) + 20);
        float x = framebufferWidth - width - 12;
        overlay.rectangle(x, 12, width, 30, .015f, .035f, .065f, .85f);
        overlay.text(label, x + 10, 21, scale);
        String recording = recorder.status(Controls.keyName(controls.code(RECORD)));
        if(performance.active())overlay.text(performance.status(),12,12,1.3f);
        if (!recording.isEmpty()) {
            float rw = overlay.textWidth(recording, 1.3f) + 20;
            float rx = (framebufferWidth - rw) / 2f;
            overlay.rectangle(rx, 12, rw, 30, .3f, .025f, .035f, .95f);
            overlay.text(recording, rx + 10, 22, 1.3f);
        }
    }

    private boolean remoteMounted(Protocol.Pose pose) {
        return city().visibleHorses().stream().anyMatch(horse -> horse.rider() == pose.id());
    }

    private void nameplate(String name, Vector3f position) {
        float distance = player.position().distance(position);
        if (!isometric && distance > 70) return;
        Vector4f clip = new Vector4f(position, 1);
        view.transform(clip);
        projection.transform(clip);
        if (clip.w <= 0 || clip.z < -clip.w || clip.z > clip.w) return;
        float x = (clip.x / clip.w * .5f + .5f) * framebufferWidth,
                y = (.5f - clip.y / clip.w * .5f) * framebufferHeight;
        float scale = isometric ? 1.3f : Math.max(1.3f, Math.min(2.3f, 16 / Math.max(1, distance)));
        float width = overlay.textWidth(name, scale);
        overlay.rectangle(x - width / 2 - 9, y - 6, width + 18, 22 * scale, .03f, .18f, .24f, .5f);
        overlay.rectangle(x - width / 2 - 9, y - 6, width + 18, 1, .2f, .9f, 1, .8f);
        overlay.text(name, x - width / 2 + 1, y + 1, scale, .1f, .75f, 1, .5f);
        overlay.text(name, x - width / 2, y, scale, .65f, .97f, 1, .95f);
    }

    private void interact(boolean place) {
        if (jeep != null && jeep.driving()) return;
        if (isometric) return;
        if (place && city().config().city()) {
            if (riding() != null) {
                cityCommand(new CityCommand(CityCommand.RIDE, 0, List.of()));
                return;
            }
            CityFrame.Horse closest = null;
            float best = 5;
            var eye = player.eyePosition();
            var aim = player.facingDirection();
            var blockHit = BlockRaycaster.cast(world, eye, aim, 6);
            if (blockHit != null) best = Math.min(best, blockHit.distance());
            for (var h : city().visibleHorses()) {
                if (h.rider() != 0) continue;
                float t = HorseInteraction.distance(h, eye, aim);
                if (t < best) {
                    closest = h;
                    best = t;
                }
            }
            if (closest != null) {
                cityCommand(new CityCommand(CityCommand.RIDE, closest.id(), List.of()));
                return;
            }
        }
        if (!place) player.swing();
        if (network != null && !network.connected()) {
            notice = "Disconnected: reconnect to edit the world.";
            return;
        }
        BlockHit hit =
                BlockRaycaster.cast(world, player.eyePosition(), player.facingDirection(), 6);
        if (hit == null) return;
        int type = place ? inventory().type(inventoryHud.selected) : 0;
        if (place && type == 0) {
            notice =
                    "This slot is empty. Break blocks and collect drops, or craft building pieces.";
            return;
        }
        if (place && !Items.placeable(type)) { notice = Items.name(type) + " cannot be placed."; return; }
        int depth = place ? Blocks.depth(type) : hit.depth();
        Vector3f point = player.eyePosition().fma(hit.distance(), player.facingDirection());
        double offset = place ? .0001 : -.0001;
        Protocol.Edit edit =
                place && depth == 0
                        ? new Protocol.Edit(
                                hit.x() + hit.normalX(),
                                hit.y() + hit.normalY(),
                                hit.z() + hit.normalZ(),
                                type)
                        : Protocol.Edit.at(
                                point.x + hit.normalX() * offset,
                                point.y + hit.normalY() * offset,
                                point.z + hit.normalZ() * offset,
                                type,
                                depth);
        if (place && Blocks.material(type) == Blocks.LED)
            edit = edit.withColor(lightColors.color());
        int x = edit.x(), y = edit.y(), z = edit.z();
        if (!edit.validFor(world.terrain().version)
                || !world.isLoaded(x, y, z)
                || !place && world.region(edit) == Blocks.PARTIAL
                || place && world.region(edit) != 0
                || place && player.overlaps(world, edit)
                || place && CityOccupancy.overlaps(city(), edit)) return;
        if (network == null) {
            if (local.edit(edit, world.region(edit), inventoryHud.selected)) {
                world.apply(edit);
                if (place) player.swing(true);
            }
        } else if (network.editCaptured(edit, network.captureNow(player.pose(network.id)), inventoryHud.selected)) {
            if (network.chunkStream()) {
                if (place) player.swing(true);
                return;
            }
            var old = edit.withType(world.region(edit));
            if (Blocks.material(old.type()) == Blocks.LED)
                old = old.withColor(WorldVoxels.lightColor(world.regionValue(edit)));
            predicted.put(edit.key(), old);
            if (place) player.swing(true);
            // Reserve it immediately so movement cannot enter an unconfirmed solid block.
            world.apply(edit);
        }
    }

    private void cleanup(boolean keepWindow) throws Exception {
        var cleanup = new CloseSequence();
        cleanup.run(() -> { if (vehicleAudio != null) vehicleAudio.close(); });
        cleanup.run(() -> { performance.close(); });
        cleanup.run(() -> { if(graphics!=null)graphics.close(); });
        cleanup.run(() -> { recorder.close(); });
        if (bridgeCube != null) cleanup.run(bridgeCube::close);
        cleanup.run(() -> { missiles.close(); });
        cleanup.run(() -> { if (local != null) local.save(); });
        cleanup.run(() -> { if (jeep != null) jeep.save(jeepSave()); });
        cleanup.run(() -> { if (network != null) network.close(); });
        cleanup.run(scenery::close);
        cleanup.run(() -> { detailedMeshes.close(); });
        cleanup.run(() -> { if (distant != null) distant.close(); });
        cleanup.run(() -> { if (world != null) world.close(); });
        cleanup.run(() -> { if (playerModel != null) playerModel.close(); });
        cleanup.run(() -> { if (horseModel != null) horseModel.close(); });
        cleanup.run(() -> { if (planeModel != null) planeModel.close(); });
        cleanup.run(() -> { if (railwayModel != null) railwayModel.close(); });
        cleanup.run(() -> { if (roadMarkingModel != null) roadMarkingModel.close(); });
        cleanup.run(() -> { if (shipModel != null) shipModel.close(); });
        cleanup.run(() -> { if (jeepModel != null) jeepModel.close(); });
        cleanup.run(() -> { if (farmModels != null) farmModels.close(); });
        cleanup.run(() -> { if (modelRenderer != null) modelRenderer.close(); });
        cleanup.run(() -> { if (editor != null) editor.close(); });
        cleanup.run(() -> { if (overlay != null) overlay.close(); });
        cleanup.run(() -> { if (rendering != null) rendering.close(); });
        cleanup.run(() -> { if (shader != null) shader.close(); });
        // Keep the context only when every scene resource retired successfully.
        cleanup.run(() -> { if (overlay != null) glFinish(); });
        boolean retainWindow = keepWindow && !cleanup.failed();
        cleanup.run(() -> {
            if (window != null) {
                if (retainWindow) org.lwjgl.glfw.Callbacks.glfwFreeCallbacks(window.getHandle());
                else window.destroy();
            }
        });
        if (!retainWindow || cleanup.failed()) {
            cleanup.run(() -> glfwTerminate());
            cleanup.run(() -> { var error = glfwSetErrorCallback(null); if (error != null) error.free(); });
        }
        cleanup.finish();
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--physics-diagnostics")) {
            dev.jayms.physics.PhysicsTrace.run(Arrays.copyOfRange(args, 1, args.length), System.out);
            return;
        }
        if (args.length > 0 && args[0].equals("--practice-server")) {
            dev.jayms.combat.practice.PracticeServer.main(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        int gameOption = Arrays.asList(args).indexOf("--game");
        if (gameOption >= 0 && gameOption + 1 < args.length) {
            switch (args[gameOption + 1]) {
                case "potpvp" -> {
                    var practiceArgs = new ArrayList<>(Arrays.asList(args));
                    practiceArgs.subList(gameOption, gameOption + 2).clear();
                    dev.jayms.combat.client.PracticeGame.launch(practiceArgs.toArray(String[]::new));
                    return;
                }
                case "practice" -> {
                    dev.jayms.combat.duel.PracticeApp.main(args);
                    return;
                }
                case "hcf" -> {
                    dev.jayms.combat.hcf.HcfApp.main(args);
                    return;
                }
                case "battle" -> {
                    dev.jayms.battle.BattleApp.main(args);
                    return;
                }
            }
        }
        if (java.util.Arrays.asList(args).contains("--asset-manager")) {
            dev.jayms.assets.AssetManagerServer.open(Controls.directory());
            return;
        }
        if (args.length == 1 && args[0].equals("--physics-lab")) {
            dev.jayms.physics.PhysicsLab.main(new String[0]);
            return;
        }
        String host = null, pin = null;
        Integer explicitPort = null;
        boolean offline = false, cityGame = false, gameExplicit = false, engineWorkspace = false, musicGame = false;
        double daySeconds = 1200, startHour = 8;
        boolean cycle = true;
        var terrainOptions = new TerrainOptions();
        long seed = Terrain.DEFAULT_SEED;
        java.nio.file.Path productionFile = null;
        java.nio.file.Path save = null;
        for (int i = 0; i < args.length; i++) {
            if (Set.of("--game", "--server", "--port", "--fingerprint", "--seed", "--terrain-version", "--world",
                    "--production-config", "--pedestrian-spacing", "--mounted-spacing",
                    "--day-seconds", "--start-hour").contains(args[i])
                    && (i + 1 >= args.length || args[i + 1].startsWith("--")))
                throw new IllegalArgumentException("Missing value for " + args[i]);
            switch (args[i]) {
                case "--editor" -> engineWorkspace = true;
                case "--music-visualizer" -> musicGame = true;
                case "--game" -> {
                    String value = args[++i];
                    GameIdentity selected = GameIdentity.parse(value);
                    cityGame = selected == GameIdentity.CITY;
                    musicGame = selected == GameIdentity.MUSIC;
                    gameExplicit = true;
                    LoginDialog.citySelected = cityGame;
                }
                case "--pedestrian-spacing", "--mounted-spacing" ->
                    RoadSpacing.configure(args[i], args[++i]);
                case "--production-config" -> productionFile = java.nio.file.Path.of(args[++i]);
                case "--day-seconds" -> daySeconds = Double.parseDouble(args[++i]);
                case "--start-hour" -> startHour = Double.parseDouble(args[++i]);
                case "--fixed-time" -> cycle = false;
                case "--server" -> host = args[++i];
                case "--port" -> explicitPort = Integer.parseInt(args[++i]);
                case "--fingerprint" -> pin = args[++i];
                case "--terrain-version", "--alpine-year", "--alpine-season" -> terrainOptions.read(args, i++);
                case "--seed" -> seed = Long.parseLong(args[++i]);
                case "--world" -> {
                    String value = args[++i];
                    if (value.isBlank()) throw new IllegalArgumentException("World path must not be blank");
                    save = java.nio.file.Path.of(value);
                }
                case "--offline" -> offline = true;
                default ->
                        throw new IllegalArgumentException(
                                "Usage: --server HOST --port PORT --fingerprint SHA256 --offline"
                                        + " --editor --game city|sandbox|music --world FILE --seed NUMBER --terrain-version 1|2|3|4|5|6 --alpine-year 0..16 --alpine-season winter|spring|summer|autumn --production-config FILE --pedestrian-spacing BLOCKS --mounted-spacing BLOCKS");
            }
        }
        if (musicGame) {
            new dev.jayms.music.MusicVisualizer().run(null);
            main(new String[0]);
            return;
        }
        if (engineWorkspace && !gameExplicit) cityGame = true;
        LoginDialog.citySelected = cityGame;
        int generator = terrainOptions.generator(seed);
        int port = GameIdentity.of(cityGame).launchPort(explicitPort);
        Main game = new Main();
        game.engineEditor.open = engineWorkspace;
        if (productionFile != null) game.productionCatalog = ProductionCatalog.load(productionFile);
        game.seed = seed;
        game.requestedGenerator = generator;
        try {
            if (!offline) {
                try {
                    do {
                        game.network = LoginDialog.open(host, port, pin, gameExplicit || engineWorkspace, explicitPort != null);
                        if (LoginDialog.musicSelected) new dev.jayms.music.MusicVisualizer().run(null);
                        if (LoginDialog.potPvpSelected) {
                            dev.jayms.combat.client.PracticeGame.launch(new String[]{"--offline"});
                            return;
                        }
                        if (LoginDialog.practiceSelected) dev.jayms.combat.duel.PracticeApp.main(new String[0]);
                        if (LoginDialog.hcfSelected) dev.jayms.combat.hcf.HcfApp.main(new String[0]);
                        if (LoginDialog.battleSelected) dev.jayms.battle.BattleApp.main(new String[]{"--game", "battle"});
                    } while (LoginDialog.musicSelected || LoginDialog.practiceSelected
                            || LoginDialog.hcfSelected || LoginDialog.battleSelected);
                } catch (java.util.concurrent.CancellationException e) {
                    return;
                } catch (java.util.concurrent.ExecutionException e) {
                    if (e.getCause() instanceof java.util.concurrent.CancellationException) return;
                    throw e;
                }
            }
            if (!offline && !gameExplicit && !engineWorkspace) cityGame = LoginDialog.citySelected;
            game.gameConfig = new GameConfig(cityGame, cityGame && cycle, daySeconds, startHour);
            game.offlineSave = GameIdentity.of(cityGame).savePath(Controls.directory(), save);
            if (game.network == null) LocalGame.validateGame(game.offlineSave, game.gameConfig);
            game.run();
        } finally {
            if (game.network != null) game.network.close();
        }
    }
}
