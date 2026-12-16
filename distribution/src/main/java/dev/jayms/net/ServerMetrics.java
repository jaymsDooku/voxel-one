package dev.jayms.net;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Function;

/** Per-server cumulative diagnostics. No server monitor or socket lock is needed to sample. */
public final class ServerMetrics {
    public enum Family {
        AUTH, SNAPSHOT, MOVE, BLOCK, LEAVE, READY, JOIN, EDIT_RESULT, INVENTORY, DROP,
        SWAP, RESPAWN, MODEL_CREATE, MODEL_DEFINE, MODEL_RESULT, CRAFT, CRAFT_RESULT,
        CITY_BASELINE, CITY_OVERVIEW, CITY_LOCAL, CITY_REQUEST,
        CITY_STATE, CITY_COMMAND, CITY_WORLD, CITY_RESULT, DROP_ITEM, HISTORY_QUERY,
        HISTORY_REPLY, BRIDGE_COMMAND, BRIDGE_RESULT, BRIDGE_BODY, CHUNK_PAGE, CHUNK_ACK, CHUNK_REQUEST, UNKNOWN;

        static Family of(int tag) {
            return switch (tag) {
                case Protocol.MOVE -> MOVE;
                case Protocol.CHUNK_PAGE -> CHUNK_PAGE;
                case Protocol.CHUNK_ACK -> CHUNK_ACK;
                case Protocol.CHUNK_REQUEST -> CHUNK_REQUEST;
                case Protocol.BLOCK -> BLOCK;
                case Protocol.LEAVE -> LEAVE;
                case Protocol.READY -> READY;
                case Protocol.JOIN -> JOIN;
                case Protocol.EDIT_RESULT -> EDIT_RESULT;
                case Protocol.INVENTORY -> INVENTORY;
                case Protocol.DROP -> DROP;
                case Protocol.SWAP -> SWAP;
                case Protocol.RESPAWN -> RESPAWN;
                case Protocol.MODEL_CREATE -> MODEL_CREATE;
                case Protocol.MODEL_DEFINE -> MODEL_DEFINE;
                case Protocol.MODEL_RESULT -> MODEL_RESULT;
                case Protocol.CRAFT -> CRAFT;
                case Protocol.CRAFT_RESULT -> CRAFT_RESULT;
                case Protocol.CITY_BASELINE -> CITY_BASELINE;
                case Protocol.CITY_OVERVIEW -> CITY_OVERVIEW;
                case Protocol.CITY_LOCAL -> CITY_LOCAL;
                case Protocol.CITY_REQUEST -> CITY_REQUEST;
                case Protocol.CITY_STATE -> CITY_STATE;
                case Protocol.CITY_COMMAND -> CITY_COMMAND;
                case Protocol.CITY_WORLD -> CITY_WORLD;
                case Protocol.CITY_RESULT -> CITY_RESULT;
                case Protocol.DROP_ITEM -> DROP_ITEM;
                case Protocol.HISTORY_QUERY -> HISTORY_QUERY;
                case Protocol.HISTORY_REPLY -> HISTORY_REPLY;
                case Protocol.BRIDGE_SUBSCRIBE, Protocol.BRIDGE_LOAD -> BRIDGE_COMMAND;
                case Protocol.BRIDGE_READY, Protocol.BRIDGE_RESULT -> BRIDGE_RESULT;
                case Protocol.BRIDGE_SNAPSHOT, Protocol.BRIDGE_DELTA, Protocol.BRIDGE_REMOVE -> BRIDGE_BODY;
                default -> UNKNOWN;
            };
        }
    }

    public enum Rejection {
        CONNECTION_LIMIT, SNAPSHOT_BUSY, VERSION, LOGIN_RATE, HASH_BUSY, AUTH, FULL_OR_STOPPING, DUPLICATE,
        INVALID_READY, MALFORMED, MESSAGE_RATE, HISTORY_RATE, HISTORY_DENIED, CITY_RATE,
        INVALID_MOVEMENT, EDIT_DENIED, INVALID_SLOT, CRAFT_DENIED, DROP_DENIED,
        MODEL_RATE, MODEL_DENIED, UNKNOWN_MESSAGE, OUTPUT_QUEUE
    }

    public enum Operation { COMMAND, TICK, CAPTURE, CHECKPOINT }
    public record Traffic(long messages, long bytes, long failedFrames, long failedBytes) {}
    public record Timing(long completed, long failures, long totalNanos, long maxNanos,
                         int active, long oldestActiveNanos) {}
    public record Activity(Timing lockWait, Timing work) {}
    public record Backlog(int queued, long oldestQueuedNanos, int writing,
                          long oldestWriteNanos, long oldestPendingNanos,
                          long outstandingBytes, long peakPeerBytes, long coalesced, long writerFlushes) {}
    public record Snapshot(Map<Family, Traffic> received, Map<Family, Traffic> sent,
                           Map<Rejection, Long> rejected, Map<Operation, Activity> activity,
                           int reservedSessions, int activeSessions, Backlog backlog,
                           long gcCollections, long gcMillis) {}

    private static <K extends Enum<K>, V> Map<K,V> map(Class<K> type, Function<K,V> value) {
        var result = new EnumMap<K,V>(type);
        for (K key : type.getEnumConstants()) result.put(key, value.apply(key));
        return Collections.unmodifiableMap(result);
    }

    private static final class Counter {
        private long messages, bytes, failedFrames, failedBytes;
        void add(long size, boolean success) { add(size, success, 1); }
        synchronized void add(long size, boolean success, int count) {
            if (success) {
                messages += count;
                bytes += size;
            } else {
                failedFrames += count;
                failedBytes += size;
            }
        }
        synchronized Traffic snapshot() { return new Traffic(messages, bytes, failedFrames, failedBytes); }
    }

    private final Map<Family, Counter> received = map(Family.class, k -> new Counter());
    private final Map<Family, Counter> sent = map(Family.class, k -> new Counter());
    private final Map<Rejection, LongAdder> rejected = map(Rejection.class, k -> new LongAdder());
    private final Map<Operation, Timer> waits = map(Operation.class, k -> new Timer());
    private final Map<Operation, Timer> work = map(Operation.class, k -> new Timer());
    private final long[] baseline = gc();
    final LongAdder writerFlushes = new LongAdder(), coalesced = new LongAdder();
    final LongAccumulator peakPeerBytes = new LongAccumulator(Long::max, 0);
    final AtomicInteger reserved = new AtomicInteger();
    final Set<Outbox> outboxes = ConcurrentHashMap.newKeySet();

    void reject(Rejection reason) { rejected.get(reason).increment(); }

    // Each stream has a single owner. Commit deltas only after decode or successful flush.
    final class Input extends FilterInputStream {
        private long bytes;
        Family family;
        Input(InputStream in) { super(in); }
        @Override public int read() throws IOException {
            int b = in.read();
            if (b >= 0) bytes++;
            return b;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0) bytes += n;
            return n;
        }
        void complete(Family type) { complete(type, 1); }
        void complete(Family type, int count) {
            received.get(type).add(bytes, true, count);
            bytes = 0;
            family = null;
        }
        void fail() {
            if (family != null) {
                received.get(family).add(bytes, false);
                family = null;
            }
        }
    }

    final class Output extends FilterOutputStream {
        private long bytes;
        Family family;
        Output(OutputStream out) { super(out); }
        @Override public void write(int b) throws IOException {
            out.write(b);
            bytes++;
        }
        @Override public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            bytes += len;
        }
        @Override public void flush() throws IOException {
            out.flush();
            sent.get(family).add(bytes, true);
            bytes = 0;
            family = null;
        }
        void batch(List<Outbox.Pending> batch) throws IOException {
            boolean success = false;
            try {
                for (var pending : batch) out.write(pending.frame().bytes());
                out.flush();
                writerFlushes.increment();
                success = true;
            } finally {
                for (var pending : batch) {
                    var frame = pending.frame();
                    sent.get(frame.family()).add(frame.bytes().length, success, frame.messages());
                }
            }
        }
        void fail() {
            if (family != null) {
                sent.get(family).add(bytes, false);
                family = null;
            }
        }
    }

    record Write(long queuedAt, long started) {}

    private static final class Timer {
        private long completed, failures, total, max;
        private final Map<Sample, Long> starts = new IdentityHashMap<>();
        synchronized void start(Sample sample) { starts.put(sample, System.nanoTime()); }
        synchronized void finish(Sample sample, boolean failed) {
            long elapsed = System.nanoTime() - starts.remove(sample);
            completed++;
            if (failed) failures++;
            total += elapsed;
            max = Math.max(max, elapsed);
        }
        synchronized Timing snapshot() {
            long now = System.nanoTime(), oldest = 0;
            for (long start : starts.values()) oldest = Math.max(oldest, now - start);
            return new Timing(completed, failures, total, max, starts.size(), oldest);
        }
    }

    final class Sample implements AutoCloseable {
        private final Operation operation;
        private boolean acquired;
        private boolean success;
        Sample(Operation operation) {
            this.operation = operation;
            waits.get(operation).start(this);
        }
        void acquired() {
            waits.get(operation).finish(this, false);
            acquired = true;
            work.get(operation).start(this);
        }
        void success() { success = true; }
        @Override public void close() {
            (acquired ? work : waits).get(operation).finish(this, !success);
        }
    }

    private static long[] gc() {
        long count = 0, millis = 0;
        for (var bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            count += Math.max(0, bean.getCollectionCount());
            millis += Math.max(0, bean.getCollectionTime());
        }
        return new long[]{count, millis};
    }

    Snapshot snapshot() {
        int active = 0, queued = 0, writing = 0;
        long oldest = 0, write = 0, pending = 0, bytes = 0;
        for (var box : outboxes) {
            if (box.ready) active++;
            queued += box.queued();
            bytes += box.bytes();
            var head = box.oldest();
            var current = box.writing;
            long now = System.nanoTime();
            if (head != null) oldest = Math.max(oldest, now - head.queuedAt());
            if (current != null) {
                writing++;
                write = Math.max(write, now - current.started());
                pending = Math.max(pending, now - current.queuedAt());
            }
        }
        var gc = gc();
        return new Snapshot(map(Family.class, k -> received.get(k).snapshot()),
                map(Family.class, k -> sent.get(k).snapshot()),
                map(Rejection.class, k -> rejected.get(k).sum()),
                map(Operation.class, k -> new Activity(waits.get(k).snapshot(), work.get(k).snapshot())),
                reserved.get(), active, new Backlog(queued, oldest, writing, write, Math.max(oldest, pending),
                        bytes, peakPeerBytes.get(), coalesced.sum(), writerFlushes.sum()),
                Math.max(0, gc[0] - baseline[0]), Math.max(0, gc[1] - baseline[1]));
    }
}
