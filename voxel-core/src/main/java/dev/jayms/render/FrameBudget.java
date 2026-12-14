package dev.jayms.render;

/**
 * Nonblocking GPU timing with hysteresis. Only adjust resolution on a sampling frame with a ready
 * GPU result.
 */
public final class FrameBudget implements AutoCloseable {
    /** Shared owner CPU allowance; workers and GPU queries retain their existing limits. */
    public static final long STREAMING_CPU_NANOS = 2_000_000L;

    /** Explicit catch-up allowance while nearby lighting is missing. */
    public static final long CRITICAL_LIGHTING_CPU_NANOS = 4_000_000L;

    /** Initial lighting only: finite, interactive loading; never used for steady streaming. */
    public static final long INITIAL_LIGHTING_CPU_NANOS = 8_000_000L;

    public static final int INITIAL_LIGHTING_UPDATES = 64;

    private static final int SCALE_INTERVAL = 30;
    private static final float SCALE_STEP = .05f;
    private static final float SLOW_FRAME_RATIO = 1.12f;
    private static final float FAST_FRAME_RATIO = .8f;
    private static final float NANOS_PER_MS = 1_000_000f;

    static final int TABLE_START = 0, TABLE_END = 1, SKY_START = 2, SKY_END = 3;

    /** Frame duration and atmosphere timestamps can become available independently. */
    private static final class Slot {
        final int elapsed;
        final int[] markers = new int[4];
        boolean framePending, atmospherePending;

        Slot(FrameQueries queries) {
            elapsed = queries.create();
            for (int i = 0; i < markers.length; i++) markers[i] = queries.create();
        }

        void delete(FrameQueries queries) {
            queries.delete(elapsed);
            for (int marker : markers) queries.delete(marker);
        }
    }

    private final FrameQueries queries;
    private final Slot[] slots = new Slot[3];
    private final GpuTimestampRing shadows, probes, terrain, water, post;
    private Slot current;
    private int frame;
    private long samples, atmosphereSamples;
    private float average = Float.NaN;
    private float atmosphereAverage, tableAverage, tableLast, atmosphereLast;

    public FrameBudget() {
        this(FrameQueries.OPEN_GL);
    }

    FrameBudget(FrameQueries queries) {
        this.queries = queries;
        for (int i = 0; i < slots.length; i++) slots[i] = new Slot(queries);
        shadows = new GpuTimestampRing(queries);
        probes = new GpuTimestampRing(queries);
        terrain = new GpuTimestampRing(queries);
        water = new GpuTimestampRing(queries);
        post = new GpuTimestampRing(queries);
    }

    public void begin(RenderSettings settings) {
        // Both the early shadow pass and the main pass may start the same frame.
        if (current != null) return;
        current = slots[frame % slots.length];
        collectAtmosphere(current);
        if (current.framePending) {
            if (!queries.available(current.elapsed)) return;
            float elapsed = queries.result(current.elapsed) / NANOS_PER_MS;
            current.framePending = false;
            average = samples == 0 ? elapsed : smooth(average, elapsed);
            samples++;
            if (settings.dynamicResolution && frame % SCALE_INTERVAL == 0) adjustScale(settings);
        }
        queries.beginElapsed(current.elapsed);
    }

    private static float smooth(float previous, float sample) {
        return previous * .9f + sample * .1f;
    }

    private void adjustScale(RenderSettings settings) {
        float scale = settings.renderScale;
        if (average > settings.targetFrameMillis * SLOW_FRAME_RATIO) scale -= SCALE_STEP;
        else if (average < settings.targetFrameMillis * FAST_FRAME_RATIO) scale += SCALE_STEP;
        settings.renderScale =
                Math.max(settings.minRenderScale, Math.min(settings.maxRenderScale, scale));
    }

    public void end() {
        if (current == null) return;
        // A busy slot kept its previous result and skipped glBeginQuery.
        if (!current.framePending) {
            queries.endElapsed();
            current.framePending = true;
        }
        current = null;
        frame++;
    }

    public void atmosphereMark(int marker) {
        if (current == null || current.atmospherePending) return;
        queries.stamp(current.markers[marker]);
        if (marker == SKY_END) current.atmospherePending = true;
    }

    private void collectAtmosphere(Slot slot) {
        if (!slot.atmospherePending) return;
        for (int marker : slot.markers) if (!queries.available(marker)) return;

        // Exclude scene setup between the table update and the sky draw.
        int[] markers = slot.markers;
        long table = queries.result(markers[TABLE_END]) - queries.result(markers[TABLE_START]);
        long sky = queries.result(markers[SKY_END]) - queries.result(markers[SKY_START]);
        tableLast = table / NANOS_PER_MS;
        atmosphereLast = (table + sky) / NANOS_PER_MS;
        // Unlike frame time, these historical averages start at zero.
        tableAverage = smooth(tableAverage, tableLast);
        atmosphereAverage = smooth(atmosphereAverage, atmosphereLast);
        atmosphereSamples++;
        slot.atmospherePending = false;
    }

    public long samples() {
        return samples;
    }

    public float milliseconds() {
        return average;
    }

    public float atmosphereLast() {
        return atmosphereLast;
    }

    public float tableLast() {
        return tableLast;
    }

    public long atmosphereSamples() {
        return atmosphereSamples;
    }

    public float atmosphereMilliseconds() {
        return atmosphereAverage;
    }

    public float tableMilliseconds() {
        return tableAverage;
    }

    public void shadowsBegin() {
        shadows.begin();
    }

    public void shadowsEnd() {
        shadows.end();
    }

    public void probesBegin() {
        probes.begin();
    }

    public void probesEnd() {
        probes.end();
    }

    public float shadowsMilliseconds() {
        return shadows.milliseconds();
    }

    public float probesMilliseconds() {
        return probes.milliseconds();
    }

    public void terrainBegin() {
        terrain.begin();
    }

    public void terrainEnd() {
        terrain.end();
    }

    public void waterBegin() {
        water.begin();
    }

    public void waterEnd() {
        water.end();
    }

    public void postBegin() {
        post.begin();
    }

    public void postEnd() {
        post.end();
    }

    public float terrainMilliseconds() {
        return terrain.milliseconds();
    }

    public float waterMilliseconds() {
        return water.milliseconds();
    }

    public float postMilliseconds() {
        return post.milliseconds();
    }

    @Override
    public void close() {
        end();
        shadows.close();
        probes.close();
        terrain.close();
        water.close();
        post.close();
        for (Slot slot : slots) slot.delete(queries);
    }
}
