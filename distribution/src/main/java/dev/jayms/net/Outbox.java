package dev.jayms.net;

import dev.jayms.net.ServerMetrics.Family;
import dev.jayms.net.ServerMetrics.Write;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** One producer monitor per peer. Only the writer takes a batch. No network I/O under this lock. */
final class Outbox {
    static final int MAX_BYTES = 4 << 20, MAX_COUNT = 512;
    static final int BATCH_BYTES = 32 << 10, BATCH_COUNT = 64;
    static final long DELAY = 1_000_000L, MAX_AGE = 2_000_000_000L;

    // Serialized once per broadcast. The byte array is never mutated.
    record Frame(Family family, int entity, boolean replaceable, byte[] bytes, int messages, boolean distant) {
        Frame(Family family, int entity, boolean replaceable, byte[] bytes, int messages) {
            this(family, entity, replaceable, bytes, messages, false);
        }
        Frame(Family family, int entity, boolean replaceable, byte[] bytes) {
            this(family, entity, replaceable, bytes, 1);
        }
    }
    record Pending(Frame frame, long queuedAt, long fence) {}

    private final ServerMetrics metrics;
    private final ScheduledExecutorService timers;
    private boolean idle, wakeScheduled;

    private final boolean packDrops;
    private ByteArrayOutputStream dropTail;
    private int tailCount;

    Outbox(ServerMetrics metrics, ScheduledExecutorService timers) {
        this(metrics, timers, false);
    }

    Outbox(ServerMetrics metrics, ScheduledExecutorService timers, boolean packDrops) {
        this.packDrops = packDrops;
        this.metrics = metrics;
        this.timers = timers;
    }

    private synchronized void wake() {
        wakeScheduled = false;
        notifyAll();
    }

    private final Deque<Pending> events = new ArrayDeque<>();
    private final Map<Integer, Pending> poses = new LinkedHashMap<>();
    private int bytes, inFlightBytes, inFlight, orderedRun;
    private long offered, consumed, modelFence;
    private boolean stopped;
    volatile Write writing;
    volatile boolean ready;

    synchronized int queued() { return events.size() + poses.size(); }
    synchronized int bytes() { return bytes; }
    synchronized boolean stopped() { return stopped; }

    synchronized Pending oldest() {
        var first = events.peek();
        if (poses.isEmpty()) return first;
        var pose = poses.values().iterator().next();
        return first == null || pose.queuedAt - first.queuedAt < 0 ? pose : first;
    }

    synchronized boolean expired(long now) {
        var head = oldest();
        return (head != null && now - head.queuedAt >= MAX_AGE)
                || (writing != null && now - writing.queuedAt() >= MAX_AGE);
    }

    // The first DROP reserves one ordered position and its original deadline.
    // Only the unpublished tail can grow. Charge every byte immediately and
    // freeze the segment before another family, a pose fence, or a writer drain.
    private boolean appendDrop(Frame frame) {
        if (tailCount == 0) return false;
        if (frame.family == Family.DROP) {
            byte[] first = events.getLast().frame.bytes;
            int size = dropTail == null ? first.length : dropTail.size();
            if (size + frame.bytes.length <= BATCH_BYTES) {
                if (dropTail == null) {
                    dropTail = new ByteArrayOutputStream();
                    dropTail.writeBytes(first);
                }
                dropTail.writeBytes(frame.bytes);
                tailCount++;
                return true;
            }
        }
        sealDrops();
        return false;
    }

    private void sealDrops() {
        if (dropTail != null) {
            var first = events.removeLast();
            var frame = new Frame(Family.DROP, 0, false, dropTail.toByteArray(), tailCount);
            events.addLast(new Pending(frame, first.queuedAt, first.fence));
            dropTail = null;
        }
        tailCount = 0;
    }

    // false means the caller owns cancellation. In-flight work stays charged until flush.
    synchronized boolean offer(Frame frame, long now) {
        if (stopped) return true;
        int before = queued();
        int waitingBytes = bytes - inFlightBytes;
        var prior = poses.get(frame.entity);
        if (prior != null) {
            bytes -= prior.frame.bytes.length;
            if (!frame.replaceable) poses.remove(frame.entity);
        }
        bytes += frame.bytes.length;
        boolean replacing = prior != null && frame.replaceable;
        boolean appended = packDrops && appendDrop(frame);
        if (bytes > MAX_BYTES || (!appended && !replacing && queued() + inFlight >= MAX_COUNT)) {
            stop();
            return false;
        }
        metrics.peakPeerBytes.accumulate(bytes);
        if (replacing) metrics.coalesced.increment();
        if (frame.replaceable) {
            // At most one per admitted entity (up to 128). Keep the original place and age.
            // JOIN and corrective poses precede the first update. A newer held item
            // may also depend on a model definition received since then.
            poses.put(frame.entity, new Pending(frame, replacing ? prior.queuedAt : now,
                    replacing ? Math.max(prior.fence, modelFence) : offered));
        } else if (!appended) {
            events.add(new Pending(frame, now, ++offered));
            if (packDrops && frame.family == Family.DROP) tailCount = 1;
            if (frame.family == Family.MODEL_DEFINE) modelFence = offered;
        }
        if (frame.family == Family.READY || before < BATCH_COUNT && queued() >= BATCH_COUNT
                || waitingBytes < BATCH_BYTES && bytes - inFlightBytes >= BATCH_BYTES) {
            notifyAll();
        } else if (before == 0 && idle) {
            if (frame.replaceable) scheduleWake(now);
            else notifyAll();
        }
        return true;
    }

    // Avoid waking every idle writer just to begin the 1 ms batching wait.
    // One pending signal per peer. An early signal always rechecks the oldest
    // deadline in take(), even if the first batch already flushed.
    private void scheduleWake(long queuedAt) {
        if (wakeScheduled) return;
        long remaining = DELAY - (System.nanoTime() - queuedAt);
        if (remaining <= 0) {
            notifyAll();
            return;
        }
        try {
            timers.schedule(this::wake, remaining, TimeUnit.NANOSECONDS);
            wakeScheduled = true;
        } catch (RejectedExecutionException closing) {
            notifyAll();
        }
    }

    synchronized long delay(long now) {
        var head = oldest();
        if (head == null) return Long.MAX_VALUE;
        if (head.frame.family == Family.READY || queued() >= BATCH_COUNT
                || bytes - inFlightBytes >= BATCH_BYTES) return 0;
        return Math.max(0, DELAY - (now - head.queuedAt));
    }

    synchronized List<Pending> take() throws InterruptedException {
        while (!stopped) {
            long now = System.nanoTime();
            long delay = delay(now);
            if (delay == 0) return drain(now);
            idle = delay == Long.MAX_VALUE;
            try {
                TimeUnit.NANOSECONDS.timedWait(this, delay);
            } finally {
                idle = false;
            }
        }
        return List.of();
    }

    synchronized List<Pending> drain(long now) {
        sealDrops();
        List<Pending> batch = new ArrayList<>();
        long first = now;
        while (queued() > 0 && batch.size() < BATCH_COUNT) {
            Pending pose = poses.isEmpty() ? null : poses.values().iterator().next();
            boolean move = events.isEmpty() || (orderedRun >= 8 && pose != null && pose.fence <= consumed);
            var next = move ? pose : events.peek();
            int length = next.frame.bytes.length;
            // One large legal model, city or history frame may exceed the batch target.
            if (!batch.isEmpty() && inFlightBytes + length > BATCH_BYTES) break;
            if (move) {
                poses.remove(next.frame.entity);
                orderedRun = 0;
            } else {
                events.remove();
                consumed++;
                orderedRun = Math.min(8, orderedRun + 1);
            }
            batch.add(next);
            inFlightBytes += length;
            if (next.queuedAt - first < 0) first = next.queuedAt;
            if (next.frame.family == Family.READY) break;
        }
        inFlight = batch.size();
        writing = new Write(first, now);
        return batch;
    }

    synchronized void complete() {
        bytes -= inFlightBytes;
        inFlight = inFlightBytes = 0;
        writing = null;
    }

    synchronized void stop() {
        stopped = true;
        dropTail = null;
        tailCount = 0;
        events.clear();
        poses.clear();
        bytes = inFlightBytes;
        notifyAll();
    }
}
