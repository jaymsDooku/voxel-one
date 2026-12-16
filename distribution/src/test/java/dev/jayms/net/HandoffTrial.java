package dev.jayms.net;

import dev.jayms.ChunkPos;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** One transferable group. Only the test driver executes commands, between simulation ticks. */
final class HandoffTrial {
    record Region(int x, int z) {
        static Region at(double x, double z) {
            var cell = ChunkPos.fromBlock((int)Math.floor(x), 0, (int)Math.floor(z));
            return new Region(Math.floorDiv(cell.chunkX(), 8), Math.floorDiv(cell.chunkZ(), 8));
        }
    }
    record Lease(Region owner, long epoch, long tick) {}
    record Snapshot(Lease lease, Map<String,String> payloads) {
        Snapshot { payloads = Map.copyOf(payloads); }
    }
    record Transfer(long id, Lease from, Region to, long tick, Map<String,String> payloads) {
        Transfer { payloads = Map.copyOf(payloads); }
        Lease target() { return new Lease(to, Math.incrementExact(from.epoch), tick); }
    }
    enum Stage { FROZEN, STAGED, SWITCHED, REFRESHED, ACK }
    interface Hook { void after(Stage stage) throws IOException; }

    private Snapshot current;
    private final Map<Region,Snapshot> neighbors = new HashMap<>();
    private final Map<Long,Transfer> receipts = new HashMap<>();
    private DurableStore store;
    private boolean frozen;

    HandoffTrial(Snapshot initial) {
        current = initial;
        refresh();
    }

    static HandoffTrial create(Path file, MultiplayerServer.Streams streams, Snapshot initial) throws IOException {
        var trial = new HandoffTrial(initial);
        trial.store = new DurableStore(file, streams);
        if (Files.exists(file)) throw new FileAlreadyExistsException(file.toString());
        trial.persist(initial, null);
        return trial;
    }

    static HandoffTrial reopen(Path file, MultiplayerServer.Streams streams) throws IOException {
        var store = new DurableStore(file, streams);
        try (var in = new DataInputStream(Files.newInputStream(file));
             var log = new DataInputStream(Files.newInputStream(Path.of(file + ".city")))) {
            var lease = readLease(in);
            var payloads = readPayloads(in);
            var trial = new HandoffTrial(new Snapshot(lease, payloads));
            trial.store = store;
            for (int n = log.readInt(); n > 0; n--) {
                var request = new Transfer(log.readLong(), readLease(log),
                        new Region(log.readInt(), log.readInt()), log.readLong(), readPayloads(log));
                trial.receipts.put(request.id, request);
            }
            return trial;
        }
    }

    Snapshot current() { return current; }
    Snapshot neighbor(Region region) { return neighbors.get(region); }

    private void refresh() {
        neighbors.clear();
        var center = current.lease.owner;
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                if (dx != 0 || dz != 0)
                    neighbors.put(new Region(center.x + dx, center.z + dz), current);
    }

    // There is no region-local balance or voxel writer. All trial effects go through this gate.
    boolean apply(Lease token, long tick, String key, Consumer<String> effect) {
        if (frozen || !current.lease.equals(token) || tick != current.lease.tick
                || !current.payloads.containsKey(key)) return false;
        effect.accept(current.payloads.get(key));
        return true;
    }

    Lease transfer(Transfer request, Hook hook) throws IOException {
        var previous = receipts.get(request.id);
        if (previous != null) {
            if (!previous.equals(request)) throw new IllegalArgumentException("Conflicting transfer");
            return previous.target();
        }
        if (frozen || !request.from.equals(current.lease) || request.tick <= current.lease.tick
                || !request.payloads.keySet().equals(current.payloads.keySet())
                || !neighbors.containsKey(request.to)) throw new IllegalArgumentException("Invalid cutover");
        frozen = true; // Any interruption abandons this instance until recovery.
        hook.after(Stage.FROZEN);
        var next = new Snapshot(request.target(), request.payloads);
        hook.after(Stage.STAGED);
        if (store != null) persist(next, request);
        current = next;
        receipts.put(request.id, request);
        hook.after(Stage.SWITCHED);
        refresh();
        hook.after(Stage.REFRESHED);
        frozen = false;
        hook.after(Stage.ACK);
        return next.lease;
    }

    private static Map<String,String> readPayloads(DataInputStream in) throws IOException {
        var payloads = new HashMap<String,String>();
        for (int n = in.readInt(); n > 0; n--) payloads.put(in.readUTF(), in.readUTF());
        return payloads;
    }

    private static void writePayloads(DataOutputStream out, Map<String,String> payloads) throws IOException {
        out.writeInt(payloads.size());
        for (var entry : payloads.entrySet()) {
            out.writeUTF(entry.getKey());
            out.writeUTF(entry.getValue());
        }
    }

    private static Lease readLease(DataInputStream in) throws IOException {
        return new Lease(new Region(in.readInt(), in.readInt()), in.readLong(), in.readLong());
    }

    private static void writeLease(DataOutputStream out, Lease lease) throws IOException {
        out.writeInt(lease.owner.x);
        out.writeInt(lease.owner.z);
        out.writeLong(lease.epoch);
        out.writeLong(lease.tick);
    }

    // Two test-only images share the redo slot. Never point these at a game save.
    private void persist(Snapshot next, Transfer request) throws IOException {
        var log = new ArrayList<>(receipts.values());
        if (request != null) log.add(request);
        store.commit(UUID.randomUUID(), false, (image, history) -> {
            try (var out = new DataOutputStream(Files.newOutputStream(image));
                 var records = new DataOutputStream(Files.newOutputStream(history))) {
                writeLease(out, next.lease);
                writePayloads(out, next.payloads);
                records.writeInt(log.size());
                for (var transfer : log) {
                    records.writeLong(transfer.id);
                    writeLease(records, transfer.from);
                    records.writeInt(transfer.to.x);
                    records.writeInt(transfer.to.z);
                    records.writeLong(transfer.tick);
                    writePayloads(records, transfer.payloads);
                }
            }
        });
    }
}
