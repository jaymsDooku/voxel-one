package dev.jayms.net;

import dev.jayms.net.model.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Offline survival state uses the same stack rules and terrain as multiplayer. */
public class SurvivalWorld {
    public ModelLibrary models = new ModelLibrary();
    public Inventory inventory = new Inventory();
    public int health = 20;
    public final Map<Integer, ItemDrop> drops = new LinkedHashMap<>();
    public final WorldVoxels.History edits;
    public final long seed;
    public final int generatorVersion;
    private SpanLedger span = SpanLedger.EMPTY;
    public final SpanLedger span() { return span; }

    private int nextDrop;
    private float fallTop;
    private final Path save;

    public SurvivalWorld(Path save, long requestedSeed) throws IOException {
        this(save, requestedSeed, Terrain.CURRENT_VERSION);
    }

    public SurvivalWorld(Path save, long requestedSeed, int requestedGenerator) throws IOException {
        this.save = save;
        var loaded = new WorldVoxels.History();
        long worldSeed = requestedSeed;
        int generator = requestedGenerator;
        if (Files.exists(save))
            try (var in = new DataInputStream(Files.newInputStream(save))) {
                int version = in.readInt();
                if (version < 3 || version > 10)
                    throw new IOException("Invalid offline world");
                worldSeed = in.readLong();
                generator = version >= 7 ? in.readInt() : Terrain.LEGACY_VERSION;
                try {
                    Terrain.maxY(generator);
                } catch (IllegalArgumentException e) {
                    throw new IOException("Unsupported terrain generator", e);
                }
                if (version >= 4) models = ModelLibrary.read(in);
                inventory = Inventory.read(in,version>=8);
                health = in.readUnsignedByte();
                if (health > 20) throw new IOException("Invalid saved health");
                if (version >= 9) {
                    loaded = WorldVoxels.History.restore(BrickEdits.read(in, generator, models, true), generator, models);
                } else {
                    int n = in.readInt();
                    if (n < 0 || n > 2000000) throw new IOException("Invalid world");
                    for (int i = 0; i < n; i++) {
                        var e =
                                version >= 6
                                        ? Protocol.Edit.read(in)
                                        : version == 5
                                                ? Protocol.Edit.readV7(in)
                                                : Protocol.Edit.readLegacy(in);
                        if (!e.validFor(generator)) throw new IOException("Invalid edit");
                        WorldVoxels.remember(loaded, e);
                    }
                }
                int n = in.readInt();
                if (n < 0 || n > 100000) throw new IOException("Invalid drops");
                for (int i = 0; i < n; i++) {
                    ItemDrop d = ItemDrop.read(in,version>=8);
                    drops.put(d.id(), d);
                    nextDrop = Math.max(nextDrop, d.id());
                }
                if (version == 10) span = SpanLedger.read(in, generator, loaded);
                if (version >= 9 && in.read() != -1) throw new IOException("Trailing offline save data");
            }
        edits = loaded;
        Terrain.maxY(generator);
        seed = worldSeed;
        generatorVersion = generator;
    }

    public String createModel(ModelDefinition definition) throws IOException {
        int existing = models.find(definition), id = existing < 0 ? models.nextId() : existing;
        if (!inventory.hasSpace(id))
            throw new IOException("Inventory full: make an empty slot first");
        var model = models.register(definition, "offline");
        inventory.add(model.id(), 1);
        return "Created "
                + model.definition().name()
                + ". Close the editor and select its hotbar slot to place it.";
    }

    /** Owner-only relocation: no item generation or inventory consumption. */
    protected final void relocate(dev.jayms.World world, SpanLedger next) throws IOException {
        List<Protocol.Edit> batch;
        if (!span.pending() && next.pending() && next.lastId() == span.lastId() + 1 && next.ticks() == 0) {
            batch = next.removals();
            var both = new ArrayList<>(batch);
            both.addAll(next.destinations());
            if (!edits.canRememberAll(both)) throw new IOException("Insufficient edit history");
            for (var e : next.sources())
                if (!e.equals(edits.get(e.key())) || !world.isLoaded(e.x(), e.y(), e.z())
                        || world.getBlock(e.x(), e.y(), e.z()) != e.type())
                    throw new IOException("Deck changed");
        } else if (span.pending() && !next.pending() && next.lastId() == span.lastId()) {
            batch = span.destinations();
        } else throw new IOException("Stale bridge command");
        for (var e : (next.pending() ? next : span).destinations()) {
            if (!e.validFor(generatorVersion) || !world.isLoaded(e.x(), e.y(), e.z())
                    || world.getBlock(e.x(), e.y(), e.z()) != Blocks.AIR)
                throw new IOException("Landing blocked");
        }
        // A permanent game-thread move needs no editor undo snapshot. An empty
        // landing can have thousands of old fractional AIR keys per cell.
        // Validate every edit and every prefix before committing either view.
        for (var e : batch) BrickEdits.validate(e, generatorVersion, models);
        if (!edits.canRememberAll(batch)) throw new IOException("Insufficient edit history");
        for (var e : batch) WorldVoxels.remember(edits, e);
        for (var e : batch) world.apply(e);
        span = next;
    }

    protected final void spanProgress(int ticks) {
        span = new SpanLedger(span.lastId(), span.sources(), span.fall(), ticks);
    }

    public boolean edit(Protocol.Edit e, int old, int slot) {
        if (span.pending()) {
            if (span.sources().stream().anyMatch(cell -> cell.cellKey().equals(e.cellKey()))) return false;
            // Keep room for the final write even if unrelated mining continues during the fall.
            var reserve = new ArrayList<Protocol.Edit>();
            reserve.add(e);
            reserve.addAll(span.destinations());
            if (!edits.canRememberAll(reserve)) return false;
        }
        if (!e.validFor(generatorVersion) || !models.has(e.type()) || !edits.canRemember(e)) return false;
        if (e.type() == 0) {
            if (old == 0 || old == Blocks.PARTIAL) return false;
            ItemDrop d =
                    new ItemDrop(
                            ++nextDrop,
                            old,
                            1,
                            e.minX() + e.size() / 2,
                            e.minY() + .35f,
                            e.minZ() + e.size() / 2);
            drops.put(d.id(), d);
        } else if (!inventory.take(slot, e.type())) return false;
        WorldVoxels.remember(edits, e);
        return true;
    }

    public String craft(int recipe, Protocol.Pose pose) { return craft(recipe,1,pose); }

    public String craft(int recipe,int quantity,Protocol.Pose pose) {
        if (!pose.validFor(generatorVersion)) return "Invalid craft position.";
        var result=Crafting.prepare(inventory,recipe,quantity,Crafting.MAX_DROPS-drops.size());
        if(!result.accepted()) return result.message();
        int needed=Crafting.dropSlots(result.output(),result.excess());
        if(nextDrop>Integer.MAX_VALUE-needed) return "Ground item IDs exhausted.";
        List<ItemDrop> prepared=new ArrayList<>();
        int excess=result.excess();
        for(int i=1;excess>0;i++) {
            int n=Math.min(excess,Items.stackLimit(result.output()));
            prepared.add(new ItemDrop(nextDrop+i,result.output(),n,pose.x()+.4f,pose.y()+.35f,pose.z()));
            excess-=n;
        }
        inventory=result.inventory();
        for(var d:prepared) drops.put(d.id(),d);
        nextDrop+=needed;
        return result.message();
    }

    public String drop(int slot,Protocol.Pose pose) {
        if(!pose.validFor(generatorVersion)||slot<0||slot>=Inventory.HOTBAR||inventory.count(slot)==0) return "Nothing to drop.";
        if(drops.size()>=Crafting.MAX_DROPS||nextDrop==Integer.MAX_VALUE) return "Too many ground items.";
        int type=inventory.type(slot);
        // Land beyond automatic pickup range; walk towards the item to collect it.
        var d=new ItemDrop(nextDrop+1,type,1,Items.dropX(pose.x()),pose.y()+.35f,pose.z());
        if(!inventory.take(slot,type)) return "Inventory changed.";
        nextDrop++; drops.put(d.id(),d);
        return "Dropped "+Items.name(type)+".";
    }

    public boolean tick(
            Protocol.Pose pose,
            boolean grounded,
            float dt,
            java.util.function.ToIntFunction<Protocol.Edit> block) {
        if (pose.flying()) fallTop = pose.y();
        else {
            fallTop = Math.max(fallTop, pose.y());
            if (grounded) {
                health =
                        Math.max(0, health - Math.max(0, (int) Math.floor(fallTop - pose.y() - 3)));
                fallTop = pose.y();
            }
        }
        var it = drops.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            var d = e.getValue();
            float y = d.y();
            if (block.applyAsInt(
                            new Protocol.Edit(
                                    (int) Math.floor(d.x()),
                                    (int) Math.floor(y - .3),
                                    (int) Math.floor(d.z()),
                                    0))
                    == 0) y = Math.max(Terrain.MIN_Y + .3f, y - Math.min(dt, .1f) * 3);
            int count = d.count();
            if (Math.pow(d.x() - pose.x(), 2)
                            + Math.pow(y - pose.y() - .7, 2)
                            + Math.pow(d.z() - pose.z(), 2)
                    <= 4) count = inventory.add(d.type(), count);
            if (count == 0) it.remove();
            else e.setValue(new ItemDrop(d.id(), d.type(), count, d.x(), y, d.z()));
        }
        if (health == 0) {
            health = 20;
            fallTop = 0;
            return true;
        }
        return false;
    }

    public void save() throws IOException {
        Files.createDirectories(save.toAbsolutePath().getParent());
        Path temp = save.resolveSibling(save.getFileName() + ".tmp");
        try (var out = new DataOutputStream(Files.newOutputStream(temp))) {
            boolean bricks = edits.revision() != 0 || span.lastId() != 0;
            out.writeInt(span.lastId() != 0 ? 10 : bricks ? 9 : 8);
            out.writeLong(seed);
            out.writeInt(generatorVersion);
            models.write(out);
            inventory.write(out);
            out.writeByte(health);
            if (bricks) BrickEdits.write(out, BrickEdits.Frame.snapshot(generatorVersion, edits), models);
            else out.writeInt(0);
            out.writeInt(drops.size());
            for (var d : drops.values()) d.write(out);
            if (span.lastId() != 0) span.write(out);
        }
        try {
            Files.move(
                    temp,
                    save,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, save, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
