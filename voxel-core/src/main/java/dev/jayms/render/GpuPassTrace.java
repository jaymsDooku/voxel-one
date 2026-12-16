package dev.jayms.render;

import java.io.PrintWriter;

/** Render-thread diagnostic. Poll only at frame boundaries, independently for each pass. */
final class GpuPassTrace implements AutoCloseable {
    enum Pass { SHADOWS, PROBES, SKY, SEED, FAR, DETAIL, MODELS, WATER, POST }
    private static final Pass[] PASSES = Pass.values();
    static final int DEPTH = 8;

    private final java.util.UUID runId;
    private final FrameQueries queries;
    private final PrintWriter output;
    private final Pair[][] slots;
    private final Pair[] active = new Pair[PASSES.length];
    private final boolean[] attempted = new boolean[PASSES.length];
    private int sequence, frame, segment;
    private boolean warm, closed;

    private static final class Pair {
        int start, end, issued, frame, segment;
        boolean warm, finished;
    }

    GpuPassTrace(FrameQueries queries, int bits, PrintWriter output, java.util.UUID runId) {
        this.runId = runId;
        this.queries = queries;
        this.output = output;
        output.println("run_id,phase,frame,segment,pass,status,delay_frames,start_ns,end_ns,elapsed_ns");
        slots = new Pair[PASSES.length][bits > 0 ? DEPTH : 0];
        try {
            for (Pair[] pool : slots) {
                for (int i = 0; i < pool.length; i++) {
                    Pair pair = pool[i] = new Pair();
                    pair.start = allocate();
                    pair.end = allocate();
                }
            }
        } catch (RuntimeException | Error failure) {
            release();
            throw failure;
        }
    }

    private int allocate() {
        int id = queries.create();
        if (id == 0) throw new IllegalStateException("Failed to allocate timestamp query");
        return id;
    }

    void beginFrame(boolean warm, int frame, int segment) {
        if (closed) throw new IllegalStateException("Closed trace");
        poll(false);
        sequence++;
        this.warm = warm;
        this.frame = frame;
        this.segment = segment;
        for (Pass pass : PASSES) {
            int index = pass.ordinal();
            attempted[index] = false;
            active[index] = free(slots[index]);
        }
    }

    private Pair free(Pair[] pool) {
        for (Pair pair : pool) {
            if (pair.issued == 0) return pair;
        }
        return null;
    }

    void begin(Pass pass) {
        attempted[pass.ordinal()] = true;
        Pair pair = active[pass.ordinal()];
        if (pair == null) return;
        if (pair.issued != 0) throw new IllegalStateException("Repeated pass " + pass);
        pair.issued = sequence;
        pair.warm = warm;
        pair.frame = frame;
        pair.segment = segment;
        pair.finished = false;
        queries.stamp(pair.start);
    }

    void end(Pass pass) {
        Pair pair = active[pass.ordinal()];
        if (pair == null) return;
        if (pair.issued != sequence || pair.finished) throw new IllegalStateException("Unexpected end " + pass);
        queries.stamp(pair.end);
        pair.finished = true;
    }

    private void poll(boolean closing) {
        if (sequence == 0) return;
        for (Pass pass : PASSES) {
            int i = pass.ordinal();
            Pair current = active[i];
            if (current == null || current.issued == 0) {
                String status = slots[i].length == 0 ? "unsupported" : attempted[i] ? "dropped" : "absent";
                write(warm, frame, segment, pass, status, 0, "-,-,-");
            }
            for (Pair pair : slots[i]) {
                if (pair.issued != 0) collect(pass, pair, closing);
            }
        }
    }

    private void collect(Pass pass, Pair pair, boolean closing) {
        int delay = sequence + 1 - pair.issued;
        String values = "-,-,-";
        String status;
        if (!queries.available(pair.start) || (pair.finished && !queries.available(pair.end))) {
            if (!closing) return;
            status = "tail";
        } else if (!pair.finished) {
            status = "invalid";
        } else {
            long start = queries.result(pair.start);
            long end = queries.result(pair.end);
            long duration = end - start;
            // Reject counter wrap, reversed/equal stamps and unrepresentable durations.
            boolean valid = Long.compareUnsigned(end, start) > 0 && duration > 0;
            status = valid ? "ok" : "invalid";
            values = Long.toUnsignedString(start) + "," + Long.toUnsignedString(end) + "," + (valid ? duration : "-");
        }
        write(pair.warm, pair.frame, pair.segment, pass, status, delay, values);
        pair.issued = 0;
    }

    private void write(boolean warm, int frame, int segment, Pass pass, String status, int delay, String values) {
        output.println(runId + "," + (warm ? "warm" : "cold") + "," + frame + "," + segment + "," + pass
                + "," + status + "," + delay + "," + values);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try {
            poll(true);
        } finally {
            release();
        }
    }

    private void release() {
        for (Pair[] pool : slots) {
            for (Pair pair : pool) {
                if (pair == null) continue;
                if (pair.start != 0) queries.delete(pair.start);
                if (pair.end != 0) queries.delete(pair.end);
            }
        }
    }
}
