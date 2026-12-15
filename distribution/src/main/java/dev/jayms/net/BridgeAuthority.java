package dev.jayms.net;

import dev.jayms.BlockRaycaster;
import dev.jayms.ChunkPos;
import dev.jayms.net.BridgeWire.*;
import dev.jayms.net.BridgeJournal.*;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.Protocol.Pose;
import dev.jayms.player.PlayerDimensions;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import org.joml.Vector3f;

/** Server monitor only. One compound at a time, with an edit reservation until landing. */
final class BridgeAuthority {
    interface Commit {
        CompletableFuture<Boolean> apply(List<Edit> batch, boolean settling);
    }

    private static final class Account {
        long last;
        final LinkedHashMap<Long,Receipt> recent = new LinkedHashMap<>();
    }

    private final Map<String, Account> accounts = new HashMap<>();
    private final BlockRaycaster.View world;
    private final WorldVoxels.History edits;
    private final Predicate<Edit> occupied;
    private final Commit commit;
    private long tick, remainder, lastBody;
    private boolean committing, loading;
    boolean committing() { return committing; }

    boolean enteringLanding(Pose pose) {
        return committing && !loading && landing.stream().anyMatch(e -> SpatialIndex.overlaps(pose,e,world.models()));
    }

    private SpanLedger deck;
    private BridgeFall simulation;
    private List<Edit> landing = List.of();
    private final TreeMap<Long,Body> sleeping = new TreeMap<>();
    private final Map<ChunkPos,Set<Long>> chunks = new HashMap<>();

    BridgeAuthority(BlockRaycaster.View world, WorldVoxels.History edits, Predicate<Edit> occupied,
                    Commit commit) {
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

    CompletableFuture<Result> request(String name, Pose pose, boolean eligible, Load load) {
        if (committing) throw new IllegalStateException("Bridge commit in progress");
        var result = prepare(name, pose, eligible, load);
        if (!loading) return CompletableFuture.completedFuture(result);
        committing = true;
        return commit.apply(deck.removals(), false).thenApply(saved -> {
            committing = loading = false;
            if (saved) return result;
            clearMoving();
            lastBody--;
            var failure = denied(load,"Could not save bridge load");
            accounts.get(name).recent.put(load.sequence(),new Receipt(load,failure));
            return failure;
        });
    }

    private Result prepare(String name, Pose pose, boolean eligible, Load load) {
        if (load.sequence() <= 0) return denied(load,"Invalid bridge sequence");
        // Never evict a high-water mark and accidentally admit a replay.
        if (accounts.size() >= BridgeJournal.MAX_ACCOUNTS && !accounts.containsKey(name)) return denied(load,"Bridge account limit");
        var account = accounts.computeIfAbsent(name, key -> new Account());
        var old = account.recent.get(load.sequence());
        if (old != null)
            return old.request().equals(load) ? old.result() : denied(load,"Conflicting bridge request");
        if (load.sequence() <= account.last) return denied(load,"Stale bridge request");
        Result result;
        try {
            if (!eligible || pose.flying()) throw new IOException("Load bridges on foot in Sandbox");
            if (deck != null || lastBody == Long.MAX_VALUE) throw new IOException("Bridge operation pending");
            if (sleeping.size() >= BridgeJournal.MAX_BODIES) throw new IOException("Bridge body limit");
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

            lastBody = plan.lastId();
            deck = plan;
            landing = plan.destinations();
            simulation = fall;
            index(plan,false,true);
            result = new Result(tick, load.sequence(), lastBody, "Timber bridge overloaded");
        } catch (IOException invalid) {
            result = denied(load,invalid.getMessage());
        }
        account.last = load.sequence();
        account.recent.put(account.last,new Receipt(load,result));
        if (account.recent.size() > BridgeJournal.MAX_RECEIPTS)
            account.recent.remove(account.recent.keySet().iterator().next());
        loading = result.accepted();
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
        if (loading) projected.addAll(deck.removals());
        projected.addAll(landing);
        return edits.canRememberAll(projected);
    }

    void advance(long nanos) {
        if (committing) return;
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
                committing = true;
                commit.apply(landing,true).thenAccept(saved -> {
                    committing = false;
                    if (!saved) return; // retry the landed pose on the next step
                    var body = body(true);
                    clearMoving();
                    sleeping.put(body.id(),body);
                    index(body.span(),true,true);
                });
                break;
            }
        }
    }

    private void clearMoving() {
        index(deck,false,false);
        deck = null;
        simulation = null;
        landing = List.of();
    }

    private void index(SpanLedger span, boolean resting, boolean add) {
        for (var e : span.sources()) {
            for (int d=resting ? span.fall() : 0; d<=span.fall(); d++) {
                var chunk=ChunkPos.fromBlock(e.x(),e.y()-d,e.z());
                if (add) chunks.computeIfAbsent(chunk,key -> new HashSet<>()).add(span.lastId());
                else {
                    var members=chunks.get(chunk);
                    if (members!=null && members.remove(span.lastId()) && members.isEmpty()) chunks.remove(chunk);
                }
            }
        }
    }

    Set<Long> bodiesIn(ChunkPos chunk) {
        return Set.copyOf(chunks.getOrDefault(chunk,Set.of()));
    }

    private boolean interested(Pose p) {
        var here = ChunkPos.fromBlock((int)Math.floor(p.x()), (int)Math.floor(p.y()), (int)Math.floor(p.z()));
        for (int x=-1;x<=1;x++) for (int y=-1;y<=1;y++) for (int z=-1;z<=1;z++) {
            var key=new ChunkPos(here.chunkX()+x,here.chunkY()+y,here.chunkZ()+z);
            var members=chunks.get(key);
            if (members!=null && members.contains(deck.lastId())) return true;
        }
        return false;
    }

    /** A single ordered subscription. Entering interest always receives the full current pose. */
    final class Subscription {
        private long visible;
        private float offset;

        Message next(Pose pose) {
            if (committing) return null;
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
            if (offset <= dy) return null;
            offset = dy;
            return new Delta(tick,visible,dy);
        }
    }

    private Body body(boolean resting) {
        var span = new SpanLedger(deck.lastId(),deck.sources(),deck.fall(),simulation.ticks());
        return new Body(span,resting,resting ? -deck.fall() : simulation.displacement(),
                resting ? 0 : simulation.speed());
    }

    private boolean touched(Body body, Edit edit) {
        for (var e : body.span().sources())
            if (e.x()==edit.x() && e.z()==edit.z() && e.y()-body.span().fall()==edit.y()) return true;
        return false;
    }

    // Once a resting voxel is edited, the remaining material is ordinary terrain.
    void edited(Edit edit) {
        if (sleeping.isEmpty()) return;
        for (long id : bodiesIn(ChunkPos.fromBlock(edit.x(),edit.y(),edit.z()))) {
            var body = sleeping.get(id);
            if (body!=null && touched(body,edit)) {
                sleeping.remove(id);
                index(body.span(),true,false);
            }
        }
    }

    boolean hasJournal() { return !accounts.isEmpty(); }

    BridgeJournal journal(List<Edit> staged, boolean settling) {
        var bodies = new ArrayList<Body>();
        for (var body : sleeping.values())
            if (staged.stream().noneMatch(e -> touched(body,e))) bodies.add(body);
        if (deck!=null) bodies.add(body(settling));
        var history = new TreeMap<String,List<Receipt>>();
        accounts.forEach((name,account) -> history.put(name,List.copyOf(account.recent.values())));
        return new BridgeJournal(edits.revision()+staged.size(),tick,remainder,lastBody,bodies,history);
    }

    void restore(BridgeJournal state) throws IOException {
        tick=state.tick();
        remainder=state.remainder();
        lastBody=state.lastBody();
        var occupiedCells = new HashSet<String>();
        for (var body : state.bodies()) {
            var span=body.span();
            if (body.sleeping()) {
                for (var e : span.destinations())
                    if (!occupiedCells.add(e.cellKey()) || !e.equals(edits.get(e.key()))
                            || world.getBlock(e.x(),e.y(),e.z())!=e.type())
                        throw new IOException("Resting bridge does not match terrain");
                sleeping.put(body.id(),body);
            } else {
                for (var e : span.removals())
                    if (!e.equals(edits.get(e.key()))) throw new IOException("Missing bridge removal");
                landing=span.destinations();
                var first=span.sources().get(0);
                var last=span.sources().get(span.sources().size()-1);
                int dx=Integer.signum(last.x()-first.x()), dz=Integer.signum(last.z()-first.z());
                if (world.getBlock(first.x()-dx,first.y(),first.z()-dz)!=Blocks.STONE
                        || world.getBlock(last.x()+dx,last.y(),last.z()+dz)!=Blocks.STONE
                        || !edits.canRememberAll(landing) || !BridgeFall.clear(world,span,e -> false,false))
                    throw new IOException("Invalid bridge landing");
                simulation=new BridgeFall(span);
                if (Float.compare(simulation.displacement(),body.dy())!=0
                        || Float.compare(simulation.speed(),body.speed())!=0)
                    throw new IOException("Inconsistent bridge pose");
                deck=new SpanLedger(span.lastId(),span.sources(),span.fall(),0);
            }
            index(span,body.sleeping(),true);
        }
        for (var entry : state.accounts().entrySet()) {
            var account=new Account();
            for (var receipt : entry.getValue()) {
                account.last=receipt.request().sequence();
                account.recent.put(account.last,receipt);
            }
            accounts.put(entry.getKey(),account);
        }
    }
}
