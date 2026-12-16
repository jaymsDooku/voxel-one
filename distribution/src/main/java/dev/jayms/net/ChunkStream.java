package dev.jayms.net;

import dev.jayms.ChunkPos;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;

/** Sparse, generator-relative subscriptions. The owner assigns credits and freezes pages. Only encoding runs on the output worker. */
final class ChunkStream {
    static final int WINDOW = 8, RADIUS = 4, PAGE = BrickEdits.BATCH;
    private static final int DIAMETER = 2 * RADIUS + 1;
    private static final int LIMIT = DIAMETER * DIAMETER * ((Terrain.MAX_Y - Terrain.MIN_Y + 1) / 16); // Full-height columns, Y -32..255.
    private static final int DELTA = 0, REPLACE = 1, FORGET = 2;

    static ChunkPos key(Edit e) { return ChunkPos.fromBlock(e.x(), e.y(), e.z()); }

    private static void address(DataOutput out, ChunkPos p) throws IOException {
        out.writeInt(p.chunkX());
        out.writeInt(p.chunkY());
        out.writeInt(p.chunkZ());
    }

    private static ChunkPos address(DataInput in, int generator) throws IOException {
        var p = new ChunkPos(in.readInt(), in.readInt(), in.readInt());
        if (Math.abs((long)p.chunkX()) > Terrain.LIMIT / 16 || Math.abs((long)p.chunkZ()) > Terrain.LIMIT / 16
                || p.chunkY() < Terrain.MIN_Y / 16 || p.chunkY() > Terrain.maxY(generator) / 16)
            throw new IOException("Invalid chunk address");
        return p;
    }

    record Spawn(ChunkPos position, BrickEdits.Frame frame) {
        static void write(DataOutputStream out, List<Spawn> spawn, ModelLibrary models) throws IOException {
            out.writeInt(spawn.size());
            for (var entry : spawn) {
                address(out, entry.position);
                BrickEdits.write(out, entry.frame, models);
            }
        }
    }

    private final int generator;
    private final ModelLibrary models;
    private final Map<ChunkPos, WorldVoxels.History> index = new HashMap<>();

    ChunkStream(int generator, ModelLibrary models, Collection<Edit> initial) {
        this.generator = generator;
        this.models = models;
        for (var e : initial) remember(e);
    }

    private void remember(Edit e) {
        WorldVoxels.remember(index.computeIfAbsent(key(e), ignored -> new WorldVoxels.History()), e);
    }

    // Shared by all views. Keep a short contiguous suffix for recently edited
    // chunks, so a credit stall need not retransmit an entire dense floor.
    // No model or wire bytes are cached. A miss always uses a fresh snapshot.
    private static final int RECENT_CHUNKS = 64, RECENT_EDITS = 32;
    private final LinkedHashMap<ChunkPos,BrickEdits.Frame> recent = new LinkedHashMap<>();

    private void rememberDelta(ChunkPos p, BrickEdits.Frame frame) {
        var prior = recent.remove(p);
        if (frame.edits().size() > RECENT_EDITS) return;
        if (prior != null && prior.revision() == frame.base()) {
            var edits = new ArrayList<>(prior.edits());
            edits.addAll(frame.edits());
            int start = Math.max(0, edits.size() - RECENT_EDITS);
            frame = BrickEdits.Frame.delta(generator, prior.base() + start, edits.subList(start, edits.size()));
        }
        if (recent.size() == RECENT_CHUNKS) recent.remove(recent.keySet().iterator().next());
        recent.put(p, frame);
    }

    // Preserve source order, including trusted transactions spanning several chunks.
    void publish(List<Edit> edits, Collection<View> views) {
        for (int i = 0; i < edits.size();) {
            var p = key(edits.get(i));
            int start = i;
            do remember(edits.get(i++));
            while (i < edits.size() && i - start < PAGE && key(edits.get(i)).equals(p));
            long base = index.get(p).revision() - (i - start);
            var frame = BrickEdits.Frame.delta(generator, base, edits.subList(start, i));
            rememberDelta(p, frame);
            for (var view : views) view.change(p, frame);
        }
    }

    // Group only complete, consecutive receipts already in our read buffer.
    // Do not touch the socket, cross a different command or wait for more credit.
    static final class Input extends BufferedInputStream {
        Input(InputStream source) { super(source); }

        int receipts(DataInputStream decoded, long first) throws IOException {
            int n = 1;
            while (n < WINDOW && count - pos >= 1 + Long.BYTES && buf[pos] == Protocol.CHUNK_ACK) {
                decoded.readUnsignedByte();
                if (decoded.readLong() != first + n) throw new IOException("Invalid chunk receipt");
                n++;
            }
            return n;
        }
    }

    record Delivery(long id, ChunkPos position, int kind) {}

    interface Dispatch { void send(long charge, Runnable task); }

    private ModelLibrary snapshot;
    private ModelLibrary snapshot() {
        if (snapshot == null || snapshot.revision() != models.revision()) snapshot = models.copy();
        return snapshot;
    }

    final class View {
        private final Dispatch dispatch;
        private final Consumer<Outbox.Frame> output;
        private final java.util.function.Predicate<BrickEdits.Frame> deliver;
        // The ordered TLS channel makes sent state the base for later queued deltas.
        private final Map<ChunkPos,Long> sent = new LinkedHashMap<>();
        private final Set<ChunkPos> dirty = new LinkedHashSet<>();
        private final Deque<Delivery> outstanding = new ArrayDeque<>();
        private long sequence;
        private ChunkPos center, active;
        private BrickEdits.Frame cut;
        private int offset;

        View(Consumer<Outbox.Frame> output, java.util.function.Predicate<BrickEdits.Frame> deliver) {
            this(output,deliver,false);
        }

        private final boolean reportCenter;
        private ChunkPos reported;

        View(Consumer<Outbox.Frame> output, java.util.function.Predicate<BrickEdits.Frame> deliver, boolean reportCenter) {
            this(output, deliver, reportCenter, (charge, task) -> task.run());
        }

        View(Consumer<Outbox.Frame> output, java.util.function.Predicate<BrickEdits.Frame> deliver,
             boolean reportCenter, Dispatch dispatch) {
            this.dispatch = dispatch;
            this.reportCenter = reportCenter;
            this.output = output;
            this.deliver = deliver;
        }

        private boolean near(ChunkPos p) {
            return Math.abs(center.chunkX()-p.chunkX()) <= RADIUS && Math.abs(center.chunkZ()-p.chunkZ()) <= RADIUS;
        }

        private void select(Protocol.Pose pose) {
            center = ChunkPos.fromBlock((int)Math.floor(pose.x()), 0, (int)Math.floor(pose.z()));
            dirty.clear();
            for (var p : sent.keySet()) if (!near(p)) dirty.add(p);
            for (int r = 0; r <= RADIUS; r++)
                for (int x = -r; x <= r; x++)
                    for (int z = -r; z <= r; z++) {
                        if (Math.max(Math.abs(x),Math.abs(z)) != r) continue;
                        for (int y = Terrain.MIN_Y / 16; y <= Terrain.maxY(generator) / 16; y++) {
                            var p = new ChunkPos(center.chunkX()+x, y, center.chunkZ()+z);
                            var history = index.get(p);
                            if (history != null && history.revision() != sent.getOrDefault(p,0L)) dirty.add(p);
                        }
                    }
        }

        List<Spawn> spawn(Protocol.Pose pose) {
            select(pose);
            var result = new ArrayList<Spawn>();
            int remaining = PAGE;
            for (var p : dirty) {
                var history = index.get(p);
                if (history.size() > remaining) break;
                remaining -= history.size();
                result.add(new Spawn(p, BrickEdits.Frame.snapshot(generator, history)));
                sent.put(p, history.revision());
            }
            return result;
        }

        // Freeze coordinates before queuing. The owner can select another center
        // while this notice waits behind the pages for its original view.
        private void sendCenter(int x, int z) {
            dispatch.send(256, () -> {
                var data = java.nio.ByteBuffer.allocate(9);
                data.put((byte)Protocol.CHUNK_CENTER).putInt(x).putInt(z);
                output.accept(new Outbox.Frame(ServerMetrics.Family.CHUNK_PAGE,0,false,data.array()));
            });
        }

        private void invalidateCoverage() {
            if (reportCenter && reported != null) {
                sendCenter(Integer.MAX_VALUE, Integer.MAX_VALUE);
                reported = null;
            }
        }

        void ready(Protocol.Pose pose) {
            invalidateCoverage();
            select(pose); // Includes changes between the login cut and READY.
            pump();
        }

        void move(Protocol.Pose pose) {
            if (!center.equals(ChunkPos.fromBlock((int)Math.floor(pose.x()),0,(int)Math.floor(pose.z()))))
                ready(pose);
        }

        private void change(ChunkPos p, BrickEdits.Frame frame) {
            if (!near(p)) return;
            if (outstanding.size() == WINDOW || active != null || !dirty.isEmpty()
                    || sent.getOrDefault(p,0L) != frame.base()) {
                invalidateCoverage();
                dirty.add(p);
                pump();
            } else {
                if (deliver.test(frame)) send(p, DELTA, frame, 0);
                sent.put(p, frame.revision());
            }
        }

        void acknowledge(long first, int count) throws IOException {
            // Credits replenished by pump cannot authorize earlier input.
            if (count < 1 || count > outstanding.size() || first != outstanding.getFirst().id)
                throw new IOException("Invalid chunk receipt");
            for (int i = 0; i < count; i++) outstanding.removeFirst();
            pump();
        }

        void ack(long id, boolean request) throws IOException {
            var delivery = outstanding.poll();
            if (delivery == null || id != delivery.id || request && delivery.kind != DELTA)
                throw new IOException("Invalid chunk receipt");
            // A repair is bound to one outstanding delivery. Never honor arbitrary coordinates.
            if (request && sent.containsKey(delivery.position)) {
                invalidateCoverage();
                sent.put(delivery.position,-1L);
                dirty.add(delivery.position);
            }
            pump();
        }

        private boolean catchUp(ChunkPos p) {
            var tail = recent.get(p);
            long base = sent.getOrDefault(p, -1L);
            if (tail == null || base < tail.base() || base >= tail.revision()) return false;
            var history = index.get(p);
            if (history.revision() != tail.revision() || tail.revision() - base >= history.size()) return false;
            var edits = tail.edits().subList((int)(base - tail.base()), tail.edits().size());
            var delta = BrickEdits.Frame.delta(generator, base, edits);
            if (deliver.test(delta)) send(p, DELTA, delta, 0);
            sent.put(p, delta.revision());
            return true;
        }

        private void pump() {
            while (outstanding.size() < WINDOW) {
                // Cancel a detached cut in order, before reusing its slot for a new interest area.
                if (active != null && !near(active)) {
                    send(active, FORGET, null, 0);
                    dirty.remove(active);
                    sent.remove(active);
                    active = null;
                    cut = null;
                    continue;
                }
                if (active == null) {
                    if (dirty.isEmpty()) {
                        // Ordered behind every page in the new interest area.
                        if (reportCenter && !center.equals(reported)) {
                            sendCenter(center.chunkX(), center.chunkZ());
                            reported = center;
                        }
                        return;
                    }
                    var p = dirty.iterator().next();
                    dirty.remove(p);
                    if (!near(p)) {
                        if (sent.remove(p) != null) send(p, FORGET, null, 0);
                        continue;
                    }
                    if (reportCenter && catchUp(p)) continue;
                    active = p;
                    cut = BrickEdits.Frame.snapshot(generator, index.get(p));
                    offset = 0;
                }
                int size = cut.edits().size();
                int end = Math.min(size, offset + PAGE);
                send(active, REPLACE, new BrickEdits.Frame(generator,-1,cut.revision(),
                        cut.edits().subList(offset,end)), size);
                offset = end;
                if (offset == size) {
                    sent.put(active,cut.revision());
                    if (index.get(active).revision() != cut.revision()) dirty.add(active);
                    else dirty.remove(active);
                    active = null;
                    cut = null;
                }
            }
        }

        private void send(ChunkPos p, int kind, BrickEdits.Frame frame, int total) {
            long id = ++sequence;
            int start = offset;
            var library = snapshot();
            outstanding.add(new Delivery(id,p,kind));
            dispatch.send(512L + (frame == null ? 0 : frame.edits().size() * 128L),
                    () -> encode(id,p,kind,frame,total,start,library));
        }

        private void encode(long id, ChunkPos p, int kind, BrickEdits.Frame frame, int total,
                            int offset, ModelLibrary library) {
            try {
                var bytes = new ByteArrayOutputStream();
                var out = new DataOutputStream(bytes);
                out.writeByte(Protocol.CHUNK_PAGE);
                out.writeLong(id);
                address(out,p);
                out.writeByte(kind);
                if (kind == REPLACE) {
                    out.writeInt(offset);
                    out.writeInt(total);
                }
                if (frame != null) BrickEdits.write(out,frame,library);
                output.accept(new Outbox.Frame(ServerMetrics.Family.CHUNK_PAGE,0,false,bytes.toByteArray()));
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
    }

    record Update(long id, boolean request, ChunkPos reset, List<Edit> edits) {}

    /** Reader-thread state. Only complete validated changes cross to the game thread. */
    static final class Receiver {
        private final int generator;
        private final Map<ChunkPos,Long> revisions = new HashMap<>();
        private final Set<ChunkPos> missing = new HashSet<>();
        private long sequence, revision;
        private ChunkPos active;
        private int total;
        private WorldVoxels.History staging;

        Receiver(int generator) { this.generator = generator; }

        private BrickEdits.Frame read(DataInputStream in, ModelLibrary models, ChunkPos p,
                boolean baseline, int limit) throws IOException {
            var frame = BrickEdits.read(in,generator,models,baseline,limit);
            for (var e : frame.edits()) if (!p.equals(key(e))) throw new IOException("Wrong chunk");
            return frame;
        }

        void spawn(DataInputStream in, ModelLibrary models, List<Edit> initial) throws IOException {
            int count = in.readInt();
            if (count < 0 || count > LIMIT) throw new IOException("Invalid spawn count");
            for (int i = 0; i < count; i++) {
                var p = address(in,generator);
                if (revisions.containsKey(p)) throw new IOException("Duplicate spawn chunk");
                var frame = read(in,models,p,true,PAGE-initial.size());
                WorldVoxels.History.restore(frame,generator,models);
                revisions.put(p,frame.revision());
                initial.addAll(frame.edits());
            }
        }

        boolean catchingUp() { return active != null || !missing.isEmpty(); }

        Update receive(DataInputStream in, ModelLibrary models) throws IOException {
            if (in.readLong() != ++sequence) throw new IOException("Invalid chunk delivery");
            var p = address(in,generator);
            int kind = in.readUnsignedByte();
            if (active != null && (!active.equals(p) || kind == DELTA))
                throw new IOException("Interrupted baseline");
            if (!revisions.containsKey(p) && revisions.size() >= LIMIT)
                throw new IOException("Too many chunks");
            if (kind == FORGET) {
                active = null;
                staging = null;
                revisions.remove(p);
                missing.remove(p);
                return new Update(sequence,false,p,List.of());
            }
            if (kind == DELTA) {
                var delta = read(in,models,p,false,PAGE);
                if (missing.contains(p) || delta.base() != revisions.getOrDefault(p,0L)) {
                    revisions.putIfAbsent(p,0L);
                    return new Update(sequence,missing.add(p),null,List.of());
                }
                revisions.put(p,delta.revision());
                return new Update(sequence,false,null,delta.edits());
            }
            if (kind != REPLACE) throw new IOException("Unknown chunk operation");
            int offset = in.readInt(), size = in.readInt();
            if (size < 0 || size > BrickEdits.MAX_EDITS || offset < 0 || offset > size
                    || (active == null ? offset != 0 : offset != staging.size() || total != size))
                throw new IOException("Invalid baseline page");
            int n = Math.min(PAGE,size-offset);
            var frame = read(in,models,p,true,n);
            if (frame.edits().size() != n || frame.revision() < size
                    || frame.revision() < revisions.getOrDefault(p,0L)
                    || active != null && frame.revision() != revision)
                throw new IOException("Invalid baseline revision");
            if (active == null) {
                active = p;
                total = size;
                revision = frame.revision();
                staging = new WorldVoxels.History();
            }
            for (var e : frame.edits()) WorldVoxels.remember(staging,e);
            if (staging.size() != offset + n) throw new IOException("Redundant baseline");
            if (staging.size() < total) return new Update(sequence,false,null,List.of());
            var edits = List.copyOf(staging.values());
            active = null;
            staging = null;
            revisions.put(p,revision);
            missing.remove(p);
            return new Update(sequence,false,p,edits);
        }
    }
}
