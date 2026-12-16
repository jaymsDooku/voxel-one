package dev.jayms.render;

import static dev.jayms.render.GpuPassTrace.Pass.*;
import static org.lwjgl.opengl.GL33.*;

import dev.jayms.*;
import dev.jayms.net.atmosphere.SkyEnvironment;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** OpenGL 3.3 HDR lighting with temporal reconstruction and screen-space effects. */
public final class RenderPipeline implements AutoCloseable {
    public static final Vector3f SUN = new Vector3f(.45f, .78f, -.45f).normalize();
    private final ShaderProgram sky =
            ShaderProgram.sky(Boolean.parseBoolean(System.getProperty("voxel.skipEmptyClouds", "true")));
    private final ShaderProgram far =
            new ShaderProgram("shaders/voxel.vert", "shaders/distant.frag");
    public final RenderSettings settings = new RenderSettings();
    private final PlanetAtmosphere atmosphere = new PlanetAtmosphere();
    private final TemporalPost temporal = new TemporalPost(settings);
    private final HiZ hiZ = new HiZ();
    private final WaterRenderer water = new WaterRenderer();
    private final ReflectionProbes probes;
    private final ShaderProgram sharedVoxel;
    private final ClusteredLights clusters = new ClusteredLights();
    private final GpuParticles particles = new GpuParticles();
    private VoxelTransport transport = new VoxelTransport();
    private final FrameBudget frameBudget = new FrameBudget();
    private final GpuDraw gpuDraw = new GpuDraw();
    private final VisibilityPass visibility = new VisibilityPass();
    private final Matrix4f projectionForDepth = new Matrix4f(), viewForDepth = new Matrix4f();
    private final Vector3f eyeForDepth = new Vector3f();
    private float jitterXForDepth,jitterYForDepth;
    public int assistedChunks;
    private final Matrix4f viewProjection = new Matrix4f();
    private long worldRevision = -1,sceneGeneration;
    private WorldSkyVisibility worldSky;
    private int skyBufferOffset;
    private World sceneWorld;
    private long sceneRevision=Long.MIN_VALUE;
    private final BrickPass brickPass = Boolean.getBoolean("voxel.brickTraversal") ? new BrickPass() : null;
    private final ShaderProgram opaqueDetail;
    public int opaqueDetailChunks;
    public long opaqueDetailQuads;
    public int visibleChunks, occludedChunks, traversedChunks;
    public long submittedDetailQuads, submittedDetailBytes;
    private final MaterialTextures materials = new MaterialTextures();
    private final WorldLighting lighting = new WorldLighting();
    private final SkyVisibilityScheduler skyVisibility=new SkyVisibilityScheduler();
    private final int vao = glGenVertexArrays(),
            environment = glGenTextures();
    private int irradiance = glGenTextures(),
            fineRoots = glGenTextures(),
            fineLight = glGenTextures(),
            fineBuffer = glGenBuffers();
    private SceneTargets targets;
    private final boolean requestDirect = Boolean.getBoolean("voxel.directScene");
    private long finishBlits, waterBlits, directFinishes;
    public int samples;
    private final ShadowMap shadowMap;
    private final DistantShadowMap distantShadow;

    public String distantShadowStatus() { return distantShadow.status(); }
    private boolean hasIrradiance,activeRootBuffer;
    // Reuse the existing integer-buffer sampler; all16 fragment units stay supported.
    private final boolean separateRootBuffer=glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE)>=1_048_576+96*128*96;
    private LightVolume volume,desiredVolume;
    private SkyVisibilityScheduler.Prepared desiredSky;
    private SceneLightingUpload lightingUpload,skyLightingUpload;
    private SkyVisibilityScheduler.Prepared activeSky;
    private boolean skyUploadRetargeted;
    private long skyUploadStarted;public long skyGpuBytes,skyGpuNanos;
    private WorldLighting.Capture desiredVolumeFence,activeVolumeFence;
    private boolean lightingBootstrapped,initialLightingFrame;
    private int initialLightingUpdates;
    private final LightingFocus focus = new LightingFocus();
    public long focusNanos, ownerBudgetNanos = FrameBudget.STREAMING_CPU_NANOS;
    private final LightingPriority lightingPriority = new LightingPriority();
    private long lastVolumeLatency;
    private boolean focusPrepared;

    public void prepareFocus(World world, float x, float z) {
        long now = System.nanoTime();
        focus.sample(world, x, z, now, lastVolumeLatency);
        boolean current = VolumeCoverage.contains(volume, x, z) && currentCapture(activeVolumeFence, world);
        focus.constrain(world, desiredSky, x, z, current);
        focusPrepared = true;
        boolean ready = current && coversCamera(x, z) && skyReady(world, x, z);
        if (ready && focus.stationary()) focus.target(activeVolumeFence.x, activeVolumeFence.z);
        ownerBudgetNanos = focusBudget(ready);
        focusNanos = System.nanoTime() - now;
    }

    private long focusBudget(boolean ready) {
        if (initialLightingBudget()) return FrameBudget.INITIAL_LIGHTING_CPU_NANOS;
        boolean uploading = (desiredVolume != null && desiredVolume != volume) || skyWorkPending();
        if (ready && !uploading) return FrameBudget.STREAMING_CPU_NANOS;
        return FrameBudget.CRITICAL_LIGHTING_CPU_NANOS;
    }

    public boolean nearLightingReady(World world, float x, float z) {
        return coversCamera(x, z) && currentCapture(activeVolumeFence, world) && skyReady(world, x, z);
    }

    private boolean coversCamera(float x, float z) {
        return hasIrradiance && VolumeCoverage.coversNeighborhood(volume, x, z);
    }

    private boolean skyReady(World world, float x, float z) {
        return (activeSky == null || activeSky.belongsTo(world))
                && SkyCoverage.covers(worldSky, x, z);
    }

    public void resetFocus() {
        focus.reset();
        focusPrepared = false;
    }

    private boolean skyWorkPending(){return skyVisibility.pending()>0||skyLightingUpload!=null||desiredSky!=null&&desiredSky.data!=worldSky;}
    public long skyUploadPreemptions,obsoleteVolumes,reusedCurrentVolumes;
    private final LightingStores lightingStores=new LightingStores();
    public long lightingUploadBytes,lightingStoreAllocations,lightingStoreNanos;
    private final Vector3f sun = new Vector3f(SUN);
    private float daylight = 1, ambient = 1;

    public void time(SkyEnvironment config, double elapsed) {
        atmosphere.profile(config.atmosphere());
        var light = Daylight.at(config, elapsed);
        sun.set(light.sun());
        daylight = light.intensity();
        ambient = light.ambient();
    }

    public RenderPipeline() {
        this(null);
    }

    public RenderPipeline(GraphicsProfile profile) {
        this(profile, null);
    }

    public RenderPipeline(GraphicsProfile profile, ShaderProgram sharedVoxel) {
        this.sharedVoxel = sharedVoxel;
        probes = new ReflectionProbes(sharedVoxel);
        try {
            opaqueDetail = Boolean.getBoolean("voxel.opaqueDetail") && brickPass == null
                    && !visibility.available() && !gpuDraw.enabled() ? ShaderProgram.opaqueDetail() : null;
            lightingStores.warmDefaults();
            configure(profile);
            atmosphere.quality(settings.atmosphereQuality);
            atmosphere.update(new Vector3f(0, 26, 0), sun);
            updateEnvironment();
            shadowMap = new ShadowMap(settings, profile);
            int size = profile == null ? 1024 : Math.min(2048, Math.max(1024, profile.shadowSize()));
            distantShadow = new DistantShadowMap(Math.min(size, glGetInteger(GL_MAX_TEXTURE_SIZE)));
            initializeIrradiance();
            System.out.println(
                    "Rendering: "
                            + (settings.taa
                                    ? "TAA"
                                    : samples > 1 ? samples + "x MSAA" : "native resolve")
                            + ", HDR, cascaded shadows, voxel/screen GI, local reflections");
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    private void configure(GraphicsProfile profile) {
        if (profile == null) {
            var defaults = GraphicsProfile.launchDefaults().profile();
            settings.apply(defaults);
            samples = Math.max(1, Math.min(defaults.samples(), glGetInteger(GL_MAX_SAMPLES)));
            return;
        }
        settings.apply(profile);
        samples = profile.samples();
        materials.configure(
                profile.get(GraphicsProfile.Key.TEXTURE).equals("PIXEL"),
                profile.on(GraphicsProfile.Key.MIPMAP),
                profile.number(GraphicsProfile.Key.ANISOTROPY));
    }

    private void initializeIrradiance() {
        glBindTexture(GL_TEXTURE_3D, irradiance);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
    }

    private long atmosphereEnvironmentRevision;
    private void updateEnvironment() {
        atmosphere.environment(environment);
        atmosphereEnvironmentRevision=atmosphere.revision;
    }

    public boolean initialLightingBudget(){return !lightingBootstrapped&&initialLightingUpdates<FrameBudget.INITIAL_LIGHTING_UPDATES;}
    public boolean lightingReady() {
        return hasIrradiance;
    }

    /** World mutations carry a stamp; do not scan/copy every resident chunk per frame. */
    private boolean sceneChanged(World world) {
        if(sceneWorld==world&&sceneRevision==world.sceneRevision())return false;
        sceneWorld=world;sceneRevision=world.sceneRevision();sceneGeneration++;
        return true;
    }

    /** Diagnostic only: age is since source capture, not a claim of stale geometry. */
    public record LightingCoverage(int coveredOfNine,boolean skyKnown,long sourceAgeMillis,boolean current,long submitted,long completed,long rejected,long pendingAgeMillis,int initialBudgetUpdates,boolean initialBudgetActive,boolean bakeDone,long workerId,long workerNanos,long workerCpuNanos) {}
    public LightingCoverage lightingCoverage(World world, float x, float z) {
        var timing = lighting.workerTiming();
        return new LightingCoverage(
                VolumeCoverage.coveredSamples(volume, x, z),
                worldSky != null && worldSky.sampleKnown(x, 110, z, -1) >= 0,
                activeVolumeFence == null
                        ? -1
                        : (System.nanoTime() - activeVolumeFence.created) / 1_000_000,
                currentCapture(activeVolumeFence, world),
                lighting.submitted,
                lighting.completed,
                lighting.rejected,
                lighting.pendingAgeNanos() / 1_000_000,
                initialLightingUpdates,
                initialLightingFrame,
                lighting.bakeDone(),
                timing.id(),
                timing.wallNanos(),
                timing.cpuNanos());
    }

    public record SkyProgress(int cached,long published,long partial,long rejected,boolean localReady,long preemptions,boolean ceilingReady,long obsoleteVolumes,boolean gpuPending,long gpuAgeMillis,long gpuBytes,long sourceAgeMillis) {}
    public SkyProgress skyProgress(World world,float x,float z){return new SkyProgress(skyVisibility.cachedColumns(),skyVisibility.published,skyVisibility.partialPublications,skyVisibility.rejected,desiredSky!=null&&desiredSky.localReady(world,x,z),skyUploadPreemptions,SkyVisibilityScheduler.ceilingReady(desiredSky,world,x,z),obsoleteVolumes,skyLightingUpload!=null,skyLightingUpload==null?0:(System.nanoTime()-skyUploadStarted)/1_000_000,skyGpuBytes,activeSky==null?-1:(System.nanoTime()-activeSky.createdNanos)/1_000_000);}
    public Object lightingSkyKey(World world,float x,float z){
        if(focus.stationary()&&nearLightingReady(world,x,z))return SkyVisibilityScheduler.ceilingKey(desiredSky,world,activeVolumeFence.x,activeVolumeFence.z);
        return SkyVisibilityScheduler.ceilingKey(desiredSky,world,x,z);
    }
    public int skyPending(){return skyVisibility.pending();}
    public long skyCacheBytes(){return skyVisibility.cachedBytes();}
    public long skyWorkerNanos(){return skyVisibility.workerNanos;}
    public long skyBuildNanos, lightingNanos, sceneNanos, lightingUploadNanos, shadowCpuNanos, probeCpuNanos;
    public void update(World world,float x,float z){update(world,x,z,FrameBudget.STREAMING_CPU_NANOS);}
    public void update(World world, float x, float z,long ownerNanos) {
        if(!focusPrepared)prepareFocus(world,x,z);
        initialLightingFrame=initialLightingBudget();if(initialLightingFrame)initialLightingUpdates++;
        long start=System.nanoTime(),allocations=lightingStores.allocations,allocationNanos=lightingStores.allocationNanos;
        skyBuildNanos=lightingNanos=sceneNanos=lightingUploadNanos=0;
        try{updateScene(world,x,z,start+Math.max(0,ownerNanos));}finally{lightingUploadNanos=Math.max(0,System.nanoTime()-start-skyBuildNanos-lightingNanos-sceneNanos);sceneNanos+=focusNanos;lightingStoreAllocations=lightingStores.allocations-allocations;lightingStoreNanos=lightingStores.allocationNanos-allocationNanos;focusPrepared=false;}
    }
    private void updateScene(World world, float x, float z, long deadline) {
        int trace = OwnerTrace.begin("render.prepare");
        try {
            long stage = System.nanoTime();
            discardObsoleteVolume(world, x, z);
            if (clusters.update(world, x, z, Math.min(deadline, stage + 250_000L))) {
                particles.emitters(clusters.emitters());
                probes.invalidate();
            }
            boolean changed = sceneChanged(world) || worldRevision != world.editsVersion();
            sceneNanos = System.nanoTime() - stage;
            prepareSky(world, x, z, deadline);
            if (changed) {
                hiZ.invalidate();
                temporal.reset();
                worldRevision = world.editsVersion();
            }
            prepareVolume(world, x, z, deadline);
            pumpLighting(world, x, z, deadline);
            if (lightingSettled()) lightingBootstrapped = true;
        } finally {
            OwnerTrace.end(trace, 0);
        }
    }

    private void discardObsoleteVolume(World world, float x, float z) {
        if (desiredVolume == null || desiredVolume == volume) return;
        float dx = desiredVolume.x + 48 - x;
        float dz = desiredVolume.z + 48 - z;
        boolean tooFar = Math.abs(dx) > 80 || Math.abs(dz) > 80;
        if (!tooFar) {
            if (dx * focus.motionX + dz * focus.motionZ > 0) return;
            if (canActivateVolume(world, desiredVolume, x, z)) return;
        }
        if (lightingUpload != null && lightingUpload.replaceVolume) closeMainUpload();
        desiredVolume = volume;
        desiredVolumeFence = null;
        lighting.invalidateAccepted();
        obsoleteVolumes++;
    }

    private boolean missingNearGi(float x, float z) {
        return desiredVolume != volume
                && pendingRootBuffer()
                && !VolumeCoverage.coversNeighborhood(volume, x, z);
    }

    private long skyAllowance(float x, float z) {
        if (initialLightingFrame) return 3_000_000L;
        // Missing camera sky appears as darkness outside the GI volume.
        if (SkyCoverage.needsUpdate(worldSky, x, z, focus.motionX, focus.motionZ)
                && SkyCoverage.needsUpdate(
                        desiredSky == null ? null : desiredSky.data, x, z, focus.motionX, focus.motionZ))
            return 1_000_000L;
        if (skyWorkPending()) return 500_000L;
        if (missingNearGi(x, z))
            return 250_000L;
        if (!lightingBootstrapped || !VolumeCoverage.contains(volume, x, z)) return 1_000_000L;
        return 250_000L;
    }

    private void prepareSky(World world, float x, float z, long deadline) {
        if (System.nanoTime() >= deadline) return;
        long allowance = skyAllowance(x, z);
        // Reserve half of the remaining time for GI preparation and GPU progress.
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) return;
        var rebuilt =
                skyVisibility.update(
                        world,
                        SkyCoverage.ahead(x, focus.motionX),
                        SkyCoverage.ahead(z, focus.motionZ),
                        Math.min(allowance, remaining / 2),
                        initialLightingFrame);
        skyBuildNanos = skyVisibility.ownerNanos;
        if (rebuilt != null) desiredSky = rebuilt;
    }

    private void prepareVolume(World world, float x, float z, long deadline) {
        long stage = System.nanoTime();
        // Do not bake another replacement while the only staging slot is occupied.
        boolean slotFree =
                desiredVolume == volume
                        && (lightingUpload == null || !lightingUpload.replaceVolume);
        boolean skyReady =
                System.nanoTime() < deadline
                        && SkyVisibilityScheduler.ceilingReady(
                                desiredSky, world, focus.requestedX, focus.requestedZ);
        LightVolume next = null;
        if (System.nanoTime() < deadline)
            next =
                    lighting.updatePredicted(
                            world,
                            focus.requestedX,
                            focus.requestedZ,
                            x,
                            z,
                            1,
                            true,
                            desiredSky,
                            Math.min(deadline, stage + 250_000L),
                            skyReady && slotFree,
                            slotFree);
        lightingNanos = System.nanoTime() - stage;
        if (next != null) {
            if (VolumeCoverage.sameBounds(volume, next) && currentCapture(activeVolumeFence, world)) {
                // Keep the GPU data and original capture age when dependencies are unchanged.
                desiredVolume = volume;
                desiredVolumeFence = activeVolumeFence;
                reusedCurrentVolumes++;
            } else {
                desiredVolume = next;
                desiredVolumeFence = lighting.acceptedFence();
            }
        }
        if (desiredVolume != volume && !currentCapture(desiredVolumeFence, world))
            desiredVolume = volume;
    }

    private static boolean currentCapture(WorldLighting.Capture capture, World world) {
        return capture != null && capture.valid(world, capture.x, capture.z);
    }

    private boolean lightingSettled() {
        return hasIrradiance
                && skyVisibility.pending() == 0
                && desiredSky != null
                && desiredSky.data == worldSky
                && desiredVolume == volume
                && lighting.pendingAgeNanos() == 0
                && skyLightingUpload == null;
    }

    private boolean pendingRootBuffer(){return separateRootBuffer&&desiredVolume!=null&&desiredVolume.fine.length<=1_048_576;}
    /** Independent sky transfers share the main upload's time, byte budget and atlas pool. */
    private int pumpSky(World world, float x, float z, long deadline, int bytes) {
        if (skyLightingUpload != null && !skyLightingUpload.valid(world)) closeSkyUpload();
        if (skyLightingUpload == null) {
            if (desiredSky == null
                    || desiredSky.data == worldSky
                    || !desiredSky.valid(world)
                    || !lightingStores.available(false)) return 0;
            skyLightingUpload =
                    new SceneLightingUpload(world, null, desiredSky, false, lightingStores);
            skyUploadStarted = System.nanoTime();
            skyUploadRetargeted = false;
        }

        if (!prepareSkyTransfer(world, x, z)) return 0;
        int sent = skyLightingUpload.pump(deadline, bytes);
        // Pumping can finish a transfer in this frame. Check coverage again before publication.
        if (skyLightingUpload.ready()
                && skyLightingUpload.valid(world)
                && skyLightingUpload.skyCurrent(world)
                && !wouldLoseSky(world, x, z)) {
            activateAtlas(skyLightingUpload, skyLightingUpload.take().atlas());
            probes.invalidate();
            closeSkyUpload();
        }
        return sent;
    }

    private boolean prepareSkyTransfer(World world, float x, float z) {
        boolean ready = skyLightingUpload.ready();
        boolean wouldLose = ready && wouldLoseSky(world, x, z);
        // Allow one local upgrade, but let a usable atlas finish despite unrelated updates.
        if ((!ready || wouldLose)
                && desiredSky != null
                && desiredSky.valid(world)
                && SkyCoverage.shouldRetarget(
                        skyLightingUpload.sky.data,
                        desiredSky.data,
                        x,
                        z,
                        focus.motionX,
                        focus.motionZ,
                        skyUploadRetargeted)) {
            skyLightingUpload.refreshSky(world, desiredSky, true);
            skyUploadRetargeted = true;
            skyUploadPreemptions++;
        } else if (wouldLose) {
            closeSkyUpload();
            skyUploadPreemptions++;
            return false;
        } else {
            skyLightingUpload.refreshSky(world, desiredSky);
        }
        return true;
    }

    private boolean wouldLoseSky(World world, float x, float z) {
        return activeSky != null
                && activeSky.valid(world)
                && SkyCoverage.losesCoverage(worldSky, skyLightingUpload.sky.data, x, z);
    }

    private void activateAtlas(SceneLightingUpload upload, int atlas) {
        lightingStores.releaseTexture(fineRoots);
        fineRoots = atlas;
        activeSky = upload.sky;
        worldSky = activeSky == null ? null : activeSky.data;
        skyBufferOffset = upload.offset;
    }

    private void closeSkyUpload() {
        skyLightingUpload.close();
        skyLightingUpload = null;
    }

    private void pumpLighting(World world, float x, float z, long deadline) {
        int trace = OwnerTrace.begin("lighting.update");
        try {
            lightingUploadBytes = skyGpuBytes = skyGpuNanos = 0;
            if (System.nanoTime() >= deadline) return;
            int byteBudget = (initialLightingFrame ? 8 : 4) * 1024 * 1024;
            boolean independentSky =
                    activeRootBuffer && (desiredVolume == volume || pendingRootBuffer());
            if (independentSky) {
                shareLightingBudget(world, x, z, deadline, byteBudget);
            } else if (skyLightingUpload != null) {
                closeSkyUpload();
            }
            // Main lighting can use any time and bytes left after sky, even if it went first.
            if (System.nanoTime() < deadline) pumpMainLighting(world, x, z, deadline, byteBudget);
        } finally {
            OwnerTrace.end(trace, 0);
        }
    }

    private void shareLightingBudget(World world, float x, float z, long deadline, int byteBudget) {
        boolean missingSky = SkyCoverage.needsUpdate(worldSky, x, z, focus.motionX, focus.motionZ);
        boolean missingGi = missingNearGi(x, z);
        var first = lightingPriority.next(missingGi, missingSky);
        if (first != LightingPriority.First.SKY) {
            long giDeadline =
                    first == LightingPriority.First.URGENT_GI
                            ? deadline
                            : halfway(System.nanoTime(), deadline);
            pumpMainLighting(world, x, z, giDeadline, byteBudget);
        }
        long start = System.nanoTime();
        if (start >= deadline) return;
        boolean reserveGiTime = first == LightingPriority.First.SKY && desiredVolume != volume;
        long skyDeadline = reserveGiTime ? halfway(start, deadline) : deadline;
        int remainingBytes = Math.max(0, byteBudget - (int) lightingUploadBytes);
        skyGpuBytes = pumpSky(world, x, z, skyDeadline, remainingBytes);
        skyGpuNanos = System.nanoTime() - start;
        lightingUploadBytes += skyGpuBytes;
    }

    private static long halfway(long start, long deadline) {
        return start >= deadline ? deadline : start + (deadline - start) / 2;
    }

    private void pumpMainLighting(World world, float x, float z, long deadline, int byteBudget) {
        if (System.nanoTime() >= deadline) return;
        if (lightingUpload != null) {
            if (desiredVolume != volume && !lightingUpload.replaceVolume) {
                closeMainUpload();
                skyUploadPreemptions++;
            } else if (!lightingUpload.valid(world)) {
                closeMainUpload();
            }
        }
        if (lightingUpload == null) lightingUpload = startMainUpload(world);
        if (lightingUpload == null) return;

        lightingUpload.refreshSky(world, desiredSky);
        int remainingBytes = Math.max(0, byteBudget - (int) lightingUploadBytes);
        lightingUploadBytes += lightingUpload.pump(deadline, remainingBytes);
        if (!lightingUpload.ready()) return;
        if (!lightingUpload.valid(world)) {
            closeMainUpload();
            return;
        }
        if (!lightingUpload.skyCurrent(world)) return;
        if (lightingUpload.replaceVolume && !canActivateVolume(world, lightingUpload.volume, x, z))
            return;
        activateMainUpload();
    }

    private SceneLightingUpload startMainUpload(World world) {
        boolean replaceVolume = desiredVolume != volume;
        boolean updateAtlas =
                !activeRootBuffer && desiredSky != null && desiredSky.data != worldSky;
        if (!replaceVolume && !updateAtlas) return null;

        // With separate roots the sky upload owns its atlas and progresses independently.
        boolean separateRoots = replaceVolume && pendingRootBuffer();
        var sky = separateRoots ? null : desiredSky;
        if (sky != null && !sky.valid(world)) return null;
        if (!lightingStores.available(replaceVolume, !separateRoots)) return null;
        return new SceneLightingUpload(
                world,
                desiredVolume,
                sky,
                replaceVolume,
                lightingStores,
                replaceVolume ? desiredVolumeFence : null,
                separateRoots);
    }

    private boolean canActivateVolume(World world, LightVolume next, float x, float z) {
        if (next == null) return true;
        if (!VolumeCoverage.contains(next, x, z)) return false;
        // Keep a valid volume around the camera until the replacement covers it equally well.
        boolean losesCoverage =
                !VolumeCoverage.coversNeighborhood(next, x, z)
                        && VolumeCoverage.coversNeighborhood(volume, x, z);
        return !losesCoverage || !currentCapture(activeVolumeFence, world);
    }

    private void activateMainUpload() {
        var resources = lightingUpload.take();
        if (!lightingUpload.separateRoots) activateAtlas(lightingUpload, resources.atlas());
        if (lightingUpload.replaceVolume) {
            lightingStores.releaseTexture(irradiance);
            lightingStores.releaseTexture(fineLight);
            lightingStores.releaseBuffer(fineBuffer);
            transport.close();
            irradiance = resources.irradiance();
            fineLight = resources.fineTexture();
            fineBuffer = resources.fineBuffer();
            transport = resources.transport();
            activeRootBuffer = lightingUpload.separateRoots;
            volume = lightingUpload.volume;
            activeVolumeFence = desiredVolumeFence;
            if (activeVolumeFence != null)
                lastVolumeLatency = System.nanoTime() - activeVolumeFence.created;
            hasIrradiance = volume != null;
        }
        probes.invalidate();
        closeMainUpload();
        glActiveTexture(GL_TEXTURE0);
    }

    private void closeMainUpload() {
        lightingUpload.close();
        lightingUpload = null;
    }

    /** Start before lighting uploads, shadows and probes. begin() remains a fallback for isolated renderers. */
    private GpuPassTrace trace;

    public int startTrace(java.io.PrintWriter output, java.util.UUID runId) {
        if (trace != null) throw new IllegalStateException("Trace already active");
        int bits = glGetQueryi(GL_TIMESTAMP, GL_QUERY_COUNTER_BITS);
        trace = new GpuPassTrace(FrameQueries.OPEN_GL, bits, output, runId);
        return bits;
    }

    public void traceFrame(boolean warm, int frame, int segment) {
        trace.beginFrame(warm, frame, segment);
    }

    public void stopTrace() {
        if (trace != null) trace.close();
        trace = null;
    }

    public void startFrame() { frameBudget.begin(settings); }

    public void renderShadows(World world, VoxelModelRenderer models, Vector3f position) {
        renderShadows(world, models, position, null);
    }

    public void renderShadows(World world, VoxelModelRenderer models, Vector3f position,
                              DistantTerrainRenderer distant) {
        long start = System.nanoTime();
        probeCpuNanos = 0;
        frameBudget.shadowsBegin();
        if (trace != null && settings.shadows) trace.begin(SHADOWS);
        try {
            if (settings.shadows) {
                shadowMap.update(world, models, position, sceneGeneration, sun, daylight);
            }
            distantShadow.update(distant, settings.shadows, sun, daylight);
        } finally {
            if (trace != null && settings.shadows) trace.end(SHADOWS);
            frameBudget.shadowsEnd();
            shadowCpuNanos = System.nanoTime() - start;
        }

        // Probes still need a turn when shadows are disabled or the map is cached.
        long probeStart = System.nanoTime();
        frameBudget.probesBegin();
        if (trace != null && hasIrradiance && settings.reflections) trace.begin(PROBES);
        try {
            if (hasIrradiance && settings.reflections)
                probes.capture(world, models, position, environment, this::bindSceneLighting);
        } finally {
            if (trace != null && hasIrradiance && settings.reflections) trace.end(PROBES);
            frameBudget.probesEnd();
            probeCpuNanos = System.nanoTime() - probeStart;
        }
    }

    /** Preserve borrowed program ownership through graphics apply/rollback candidates. */
    RenderPipeline replacement(GraphicsProfile profile){return new RenderPipeline(profile,sharedVoxel);}

    private final String lateSkyOverride = System.getProperty("voxel.lateSky");
    private final double[] depthRange = new double[2];
    public final boolean detailDepth = Boolean.parseBoolean(System.getProperty("voxel.detailDepth", "true"));
    private boolean depthPending;
    private final SharedDetail sharedDetail = Boolean.getBoolean("voxel.sharedDetail") ? new SharedDetail() : null;
    private long sharedFrames, detailVisits, detailProbes, seedDraws, colourDraws;

    public java.util.Map<String,Long> detailStats() {
        return java.util.Map.of("sharedFrames", sharedFrames,
                "detailVisits", detailVisits, "detailProbes", detailProbes,
                "savedVisits", sharedDetail == null ? 0L : sharedDetail.savedVisits,
                "savedProbes", sharedDetail == null ? 0L : sharedDetail.savedProbes,
                "seedDraws", seedDraws, "colourDraws", colourDraws);
    }

    public int depthPages;
    public long depthQuads;
    private boolean skyPending;
    public boolean lateSky;

    public void begin(int w, int h, Matrix4f projection, Matrix4f view, Vector3f camera,
                      boolean isometric, ShaderProgram voxel) {
        begin(w,h,projection,view,camera,isometric,voxel,false);
    }

    /** Main view only. Pair with completeSky immediately after opaque terrain and detail. */
    public void beginWorld(int w, int h, Matrix4f projection, Matrix4f view, Vector3f camera,
                           boolean isometric, ShaderProgram voxel) {
        begin(w,h,projection,view,camera,isometric,voxel,true);
    }

    private void begin(int w, int h, Matrix4f projection, Matrix4f view, Vector3f camera,
                       boolean isometric, ShaderProgram voxel, boolean mainView) {
        temporal.atmosphereComposed = true;
        frameBudget.begin(settings);
        updateAtmosphere(view, camera, isometric);
        viewProjection.set(projection).mul(view);
        visibleChunks = occludedChunks = traversedChunks = assistedChunks = 0;
        submittedDetailQuads = submittedDetailBytes = 0;
        opaqueDetailChunks = 0;
        opaqueDetailQuads = 0;
        int width = scaled(w);
        int height = scaled(h);
        if (width != actualWidth() || height != actualHeight() || targets.samples != samples) {
            resize(width, height);
            temporal.reset();
        }
        temporal.begin(projection, view, camera, width, height, w, h);
        targets.bind();
        float jitterX = temporal.jitterX(width);
        float jitterY = temporal.jitterY(height);
        if (visibility.available()) {
            projectionForDepth.set(projection);
            viewForDepth.set(view);
            eyeForDepth.set(camera);
            jitterXForDepth=jitterX;
            jitterYForDepth=jitterY;
        }
        depthPages = 0;
        depthQuads = 0;
        depthPending = detailDepth && mainView && voxel == sharedVoxel && opaqueDetail == null
                && canDeferSky() && fullColorMask();
        lateSky = mainView && (lateSkyOverride == null ? settings.clouds : Boolean.parseBoolean(lateSkyOverride))
                && canDeferSky();
        skyPending = lateSky;
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        prepareSky(projection, view, camera, isometric, jitterX, jitterY);
        if (!skyPending) {
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_CULL_FACE);
            drawSky();
        }
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_CULL_FACE);
        frameBudget.terrainBegin();
        bindDistantTerrain(projection, view, camera, jitterX, jitterY);
        if (brickPass != null) {
            brickPass.camera(projection,view,jitterX,jitterY);
            bindVoxels(brickPass.shader, projection, view, camera, jitterX, jitterY);
        }
        if (opaqueDetail != null)
            bindVoxels(opaqueDetail, projection, view, camera, jitterX, jitterY);
        bindVoxels(voxel, projection, view, camera, jitterX, jitterY);
    }

    private void updateAtmosphere(Matrix4f view, Vector3f camera, boolean isometric) {
        frameBudget.atmosphereMark(FrameBudget.TABLE_START);
        atmosphere.view(view, isometric, settings.overviewHaze);
        atmosphere.quality(settings.atmosphereQuality);
        atmosphere.update(camera, sun);
        if (atmosphereEnvironmentRevision != atmosphere.revision) {
            updateEnvironment();
            probes.invalidate();
            temporal.reset();
        }
        frameBudget.atmosphereMark(FrameBudget.TABLE_END);
    }

    private void prepareSky(
            Matrix4f projection,
            Matrix4f view,
            Vector3f camera,
            boolean isometric,
            float jitterX,
            float jitterY) {
        sky.bind();
        atmosphere.bind(sky);
        Matrix4f jitteredProjection =
                new Matrix4f().translation(jitterX, jitterY, 0).mul(projection);
        sky.setMatrix4(
                "uInverseViewProjection", new Matrix4f(jitteredProjection).mul(view).invert());
        sky.setMatrix4("uInverseProjection", jitteredProjection.invert());
        sky.setMatrix4("uInverseView", new Matrix4f(view).invert());
        sky.setVector3("uCameraPosition", camera.x, camera.y, camera.z);
        sky.setVector3("uSunDirection", sun.x, sun.y, sun.z);
        sky.setFloat("uDaylight", daylight);
        sky.setFloat("uAmbient", ambient);
        sky.setInt("uIsometric", isometric ? 1 : 0);
        sky.setInt("uClouds", settings.clouds ? 1 : 0);
        sky.setFloat("uCloudCoverage", settings.cloudCoverage);
        sky.setFloat("uTime", (float) (System.nanoTime() / 1e9 % 10000));
    }

    private void drawSky() {
        frameBudget.atmosphereMark(FrameBudget.SKY_START);
        if (trace != null) trace.begin(SKY);
        draw();
        if (trace != null) trace.end(SKY);
        frameBudget.atmosphereMark(FrameBudget.SKY_END);
    }

    private boolean canDeferSky() {
        // Strict LESS is essential: geometry quantized to the clear depth must lose.
        if (samples > 1 || glGetInteger(GL_SAMPLE_BUFFERS) != 0 || brickPass != null
                || visibility.available() || gpuDraw.enabled()
                || glGetInteger(GL_DEPTH_FUNC) != GL_LESS || !glGetBoolean(GL_DEPTH_WRITEMASK)
                || glGetDouble(GL_DEPTH_CLEAR_VALUE) != 1 || glIsEnabled(GL_BLEND)
                || glIsEnabled(GL_SCISSOR_TEST) || glIsEnabled(GL_STENCIL_TEST)
                || glIsEnabled(GL_POLYGON_OFFSET_FILL) || glIsEnabled(GL_CLIP_DISTANCE0)) return false;
        glGetDoublev(GL_DEPTH_RANGE, depthRange);
        return depthRange[0] == 0 && depthRange[1] == 1;
    }

    public void completeSky(ShaderProgram voxel) {
        // Use the same terrain interval on both main-view paths, excluding sky and scenery.
        frameBudget.terrainEnd();
        if (!skyPending) return;
        skyPending = false;
        int array = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int unit = glGetInteger(GL_ACTIVE_TEXTURE);
        try {
            // The camera, jitter, atmosphere textures and cloud time were set before terrain.
            // fullscreen.vert emits z=0. Mapping all depths to 1 selects only untouched samples.
            sky.bind();
            glDisable(GL_CULL_FACE);
            glDepthMask(false);
            glDepthFunc(GL_EQUAL);
            glDepthRange(1,1);
            drawSky();
        } finally {
            glDepthRange(0,1);
            glDepthFunc(GL_LESS);
            glDepthMask(true);
            glEnable(GL_CULL_FACE);
            glBindVertexArray(array);
            glActiveTexture(unit);
            voxel.bind();
        }
    }

    private boolean materialMeansBound;

    private void bindDistantTerrain(
            Matrix4f projection, Matrix4f view, Vector3f camera, float jitterX, float jitterY) {
        far.bind();
        far.setMatrix4("uProjection", projection);
        far.setMatrix4("uView", view);
        far.setVector3("uLightDirection", -sun.x, -sun.y, -sun.z);
        far.setVector3("uCameraPosition", camera.x, camera.y, camera.z);
        far.setFloat("uDaylight", daylight);
        far.setFloat("uSlopeReduction", settings.slopeReduction);
        far.setFloat("uTextureReduction", settings.textureReduction);
        far.setFloat("uAmbient", ambient);
        far.setInt("uFog", 1);
        atmosphere.bind(far);
        distantShadow.bind(far);
        SceneBindings.bindDistant(far, environment, materials.id);
        if (!materialMeansBound) {
            for (int layer = 0; layer < MaterialTile.COUNT; layer++)
                far.setFloat("uMaterialMean[" + layer + "]", MaterialTile.mean(layer));
            materialMeansBound = true;
        }
        far.setFloat("uJitterX", jitterX);
        far.setFloat("uJitterY", jitterY);
    }

    private void bindVoxels(
            ShaderProgram voxel,
            Matrix4f projection,
            Matrix4f view,
            Vector3f camera,
            float jitterX,
            float jitterY) {
        voxel.bind();
        // Reflection capture may share this program. Restore the camera and draw
        // modes before the main pass instead of relying on pre-capture uniforms.
        voxel.setMatrix4("uProjection", projection);
        voxel.setMatrix4("uView", view);
        voxel.setInt("uVertexColor", 1);
        voxel.setInt("uInstanced", 0);
        voxel.setInt("uDistantTerrain", 0);
        voxel.setInt("uFog", 1);
        voxel.setFloat("uTransparency", 0);
        voxel.setFloat("uJitterX", jitterX);
        voxel.setFloat("uJitterY", jitterY);
        voxel.setVector3("uCameraPosition", camera.x, camera.y, camera.z);
        bindSceneLighting(voxel);
        probes.bind(voxel);
        if (!settings.reflections) voxel.setInt("uProbeReady", 0);
        glActiveTexture(GL_TEXTURE0);
    }

    private void bindSceneLighting(ShaderProgram shader) {
        atmosphere.bind(shader);
        shader.setInt("uAtmosphereReflection", 0);
        shader.setFloat("uDaylight", daylight);
        shader.setFloat("uAmbient", ambient);
        shader.setInt("uLightingEnabled", 1);
        shader.setInt("uVoxelAO", settings.ao ? 1 : 0);
        shader.setInt("uVoxelGI", settings.screenGi ? 1 : 0);
        shader.setInt("uContactTransport", settings.contactShadows ? 1 : 0);
        shader.setInt("uLocalReflection", settings.reflections ? 1 : 0);
        shader.setInt("uHasIrradiance", hasIrradiance ? 1 : 0);
        SceneBindings.volume(shader, volume, activeRootBuffer);
        SceneBindings.sky(shader, worldSky, skyBufferOffset);
        shader.setInt("uShadowEnabled", settings.shadows ? 1 : 0);
        shader.setInt("uShadowCascades", settings.shadowCascades);
        shader.setInt("uHeld", 0);
        shader.setInt("uOutputTone", 0);
        shader.setFloat("uModelEmission", 0);
        shader.setVector3("uLightDirection", -sun.x, -sun.y, -sun.z);
        shadowMap.bindMatrices(shader);
        SceneBindings.bindSurface(shader, environment, shadowMap.texture(), materials.id);
        SceneBindings.bindLighting(shader, irradiance, fineRoots, fineLight);
        transport.bind(shader);
        clusters.bind(shader);
    }

    private static boolean fullColorMask() {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            glGetBooleanv(GL_COLOR_WRITEMASK, mask);
            return mask.get(0)!=0 && mask.get(1)!=0 && mask.get(2)!=0 && mask.get(3)!=0;
        }
    }

    /** Immediately after beginWorld. Keep distant and detail colour draws in original order. */
    public void worldTerrain(DistantTerrainRenderer renderer, World world, java.util.Set<ChunkPos> detailed,
                             FrustumIntersection frustum, ShaderProgram voxel,
                             java.util.function.Consumer<Chunk> scenery) {
        renderTerrain(renderer, world, detailed, frustum, voxel, scenery, null);
    }

    /**
     * Main render thread only. Mask, frustum, world and mesh installation must stay stable
     * through submission. Scenery may only enqueue instances. Use worldTerrain for other callbacks.
     */
    public void stableWorldTerrain(DistantTerrainRenderer renderer, World world, java.util.Set<ChunkPos> detailed,
                                   FrustumIntersection frustum, ShaderProgram voxel,
                                   java.util.function.Consumer<Chunk> scenery) {
        // depthPending includes the single-sample and shader/backend guards from beginWorld.
        if (sharedDetail == null || !depthPending || voxel != sharedVoxel
                || !sharedDetail.fits(world.getLoadedChunks().size())) {
            worldTerrain(renderer, world, detailed, frustum, voxel, scenery);
            return;
        }
        try (var work = sharedDetail) {
            renderTerrain(renderer, world, detailed, frustum, voxel, scenery, work);
            sharedFrames++;
        }
    }

    private void renderTerrain(DistantTerrainRenderer renderer, World world, java.util.Set<ChunkPos> detailed,
                               FrustumIntersection frustum, ShaderProgram voxel,
                               java.util.function.Consumer<Chunk> scenery, SharedDetail work) {
        if (depthPending && voxel == sharedVoxel) {
            depthPending = false;
            if (trace != null) trace.begin(SEED);
            seedDepth(world, detailed, frustum, voxel, work);
            if (trace != null) trace.end(SEED);
        }
        if (trace != null) trace.begin(FAR);
        distant(renderer, frustum, detailed, voxel);
        if (trace != null) trace.end(FAR);
        if (trace != null) trace.begin(DETAIL);
        if (work == null) detail(world, detailed, frustum, voxel, scenery);
        else drawSharedDetail(work, voxel, scenery);
        if (trace != null) trace.end(DETAIL);
    }

    private void seedDepth(World world, java.util.Set<ChunkPos> detailed,
                           FrustumIntersection frustum, ShaderProgram voxel, SharedDetail work) {
        int vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        float factor = glGetFloat(GL_POLYGON_OFFSET_FACTOR), units = glGetFloat(GL_POLYGON_OFFSET_UNITS);
        int program = glGetInteger(GL_CURRENT_PROGRAM);
        int model = glGetUniformLocation(program, "uModel");
        float[] previous = new float[16];
        glGetUniformfv(program, model, previous);
        try {
            glColorMaski(0, false, false, false, false);
            // Bias away on SceneTargets' D24 surface. Strict LESS still admits the original
            // winner (including ties), while samples at clear depth still fail.
            glPolygonOffset(0, 4);
            glEnable(GL_POLYGON_OFFSET_FILL);
            // Same program and jitter. The water discard precedes the unlit return.
            voxel.setInt("uLightingEnabled", 0);
            var loaded = world.getLoadedChunks();
            detailVisits += loaded.size();
            if (work == null) {
                var transform = new Matrix4f();
                for (var entry : loaded.entrySet()) {
                    Chunk c = entry.getValue();
                    if (c.getMesh() == null) continue;
                    detailProbes++;
                    if (SharedDetail.selected(entry.getKey(), detailed, frustum))
                        seedChunk(c, entry.getKey(), voxel, transform);
                }
            } else {
                work.collect(loaded, detailed, frustum);
                detailProbes += loaded.size();
                for (int i=0; i<work.size; i++) {
                    if (work.chunks[i].getMesh() != null)
                        work.visible[i] = seedChunk(work.chunks[i], work.positions[i], voxel, work.transform);
                }
            }
        } finally {
            glDisable(GL_POLYGON_OFFSET_FILL);
            glPolygonOffset(factor, units);
            glColorMaski(0, true, true, true, true);
            glBindVertexArray(vao);
            glUniformMatrix4fv(model, false, previous);
            voxel.setInt("uLightingEnabled", 1);
        }
    }

    private boolean seedChunk(Chunk c, ChunkPos p, ShaderProgram voxel, Matrix4f transform) {
        float x=p.chunkX()*16, y=p.chunkY()*16, z=p.chunkZ()*16;
        if (!hiZ.visible(viewProjection,x,y,z)) return false;
        voxel.setMatrix4("uModel", transform.translation(x,y,z));
        for (var page : c.meshPages()) {
            page.render();
            depthPages++;
            seedDraws++;
        }
        depthQuads += c.installedQuads();
        return true;
    }

    private void drawSharedDetail(SharedDetail work, ShaderProgram voxel,
                                  java.util.function.Consumer<Chunk> scenery) {
        for (int i=0; i<work.size; i++) {
            Chunk c = work.chunks[i];
            ChunkPos p = work.positions[i];
            float x=p.chunkX()*16, y=p.chunkY()*16, z=p.chunkZ()*16;
            // Preserve the model seen by scenery, including meshless and occluded chunks.
            voxel.setMatrix4("uModel", work.transform.translation(x,y,z));
            if (c.getMesh()!=null) {
                if (work.visible[i]) drawVisible(c, x, y, z, false);
                else occludedChunks++;
            }
            if (!c.scenery().isEmpty()) scenery.accept(c);
        }
    }

    public void distant(
            DistantTerrainRenderer renderer,
            FrustumIntersection frustum,
            java.util.Set<ChunkPos> detailed,
            ShaderProgram voxel) {
        far.bind();
        renderer.render(far, frustum, detailed);
        voxel.bind();
    }

    public void beginModels() {
        if (trace != null) trace.begin(MODELS);
    }

    public void endModels() {
        if (trace != null) trace.end(MODELS);
    }

    public void water(
            World world,
            VoxelModelRenderer models,
            Matrix4f projection,
            Matrix4f view,
            Vector3f eye) {
        frameBudget.terrainEnd();
        frameBudget.waterBegin();
        if (trace != null) trace.begin(WATER);
        int width = targets.width, height = targets.height;
        water.optics(settings.water);
        water.capture(
                world,
                models,
                projection,
                view,
                eye,
                width,
                height,
                environment,
                sun,
                ambient,
                daylight,
                this::bindSceneLighting);
        if (!water.found()) {
            if (trace != null) trace.end(WATER);
            frameBudget.waterEnd();
            return;
        }
        TextureTarget opaque = null;
        if (settings.water) {
            opaque = targets.snapshotForWater();
            waterBlits++;
        }
        // Reflection may have changed both framebuffer and viewport. Never bind the
        // draw attachments as samplers, even for the non-optical shader branch.
        targets.bind();
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_CULL_FACE);
        water.render(
                world,
                projection,
                view,
                eye,
                opaque == null ? 0 : opaque.color,
                opaque == null ? 0 : opaque.depth,
                environment,
                width,
                height,
                temporal.jitterX(width),
                temporal.jitterY(height),
                this::bindSceneLighting);
        if (trace != null) trace.end(WATER);
        frameBudget.waterEnd();
    }

    public void finish() {
        frameBudget.terrainEnd();
        frameBudget.postBegin();
        if (trace != null) trace.begin(POST);
        if (settings.particles) particles.render(viewProjection, targets.height);
        if (targets.finishScene()) finishBlits++;
        else directFinishes++;
        // Mixed opaque/transparent depth cannot be a safe occluder. The measured CPU
        // readback is kept in the diagnostic fixture only; production uses frustum culling.
        hiZ.invalidate();
        temporal.finish(targets.resolved.color, targets.resolved.depth, sun, daylight, ambient);
        if (trace != null) trace.end(POST);
        frameBudget.postEnd();
        frameBudget.end();
    }

    public void setColourLut(ColourLut lut) { temporal.setLut(lut); temporal.reset(); }
    public boolean reflectionProbeReady() { return probes.ready(); }
    public void addDecal(Decal decal) { temporal.addDecal(decal); }
    public void clearDecals() { temporal.clearDecals(); }
    public int particleCount() { return particles.count(); }
    public float atmosphereGpuLast(){return frameBudget.atmosphereLast();}
    public float atmosphereTableGpuLast(){return frameBudget.tableLast();}
    public long atmosphereGpuSamples(){return frameBudget.atmosphereSamples();}
    public float atmosphereGpuMillis(){return frameBudget.atmosphereMilliseconds();}
    public float atmosphereTableGpuMillis(){return frameBudget.tableMilliseconds();}
    public float gpuMillis() { return frameBudget.milliseconds(); }
    public long gpuSamples() { return frameBudget.samples(); }
    /** NaN means no completed GPU measurement, never a zero-cost pass. */
    public float shadowsGpuMillis() { return frameBudget.shadowsMilliseconds(); }
    public float probesGpuMillis() { return frameBudget.probesMilliseconds(); }
    public float terrainGpuMillis(){return frameBudget.terrainMilliseconds();}
    public float waterGpuMillis(){return frameBudget.waterMilliseconds();}
    public float postGpuMillis(){return frameBudget.postMilliseconds();}

    public int actualWidth() {
        return targets == null ? 0 : targets.width;
    }

    public int actualHeight() {
        return targets == null ? 0 : targets.height;
    }

    public long sceneBytes() { return targets == null ? 0 : targets.estimatedBytes(); }
    public long finishBlits() { return finishBlits; }
    public long waterBlits() { return waterBlits; }
    public long directFinishes() { return directFinishes; }

    public long estimatedTargetBytes() {
        return lightingStores.retainedBytes() + visibility.allocatedBytes()
                + sceneBytes()
                + temporal.historyBytes()
                + shadowMap.estimatedBytes() + distantShadow.estimatedBytes()
                + settings.atmosphereQuality.bytes();
    }

    private int scaled(int dimension) {
        return Math.max(1, Math.round(dimension * settings.renderScale));
    }

    public void prepareTargets(int w, int h) {
        resize(scaled(w), scaled(h));
        temporal.prepare(w, h);
    }

    private void resize(int width, int height) {
        // Keep the live surface until all replacement attachments are complete.
        SceneTargets previous = targets;
        targets = new SceneTargets(width, height, samples, requestDirect);
        if (previous != null) previous.close();
    }

    public boolean gpuDriven() { return gpuDraw.enabled(); }

    public void detail(World world, java.util.Set<ChunkPos> detailed, FrustumIntersection frustum,
                       ShaderProgram voxel, java.util.function.Consumer<Chunk> scenery) {
        var deferred = visibility.available() ? new java.util.ArrayList<Chunk>() : null;
        ShaderProgram bound = voxel;
        try {
            var loaded = world.getLoadedChunks();
            detailVisits += loaded.size();
            detailProbes += loaded.size();
            for (var entry : loaded.entrySet()) {
                ChunkPos position = entry.getKey();
                if (!SharedDetail.selected(position, detailed, frustum)) continue;

                Chunk chunk = entry.getValue();
                if (deferred == null) {
                    // Keep draw order for equal-depth surfaces and page boundaries.
                    bound = bindIfNeeded(bound, detailShader(chunk, voxel));
                    drawDetail(bound, chunk, position);
                } else {
                    deferred.add(chunk);
                }

                // Scenery still runs during selection, even when geometry is deferred.
                if (chunk.scenery().isEmpty()) continue;
                bound = bindIfNeeded(bound, voxel);
                scenery.accept(chunk);
            }
        } finally {
            bindIfNeeded(bound, voxel);
        }
        if (deferred != null) drawVisibleChunks(deferred, voxel);
    }

    private ShaderProgram detailShader(Chunk chunk, ShaderProgram voxel) {
        return opaqueDetail != null && chunk.opaqueDetail() ? opaqueDetail : voxel;
    }

    private static ShaderProgram bindIfNeeded(ShaderProgram bound, ShaderProgram next) {
        if (bound != next) next.bind();
        return next;
    }

    private void drawVisibleChunks(java.util.List<Chunk> chunks, ShaderProgram voxel) {
        try {
            visibility.prepare(chunks, voxel, actualWidth(), actualHeight(), samples,
                    projectionForDepth, viewForDepth, jitterXForDepth, jitterYForDepth, eyeForDepth);
            for (Chunk chunk : chunks) drawDetail(voxel, chunk, chunk.position());
            assistedChunks = visibility.tested();
        } finally {
            visibility.end();
        }
    }

    private void drawDetail(ShaderProgram voxel, Chunk chunk, ChunkPos position) {
        voxel.setMatrix4("uModel", new Matrix4f().translation(
                position.chunkX() * 16, position.chunkY() * 16, position.chunkZ() * 16));
        chunk(chunk, position, voxel == opaqueDetail);
    }

    public void chunk(Chunk chunk, ChunkPos p) {
        chunk(chunk,p,false);
    }

    private void chunk(Chunk chunk, ChunkPos p, boolean opaque) {
        if (chunk.getMesh() == null) return;
        float x=p.chunkX()*16,y=p.chunkY()*16,z=p.chunkZ()*16;
        if (!hiZ.visible(viewProjection,x,y,z)) { occludedChunks++; return; }
        drawVisible(chunk, x, y, z, opaque);
    }

    private void drawVisible(Chunk chunk, float x, float y, float z, boolean opaque) {
        visibleChunks++;
        if (brickPass != null && chunk.brickTexture() != null) {
            brickPass.draw(chunk.brickTexture(),x,y,z);
            traversedChunks++;
            return;
        }
        if (!visibility.draw(chunk)) {
            for (var page : chunk.meshPages()) {
                gpuDraw.draw(page,viewProjection,x,y,z);
                colourDraws++;
            }
        }
        if (opaque) {
            opaqueDetailChunks++;
            opaqueDetailQuads += chunk.installedQuads();
        }
        submittedDetailQuads += chunk.installedQuads();
        submittedDetailBytes += chunk.installedBytes();
    }

    public void prepareHeld(ShaderProgram shader) {
        shader.bind();
        SceneBindings.restoreLighting(irradiance, fineRoots, fineLight);
        shader.setFloat("uJitterX", 0);
        shader.setFloat("uJitterY", 0);
        shader.setInt("uOutputTone", 1);
        shader.setFloat("uOutputExposure", exposure());
    }

    public void atmosphere(dev.jayms.net.atmosphere.AtmosphereConfig config) { atmosphere.profile(config); temporal.reset(); }
    public double atmosphereRebuildMillis() { return atmosphere.rebuildCpuMillis; }
    public boolean atmosphereRebuilding() { return atmosphere.rebuilding(); }
    public void resetHistory() { temporal.reset(); }
    public float exposure() { return temporal.exposure(); }
    public boolean simplePost() { return temporal.simplePost(); }
    public int historyFrames() { return temporal.historyFrames(); }

    private void draw() {
        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindVertexArray(0);
    }


    @Override
    public void close() {
        stopTrace();
        if (lightingUpload != null) closeMainUpload();
        if (skyLightingUpload != null) closeSkyUpload();
        activeSky=null;skyVisibility.close();desiredSky=null;desiredVolume=null;volume=null;worldSky=null;desiredVolumeFence=activeVolumeFence=null;lightingBootstrapped=false;initialLightingUpdates=0;initialLightingFrame=false;hasIrradiance=false;activeRootBuffer=false;resetFocus();lastVolumeLatency=0;
        lighting.close();
        visibility.close(); hiZ.close(); gpuDraw.close(); frameBudget.close(); transport.close(); clusters.close(); particles.close(); probes.close(); water.close();
        if (targets != null) targets.close();
        glDeleteTextures(environment);
        lightingStores.releaseTexture(irradiance);
        lightingStores.releaseTexture(fineRoots);
        lightingStores.releaseTexture(fineLight);
        lightingStores.releaseBuffer(fineBuffer);lightingStores.close();
        if (shadowMap != null) shadowMap.close();
        if (distantShadow != null) distantShadow.close();
        glDeleteVertexArrays(vao);
        materials.close();
        atmosphere.close();
        if (opaqueDetail != null) opaqueDetail.close();
        if (brickPass != null) brickPass.close();
        sky.close();
        far.close();
        temporal.close();
    }
}
