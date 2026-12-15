package dev.jayms.render;

import dev.jayms.ShaderProgram;
import dev.jayms.net.atmosphere.AtmosphereConfig;
import dev.jayms.net.atmosphere.AtmosphereConfig.Vec;
import org.joml.Vector3f;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import static org.lwjgl.opengl.GL33.*;

/** GL 3.3 raster LUT prototype. No compute shaders, readbacks or timing-query nesting.
 * Rebuilds own complete textures before publishing them to scene shaders. */
public final class PlanetAtmosphere implements AutoCloseable {
    public enum Quality {
        LOW(96, 32, 96, 48, 16, 8, 32, 4, 2),
        MEDIUM(256, 64, 192, 108, 32, 16, 64, 8, 1),
        HIGH(384, 96, 256, 144, 48, 32, 128, 16, 1);

        public final int transWidth, transHeight, skyWidth, skyHeight;
        public final int samples, multipleSize, rows, interval;
        private final int multipleSamples;

        Quality(int transWidth, int transHeight, int skyWidth, int skyHeight, int samples,
                int multipleSize, int multipleSamples, int rows, int interval) {
            this.transWidth = transWidth;
            this.transHeight = transHeight;
            this.skyWidth = skyWidth;
            this.skyHeight = skyHeight;
            this.samples = samples;
            this.multipleSize = multipleSize;
            this.multipleSamples = multipleSamples;
            this.rows = rows;
            this.interval = interval;
        }

        public long bytes() {
            long atlasPixels = (long) transWidth * (transHeight + multipleSize);
            long skyPixels = (long) skyWidth * skyHeight;
            long scratchPixels = (long) multipleSize * multipleSize;
            // Active and pending RGBA16F tables share one scattering scratch texture.
            return (2 * (atlasPixels + skyPixels) + scratchPixels) * 8;
        }
    }

    private final ShaderProgram transPass=new ShaderProgram("shaders/fullscreen.vert","shaders/atmosphere-transmittance.frag");
    private final ShaderProgram multiplePass=new ShaderProgram("shaders/fullscreen.vert","shaders/atmosphere-multiple.frag");
    private final ShaderProgram skyPass=new ShaderProgram("shaders/fullscreen.vert","shaders/atmosphere-sky.frag");
    private final ShaderProgram environmentPass=new ShaderProgram("shaders/fullscreen.vert","shaders/atmosphere-environment.frag");
    private final int fbo=glGenFramebuffers(),vao=glGenVertexArrays();
    private int trans,sky;
    private AtmosphereConfig config = AtmosphereConfig.earth();
    private Quality quality = Quality.LOW;
    private AtmosphereConfig requestedConfig = config;
    private Quality requestedQuality = quality;
    private Job job;
    private int frame;
    public int lastRowsSubmitted;
    public long staticRevision;

    public boolean initialized() {
        return trans != 0 && sky != 0;
    }

    public boolean rebuilding() {
        return job != null;
    }

    private static java.util.List<Object> physics(AtmosphereConfig c){return java.util.List.of(c.enabled(),c.radius(),c.height(),c.molecular(),c.aerosolScattering(),c.aerosolExtinction(),c.absorption(),c.molecularScale(),c.aerosolScale(),c.absorptionCentre(),c.absorptionWidth(),c.anisotropy(),c.groundAlbedo(),c.solarIrradiance());}

    private enum Stage {
        TRANSMITTANCE, MULTIPLE_SCATTERING, SKY_VIEW
    }

    private final class Job {
        final AtmosphereConfig profile;
        final Quality quality;
        final Vec position, sun;
        final Matrix3f matrix;
        final int atlas, image, multiple;
        final boolean ownsAtlas;
        Stage stage;
        int row;

        Job(AtmosphereConfig profile, Quality quality, Vec position, Vec sun, Matrix3f transform) {
            this.profile = profile;
            this.quality = quality;
            this.position = position;
            this.sun = sun;
            matrix = new Matrix3f(transform);
            ownsAtlas = trans == 0 || quality != PlanetAtmosphere.this.quality
                    || !physics(profile).equals(physics(config));
            atlas = ownsAtlas ? texture(quality.transWidth, quality.transHeight + quality.multipleSize) : trans;
            image = texture(quality.skyWidth, quality.skyHeight);
            multiple = ownsAtlas ? texture(quality.multipleSize, quality.multipleSize) : 0;
            stage = ownsAtlas ? Stage.TRANSMITTANCE : Stage.SKY_VIEW;
        }

        void discard() {
            if (ownsAtlas) glDeleteTextures(atlas);
            glDeleteTextures(image);
            glDeleteTextures(multiple);
        }
    }

    private final Vector3f worldCamera = new Vector3f();
    private final Vector3f viewDirection = new Vector3f(0, 0, -1);
    private boolean orthographic;
    private float overviewHaze = 1;
    private Vec position = config.planetPosition(0, 26, 0);
    private Vec sun = new Vec(.45, .78, -.45).unit();
    private Matrix3f transform = new Matrix3f();

    public void view(Matrix4f view, boolean ortho) {
        view(view, ortho, 1);
    }

    public void view(Matrix4f view, boolean ortho, float haze) {
        overviewHaze = Float.isFinite(haze) ? Math.max(0, Math.min(1, haze)) : 1;
        orthographic = ortho;
        viewDirection.set(0, 0, -1);
        new Matrix4f(view).invert().transformDirection(viewDirection).normalize();
    }

    private boolean dirty = true;
    private double lastAltitude = Double.NaN;
    private double lastSunCosine = Double.NaN;
    private Vec lastDirection;
    public double rebuildCpuMillis;
    public long revision;

    public AtmosphereConfig config() {
        return config;
    }

    public void profile(AtmosphereConfig value) {
        if (requestedConfig.equals(value)) return;
        requestedConfig = value;
        dirty = true;
    }

    public void quality(Quality value) {
        if (requestedQuality == value) return;
        requestedQuality = value;
        dirty = true;
    }

    private static Vector3f floatVector(Vec v) {
        return new Vector3f((float) v.x(), (float) v.y(), (float) v.z());
    }

    private static Vec planetPosition(AtmosphereConfig profile, Vector3f camera) {
        Vec position = profile.planetPosition(camera.x, camera.y, camera.z);
        double minimumRadius = profile.radius() + 1;
        return position.length() < minimumRadius ? position.unit().mul(minimumRadius) : position;
    }

    private static Matrix3f worldToPlanet(AtmosphereConfig profile) {
        Vec up = profile.up();
        // Near the poles use the Z axis to avoid a nearly parallel cross product.
        Vec east = Math.abs(up.y()) < .99
                ? new Vec(0, 1, 0).cross(up).unit()
                : new Vec(0, 0, 1).cross(up).unit().mul(-1);
        return new Matrix3f().set(floatVector(east), floatVector(up), floatVector(east.cross(up)));
    }

    private static Vec planetSun(Matrix3f basis, Vector3f direction) {
        float x = basis.m00() * direction.x + basis.m10() * direction.y + basis.m20() * direction.z;
        float y = basis.m01() * direction.x + basis.m11() * direction.y + basis.m21() * direction.z;
        float z = basis.m02() * direction.x + basis.m12() * direction.y + basis.m22() * direction.z;
        return new Vec(x, y, z).unit();
    }

    private void updatePlanetView(Vector3f camera, Vector3f worldSun) {
        position = planetPosition(config, camera);
        transform = worldToPlanet(config);
        sun = planetSun(transform, worldSun);
    }

    private boolean needsRebuild() {
        if (dirty || lastDirection == null || !Double.isFinite(lastAltitude)) return true;
        double altitude = position.length() - config.radius();
        double sunCosine = position.unit().dot(sun);
        return sun.sub(lastDirection).length() > .002
                || Math.abs(altitude - lastAltitude) > Math.max(2, altitude * .002)
                || Math.abs(sunCosine - lastSunCosine) > .002;
    }

    // Allow more drift during a rebuild so ordinary camera movement cannot starve it.
    private boolean obsolete(Job pending, Vec nextPosition, Vec nextSun) {
        if (!pending.profile.equals(requestedConfig) || pending.quality != requestedQuality) return true;
        double previousHeight = pending.position.length() - pending.profile.radius();
        double nextHeight = nextPosition.length() - requestedConfig.radius();
        return Math.abs(nextHeight - previousHeight) > Math.max(100, Math.abs(previousHeight) * .1)
                || nextSun.sub(pending.sun).length() > .1;
    }

    private void scheduleRebuild(Vector3f camera, Vector3f worldSun) {
        boolean changed = needsRebuild();
        if (job == null && !changed) return;

        Matrix3f basis = worldToPlanet(requestedConfig);
        Vec nextPosition = planetPosition(requestedConfig, camera);
        Vec nextSun = planetSun(basis, worldSun);
        if (job != null) {
            if (!obsolete(job, nextPosition, nextSun)) return;
            job.discard();
            job = null;
            dirty = true;
        }
        // If the camera returned to the published view, defer the dirty retry one frame.
        if (changed) job = new Job(requestedConfig, requestedQuality, nextPosition, nextSun, basis);
    }

    public void update(Vector3f camera, Vector3f worldSun) {
        worldCamera.set(camera);
        updatePlanetView(camera, worldSun);
        lastRowsSubmitted = 0;
        frame++;
        scheduleRebuild(camera, worldSun);
        if (job == null || (initialized() && frame % requestedQuality.interval != 0)) return;

        long start = System.nanoTime();
        rasterState.capture(true);
        try {
            beginPass();
            renderRows(camera, worldSun);
        } catch (RuntimeException failure) {
            if (job != null) {
                job.discard();
                job = null;
            }
            throw failure;
        } finally {
            rasterState.restore();
        }
        rebuildCpuMillis = (System.nanoTime() - start) / 1e6;
    }

    private void beginPass() {
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_BLEND);
        glDisable(GL_CULL_FACE);
        if (rasterState.changesBox) glEnable(GL_SCISSOR_TEST);
        else glDisable(GL_SCISSOR_TEST);
        glBindVertexArray(vao);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    }

    // Both passes run sequentially on the GL thread. Reuse the query buffers across frames.
    private final RasterState rasterState = new RasterState();

    private static final class RasterState {
        private final int[] viewport = new int[4];
        private final int[] box = new int[4];
        private int drawFramebuffer, readFramebuffer, vertexArray;
        private boolean depth, blend, cull, scissor, changesBox;

        void capture(boolean changesBox) {
            drawFramebuffer = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            readFramebuffer = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            vertexArray = glGetInteger(GL_VERTEX_ARRAY_BINDING);
            glGetIntegerv(GL_VIEWPORT, viewport);
            depth = glIsEnabled(GL_DEPTH_TEST);
            blend = glIsEnabled(GL_BLEND);
            cull = glIsEnabled(GL_CULL_FACE);
            scissor = glIsEnabled(GL_SCISSOR_TEST);
            this.changesBox = changesBox;
            if (changesBox) glGetIntegerv(GL_SCISSOR_BOX, box);
        }

        void restore() {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFramebuffer);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, readFramebuffer);
            glBindVertexArray(vertexArray);
            glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            if (changesBox) glScissor(box[0], box[1], box[2], box[3]);
            if (scissor) glEnable(GL_SCISSOR_TEST);
            else glDisable(GL_SCISSOR_TEST);
            if (depth) glEnable(GL_DEPTH_TEST);
            if (blend) glEnable(GL_BLEND);
            if (cull) glEnable(GL_CULL_FACE);
            glActiveTexture(GL_TEXTURE0);
        }
    }

    private void renderRows(Vector3f camera, Vector3f worldSun) {
        // Bootstrap all tables immediately. Later frames share a bounded row budget.
        int limit = initialized() ? job.quality.rows : Integer.MAX_VALUE;
        while (job != null && lastRowsSubmitted < limit) {
            int budget = limit - lastRowsSubmitted;
            Quality q = job.quality;
            boolean singleRow = initialized() && job.stage == Stage.MULTIPLE_SCATTERING;
            boolean finished = switch (job.stage) {
                case TRANSMITTANCE -> drawRows(job, transPass, job.atlas, q.transWidth, q.transHeight, budget);
                case MULTIPLE_SCATTERING -> drawRows(job, multiplePass, job.multiple,
                        q.multipleSize, q.multipleSize, singleRow ? 1 : budget);
                case SKY_VIEW -> drawRows(job, skyPass, job.image, q.skyWidth, q.skyHeight, budget);
            };
            if (finished) finishStage(camera, worldSun);
            if (singleRow) return;
        }
    }

    private boolean drawRows(Job pending, ShaderProgram pass, int target, int width, int height, int budget) {
        int rows = Math.min(height - pending.row, budget);
        attach(target, width, height);
        glScissor(0, pending.row, width, rows);
        pass.bind();
        uniforms(pass, pending.profile, pending.quality, pending.position, pending.sun, pending.matrix);
        pass.setInt("uMultipleScatteringEnabled", pending.stage == Stage.SKY_VIEW ? 1 : 0);
        bindTable(pass, "uTransmittance", TRANSMITTANCE_UNIT,
                pending.stage == Stage.TRANSMITTANCE ? 0 : pending.atlas);
        glDrawArrays(GL_TRIANGLES, 0, 3);

        pending.row += rows;
        lastRowsSubmitted += rows;
        return pending.row == height;
    }

    private void finishStage(Vector3f camera, Vector3f worldSun) {
        job.row = 0;
        switch (job.stage) {
            case TRANSMITTANCE -> job.stage = Stage.MULTIPLE_SCATTERING;
            case MULTIPLE_SCATTERING -> {
                // The scattering table occupies the rows above transmittance in the atlas.
                int size = job.quality.multipleSize;
                glDisable(GL_SCISSOR_TEST);
                glActiveTexture(GL_TEXTURE0 + TRANSMITTANCE_UNIT);
                glBindTexture(GL_TEXTURE_2D, job.atlas);
                glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, job.quality.transHeight, 0, 0, size, size);
                glEnable(GL_SCISSOR_TEST);
                job.stage = Stage.SKY_VIEW;
            }
            case SKY_VIEW -> publish(job, camera, worldSun);
        }
    }

    private void publish(Job completed, Vector3f camera, Vector3f worldSun) {
        if (trans != 0 && completed.ownsAtlas) glDeleteTextures(trans);
        if (sky != 0) glDeleteTextures(sky);
        glDeleteTextures(completed.multiple);
        trans = completed.atlas;
        sky = completed.image;
        config = completed.profile;
        quality = completed.quality;
        updatePlanetView(camera, worldSun);

        // Measure future drift against the baked view, even if the camera has moved since.
        lastAltitude = completed.position.length() - config.radius();
        lastSunCosine = completed.position.unit().dot(completed.sun);
        lastDirection = completed.sun;
        dirty = false;
        revision++;
        if (completed.ownsAtlas) staticRevision++;
        job = null;
    }

    private static int texture(int w,int h){int t=glGenTextures();glBindTexture(GL_TEXTURE_2D,t);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA16F,w,h,0,GL_RGBA,GL_FLOAT,(java.nio.ByteBuffer)null);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);return t;}
    private void attach(int t,int w,int h){glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,t,0);glDrawBuffer(GL_COLOR_ATTACHMENT0);
        if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw new IllegalStateException("Atmosphere LUT framebuffer incomplete");glViewport(0,0,w,h);}
    private static final int TRANSMITTANCE_UNIT = 15;
    private static final int SKY_VIEW_UNIT = 14;
    private static final double KM_PER_METRE = .001;
    private static final double METRES_PER_KM = 1000;

    private static void vector(ShaderProgram shader, String name, Vec v, double scale) {
        shader.setVector3(name, (float) (v.x() * scale), (float) (v.y() * scale), (float) (v.z() * scale));
    }

    private static float kilometres(double metres) {
        return (float) (metres * KM_PER_METRE);
    }

    private static void uniforms(
            ShaderProgram shader, AtmosphereConfig profile, Quality quality,
            Vec position, Vec sun, Matrix3f transform) {
        shader.setVector3("uAtmosphereLutSize", quality.transWidth, quality.transHeight,
                quality.transHeight + quality.multipleSize);
        shader.setInt("uAtmosphereSamples", quality.samples);
        shader.setInt("uMultipleSamples", quality.multipleSamples);
        bindProfile(shader, profile);
        vector(shader, "uPlanetCamera", position, KM_PER_METRE);
        vector(shader, "uAtmosphereSun", sun, 1);
        shader.setMatrix3("uWorldToPlanet", transform);
    }

    private static void bindProfile(ShaderProgram shader, AtmosphereConfig profile) {
        shader.setInt("uAtmosphereEnabled", profile.enabled() ? 1 : 0);
        shader.setFloat("uPlanetRadius", kilometres(profile.radius()));
        shader.setFloat("uAtmosphereHeight", kilometres(profile.height()));
        shader.setFloat("uRayleighScale", kilometres(profile.molecularScale()));
        shader.setFloat("uMieScale", kilometres(profile.aerosolScale()));
        shader.setFloat("uOzoneCentre", kilometres(profile.absorptionCentre()));
        shader.setFloat("uOzoneWidth", kilometres(profile.absorptionWidth()));
        shader.setFloat("uBlockKm", kilometres(profile.metresPerBlock()));
        shader.setFloat("uMieG", (float) profile.anisotropy());
        shader.setFloat("uSolarRadius", (float) profile.solarRadius());

        // The shader integrates over kilometres, so coefficients per metre scale up.
        vector(shader, "uRayleigh", profile.molecular(), METRES_PER_KM);
        vector(shader, "uMieScattering", profile.aerosolScattering(), METRES_PER_KM);
        vector(shader, "uMieExtinction", profile.aerosolExtinction(), METRES_PER_KM);
        vector(shader, "uOzone", profile.absorption(), METRES_PER_KM);
        vector(shader, "uSolar", profile.solarIrradiance(), 1);
        vector(shader, "uGroundAlbedo", profile.groundAlbedo(), 1);
    }

    private static void bindTable(ShaderProgram shader, String name, int unit, int texture) {
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, texture);
        shader.setInt(name, unit);
    }

    public void bind(ShaderProgram shader) {
        uniforms(shader, config, quality, position, sun, transform);
        shader.setInt("uMultipleScatteringEnabled", 1);
        shader.setInt("uPlanetLighting", 1);
        shader.setInt("uAtmosphereOrtho", orthographic ? 1 : 0);
        shader.setFloat("uOverviewHaze", overviewHaze);
        shader.setVector3("uAtmosphereViewDirection", viewDirection.x, viewDirection.y, viewDirection.z);
        shader.setVector3("uAtmosphereWorldCamera", worldCamera.x, worldCamera.y, worldCamera.z);
        shader.setVector3("uAtmosphereRayOrigin", worldCamera.x, worldCamera.y, worldCamera.z);
        bindTable(shader, "uTransmittance", TRANSMITTANCE_UNIT, trans);
        bindTable(shader, "uSkyView", SKY_VIEW_UNIT, sky);
        glActiveTexture(GL_TEXTURE0);
    }

    public void environment(int cube) {
        rasterState.capture(false);
        try {
            beginPass();
            environmentPass.bind();
            bind(environmentPass);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_CUBE_MAP, cube);
            drawEnvironmentFaces(cube);
            glGenerateMipmap(GL_TEXTURE_CUBE_MAP);
            glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
            glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_CUBE_MAP, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
        } finally {
            rasterState.restore();
        }
    }

    private void drawEnvironmentFaces(int cube) {
        int size = 128;
        glViewport(0, 0, size, size);
        for (int face = 0; face < 6; face++) {
            int target = GL_TEXTURE_CUBE_MAP_POSITIVE_X + face;
            // Match the local probes and HDR target. The extra alpha channel is unused.
            glTexImage2D(target, 0, GL_RGBA16F, size, size, 0, GL_RGBA, GL_FLOAT, (java.nio.ByteBuffer) null);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, target, cube, 0);
            environmentPass.setInt("uFace", face);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
    }

    @Override public void close(){if(job!=null){job.discard();job=null;}multiplePass.close();glDeleteTextures(trans);glDeleteTextures(sky);glDeleteFramebuffers(fbo);glDeleteVertexArrays(vao);transPass.close();skyPass.close();environmentPass.close();}
}
