package dev.jayms.net;

import dev.jayms.BlockRaycaster;
import dev.jayms.ChunkPos;
import dev.jayms.net.BridgeWire.*;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.Protocol.Pose;
import dev.jayms.player.PlayerDimensions;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.joml.Vector3f;

/** Server monitor only. One compound at a time, with an edit reservation until landing. */
final class BridgeAuthority {
    private record Receipt(Load request, Result result) {}

    private static final class Account {
        long last;
        final LinkedHashMap<Long,Receipt> recent = new LinkedHashMap<>();
    }

    private final Map<String, Account> accounts = new HashMap<>();
    private final BlockRaycaster.View world;
    private final WorldVoxels.History edits;
    private final Predicate<Edit> occupied;
    private final Consumer<List<Edit>> commit;
    private long tick, remainder, lastBody;
    private SpanLedger deck;
    private BridgeFall simulation;
    private List<Edit> landing = List.of();
    private final Set<ChunkPos> chunks = new HashSet<>();

    BridgeAuthority(BlockRaycaster.View world, WorldVoxels.History edits, Predicate<Edit> occupied,
                    Consumer<List<Edit>> commit) {
        this.world = world;
        this.edits = edits;
        this.occupied = occupied;
        this.commit = commit;
    }

    Ready ready(String name) {
        var account = accounts.get(name);
        return new Ready(tick, account == null ? 0 : account.last);
    }

    private Result denied(Load load, String message) {
        return new Result(tick, load.sequence(), 0, message);
    }

    Result request(String name, Pose pose, boolean eligible, Load load) {
        if (load.sequence() <= 0) return denied(load,"Invalid bridge sequence");
        // Never evict a high-water mark and accidentally admit a replay.
        if (accounts.size() >= 4096 && !accounts.containsKey(name)) return denied(load,"Bridge account limit");
        var account = accounts.computeIfAbsent(name, key -> new Account());
        var old = account.recent.get(load.sequence());
        if (old != null)
            return old.request.equals(load) ? old.result : denied(load,"Conflicting bridge request");
        if (load.sequence() <= account.last) return denied(load,"Stale bridge request");
        Result result;
        try {
            if (!eligible || pose.flying()) throw new IOException("Load bridges on foot in Sandbox");
            if (deck != null || lastBody == Long.MAX_VALUE) throw new IOException("Bridge operation pending");
            var eye = new Vector3f(pose.x(), pose.y() + (float)PlayerDimensions.EYE_HEIGHT, pose.z());
            double yaw = Math.toRadians(pose.yaw()), pitch = Math.toRadians(pose.pitch());
            var aim = new Vector3f((float)(Math.cos(yaw)*Math.cos(pitch)), (float)Math.sin(pitch),
                    (float)(Math.sin(yaw)*Math.cos(pitch))).normalize();
            var hit = BlockRaycaster.cast(world, eye, aim, 6);
            if (hit == null || hit.x()!=load.x() || hit.y()!=load.y() || hit.z()!=load.z())
                throw new IOException("Aim at the same visible timber within six blocks");
            var plan = BridgeFall.inspect(world, lastBody+1, hit, occupied);
            for (var e : plan.sources())
                if (!e.equals(edits.get(e.key()))) throw new IOException("Deck requires placed timber");
            var changes = new ArrayList<>(plan.removals());
            changes.addAll(plan.destinations());
            if (!edits.canRememberAll(changes)) throw new IOException("Cannot reserve bridge edits");
            var fall = new BridgeFall(plan);
            commit.accept(plan.removals());
            lastBody = plan.lastId();
            deck = plan;
            landing = plan.destinations();
            simulation = fall;
            for (var e : plan.sources())
                for (int d=0; d<=plan.fall(); d++)
                    chunks.add(ChunkPos.fromBlock(e.x(),e.y()-d,e.z()));
            result = new Result(tick, load.sequence(), lastBody, "Timber bridge overloaded");
        } catch (IOException invalid) {
            result = denied(load,invalid.getMessage());
        }
        account.last = load.sequence();
        account.recent.put(account.last,new Receipt(load,result));
        if (account.recent.size() > 32) account.recent.remove(account.recent.keySet().iterator().next());
        return result;
    }

    boolean permits(Edit edit) {
        return deck == null ? edits.canRemember(edit) : permits(List.of(edit));
    }

    boolean permits(List<Edit> batch) {
        if (deck == null) return true;
        // Reserve the entire falling column, its foundation and both seats.
        var first = deck.sources().get(0);
        var last = deck.sources().get(deck.sources().size()-1);
        int dx = Integer.signum(last.x()-first.x()), dz = Integer.signum(last.z()-first.z());
        for (var edit : batch) {
            if (edit.x()>=first.x()-dx && edit.x()<=last.x()+dx
                    && edit.z()>=first.z()-dz && edit.z()<=last.z()+dz
                    && edit.y()<=first.y()+1 && edit.y()>=first.y()-deck.fall()-1) return false;
        }
        var projected = new ArrayList<>(batch);
        projected.addAll(landing);
        return edits.canRememberAll(projected);
    }

    void advance(long nanos) {
        remainder += Math.min(nanos,1_000_000_000L) * 120;
        int steps = (int)(remainder / 1_000_000_000L);
        remainder %= 1_000_000_000L;
        tick += steps;
        if (deck == null || steps == 0) return;
        try {
            if (!BridgeFall.clear(world,deck,occupied,false)) return;
        } catch (IOException unavailable) {
            return;
        }
        for (int i=0; i<steps; i++) {
            if (simulation.advance(1f/120)) {
                commit.accept(landing);
                deck = null;
                simulation = null;
                landing = List.of();
                chunks.clear();
                break;
            }
        }
    }

    private boolean interested(Pose p) {
        var here = ChunkPos.fromBlock((int)Math.floor(p.x()), (int)Math.floor(p.y()), (int)Math.floor(p.z()));
        for (var c : chunks)
            if (Math.abs(c.chunkX()-here.chunkX())<=1 && Math.abs(c.chunkZ()-here.chunkZ())<=1
                    && Math.abs(c.chunkY()-here.chunkY())<=1) return true;
        return false;
    }

    /** A single ordered subscription. Entering interest always receives the full current pose. */
    final class Subscription {
        private long visible;
        private float offset;

        Message next(Pose pose) {
            if (deck == null || !interested(pose)) {
                if (visible == 0) return null;
                var removal = new Remove(tick, visible);
                visible = 0;
                return removal;
            }
            float dy = Math.max(-deck.fall(), Math.min(0, simulation.displacement()));
            if (visible != deck.lastId()) {
                visible = deck.lastId();
                offset = dy;
                return new Snapshot(tick,deck,dy);
            }
            if (offset == dy) return null;
            offset = dy;
            return new Delta(tick,visible,dy);
        }
    }

    // Checkpoints have no body section yet. Materialize the already reserved landing
    // into a separate save image without touching the live revision or active body.
    BrickEdits.Frame projectedLanding() {
        if (deck == null) return null;
        var destinations = new HashSet<String>();
        for (var e : landing) destinations.add(e.cellKey());
        var saved = new ArrayList<Edit>();
        for (var e : edits.values()) if (!destinations.contains(e.cellKey())) saved.add(e);
        saved.addAll(landing);
        return new BrickEdits.Frame(world.terrain().version,-1,edits.revision()+landing.size(),saved);
    }
}
