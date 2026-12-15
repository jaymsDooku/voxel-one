package dev.jayms.net;

import dev.jayms.net.model.SparseVoxelOctree;

import java.util.*;
import java.io.IOException;
import dev.jayms.net.model.ModelLibrary;

/**
 * Sparse overrides on an implicit seeded world; each block subdivides to sixteen cells per axis.
 */
public final class WorldVoxels {
    /** Ordered edit history with a cell index. Collection views are read-only. */
    public static final class History extends AbstractMap<String, Protocol.Edit> {
        private final int capacity;
        private long revision;

        public History() { this(BrickEdits.MAX_EDITS); }

        History(int capacity) {
            if (capacity < 1 || capacity > BrickEdits.MAX_EDITS) throw new IllegalArgumentException();
            this.capacity = capacity;
        }

        public boolean canRemember(Protocol.Edit edit) {
            if (revision >= BrickEdits.MAX_REVISION) return false;
            if (size() < capacity || containsKey(edit.key())) return true;
            var keys = cells.get(edit.cellKey());
            if (edit.depth() < 4 && keys != null)
                for (var key : keys) if (covered(ordered.get(key), edit)) return true;
            return false;
        }

        /** Every prefix must fit. Only project touched blocks when worst-case growth won't fit. */
        public boolean canRememberAll(List<Protocol.Edit> batch) {
            if (batch.size() > BrickEdits.MAX_REVISION - revision) return false;
            if (batch.size() <= capacity - size()) return true;
            var projected = new History();
            int untouched = size();
            for (var edit : batch) {
                String cell = edit.cellKey();
                if (!projected.cells.containsKey(cell)) {
                    var keys = cells.get(cell);
                    if (keys != null) {
                        untouched -= keys.size();
                        for (var key : keys) projected.insert(key, ordered.get(key));
                    }
                }
                projected.replaceCovered(edit);
                if (untouched + projected.size() > capacity) return false;
            }
            return true;
        }

        public long revision() { return revision; }

        public static History restore(BrickEdits.Frame baseline, int generator, ModelLibrary models)
                throws IOException {
            if (baseline.generator() != generator) throw new IOException("Brick generator mismatch");
            new BrickEdits.Cursor(baseline);
            var result = new History();
            for (var e : baseline.edits()) {
                BrickEdits.validate(e, generator, models);
                result.remember(e);
            }
            if (result.size() != baseline.edits().size()) throw new IOException("Redundant brick snapshot");
            result.revision = baseline.revision();
            return result;
        }

        /** A local override transaction. No inventory, simulation or implicit terrain changes. */
        public Undo applyBatch(BrickEdits.Frame delta, int generator, ModelLibrary models) throws IOException {
            if (delta.generator() != generator || delta.base() != revision || delta.edits().isEmpty()
                    || delta.edits().size() > BrickEdits.BATCH || delta.revision() - revision != delta.edits().size()
                    || delta.revision() > BrickEdits.MAX_REVISION)
                throw new IOException("Invalid brick edit revision or batch size");
            var touched = new HashSet<String>();
            var prior = new ArrayList<Protocol.Edit>();
            for (var e : delta.edits()) {
                BrickEdits.validate(e, generator, models);
                if (!touched.add(e.cellKey())) continue;
                var keys = cells.get(e.cellKey());
                if (keys == null) continue;
                if (prior.size() + keys.size() > BrickEdits.BATCH) throw new IOException("Undo limit exceeded");
                for (String key : keys) prior.add(ordered.get(key));
            }
            if (!canRememberAll(delta.edits()))
                throw new IOException("World edit limit exceeded");
            delta.edits().forEach(this::remember);
            return new Undo(revision, touched, prior);
        }

        public final class Undo {
            private final long expected;
            private final Set<String> touched;
            private final List<Protocol.Edit> prior;

            private Undo(long expected, Set<String> touched, List<Protocol.Edit> prior) {
                this.expected = expected;
                this.touched = touched;
                this.prior = prior;
            }

            public void restore() throws IOException {
                if (revision != expected) throw new IOException("Stale brick undo");
                // The unchanged revision guarantees the prior count fit this same capacity.
                if (revision >= BrickEdits.MAX_REVISION) throw new IOException("World revision limit exceeded");
                for (String cell : touched) {
                    var keys = cells.remove(cell);
                    if (keys != null) keys.forEach(ordered::remove);
                }
                for (var edit : prior) insert(edit.key(), edit);
                revision++;
            }
        }

        private final Map<String, Protocol.Edit> ordered = new LinkedHashMap<>();
        private final Map<String, Set<String>> cells = new HashMap<>();
        @Override public Set<Entry<String, Protocol.Edit>> entrySet() {
            return Collections.unmodifiableMap(ordered).entrySet();
        }
        @Override public Protocol.Edit get(Object key) { return ordered.get(key); }
        @Override public int size() { return ordered.size(); }
        @Override public boolean containsKey(Object key) { return ordered.containsKey(key); }
        @Override public Protocol.Edit put(String key, Protocol.Edit edit) {
            if (!key.equals(edit.key())) throw new IllegalArgumentException("Edit key mismatch");
            if (size() >= capacity && !containsKey(key)) throw new IllegalStateException("World edit limit exceeded");
            advance();
            return insert(key, edit);
        }
        private Protocol.Edit insert(String key, Protocol.Edit edit) {
            cells.computeIfAbsent(edit.cellKey(), k -> new LinkedHashSet<>()).add(key);
            return ordered.put(key,edit);
        }
        @Override public Protocol.Edit remove(Object key) {
            if (containsKey(key)) advance();
            return discard(key);
        }
        private Protocol.Edit discard(Object key) {
            var old = ordered.remove(key);
            if (old != null) {
                var keys = cells.get(old.cellKey()); keys.remove(key);
                if (keys.isEmpty()) cells.remove(old.cellKey());
            }
            return old;
        }
        @Override public void clear() { if (!ordered.isEmpty()) advance(); ordered.clear(); cells.clear(); }
        private void advance() {
            if (revision >= BrickEdits.MAX_REVISION) throw new IllegalStateException("World revision limit exceeded");
            revision++;
        }
        private void remember(Protocol.Edit edit) {
            if (!canRemember(edit)) throw new IllegalStateException("World edit limit exceeded");
            advance();
            replaceCovered(edit);
        }
        private void replaceCovered(Protocol.Edit edit) {
            var keys = cells.get(edit.cellKey());
            if (edit.depth() == 4) discard(edit.key());
            else if (keys != null) for (var key : List.copyOf(keys)) {
                var old = ordered.get(key);
                if (covered(old,edit)) discard(key);
            }
            insert(edit.key(),edit);
        }
    }
    public static final int RESOLUTION = 16;
    private static final int[] COLORS = new int[Blocks.PARTIAL];

    static {
        for (int i = 1; i < COLORS.length; i++) {
            if (!Blocks.valid(i)) continue;
            float[] c = Blocks.color(i);
            COLORS[i] =
                    0xff000000
                            | Math.round(c[0] * 255) << 16
                            | Math.round(c[1] * 255) << 8
                            | Math.round(c[2] * 255);
        }
    }

    public static int color(int type) {
        return type == 0 || Blocks.isModel(type) ? 0 : COLORS[type];
    }

    private final Terrain terrain;
    private final Map<String, SparseVoxelOctree> cells = new HashMap<>();

    public WorldVoxels(Terrain terrain) {
        this.terrain = terrain;
    }

    public static int encode(int type) {
        return type == 0 ? 0 : type == Blocks.LED ? 0xfeffffff : 0xff000000 | type;
    }

    public static int encode(Protocol.Edit edit) {
        return Blocks.material(edit.type()) == Blocks.LED
                ? 0xfe000000 | edit.color()
                : encode(Blocks.material(edit.type()));
    }

    public static int lightColor(int value) {
        return value >>> 24 == 254 ? value & 0xffffff : 0xffffff;
    }

    public static int surfaceColor(int value) {
        return decode(value) == Blocks.LED ? 0xff000000 | lightColor(value) : color(decode(value));
    }

    public static int decode(int value) {
        return value == -1 ? Blocks.PARTIAL : value >>> 24 == 254 ? Blocks.LED : value & 255;
    }

    public void clear(){cells.clear();}

    public void clearCells(Collection<String> keys) {
        keys.forEach(cells::remove);
    }

    /** For lightweight consumers without a separate edited-cell index. */
    public void clearChunk(dev.jayms.ChunkPos p) {
        for (int x=0; x<16; x++)
            for (int y=0; y<16; y++)
                for (int z=0; z<16; z++)
                    cells.remove((p.chunkX()*16+x)+","+(p.chunkY()*16+y)+","+(p.chunkZ()*16+z));
    }

    public SparseVoxelOctree cell(int x, int y, int z) {
        var existing = cells.get(x + "," + y + "," + z);
        if (existing != null) return existing;
        var tree = new SparseVoxelOctree(16);
        terrain.cell(x,y,z).fill(tree,0,0,0);
        return tree;
    }

    public int type(int x, int y, int z) {
        var existing = cells.get(x + "," + y + "," + z);
        return existing == null ? terrain.block(x, y, z) : decode(existing.uniform(0, 0, 0, 16));
    }

    public int region(Protocol.Edit edit) {
        int side = 16 >> edit.depth();
        int material =
                decode(
                        cell(edit.x(), edit.y(), edit.z())
                                .uniform(
                                        edit.ix() * side,
                                        edit.iy() * side,
                                        edit.iz() * side,
                                        side));
        return material == Blocks.PARTIAL || material == 0
                ? material
                : !Blocks.subdividable(material, terrain.version) && edit.depth() > 0
                        ? Blocks.PARTIAL
                        : Blocks.piece(material, edit.depth());
    }

    public void apply(Protocol.Edit edit) {
        var tree = cell(edit.x(), edit.y(), edit.z()).copy();
        int side = 16 >> edit.depth(),
                x = edit.ix() * side,
                y = edit.iy() * side,
                z = edit.iz() * side;
        tree.fill(x, y, z, x + side, y + side, z + side, encode(edit));
        cells.put(edit.cellKey(), tree);
    }

    /** Preserve replay order and remove overrides fully covered by the new region. */
    public static void remember(Map<String, Protocol.Edit> history, Protocol.Edit edit) {
        if (history instanceof History indexed) { indexed.remember(edit); return; }
        history.entrySet()
                .removeIf(
                        e -> {
                            var old = e.getValue();
                            return old.cellKey().equals(edit.cellKey()) && covered(old,edit);
                        });
        history.put(edit.key(), edit);
    }
    private static boolean covered(Protocol.Edit old, Protocol.Edit edit) {
        return old.minX() >= edit.minX() && old.minY() >= edit.minY() && old.minZ() >= edit.minZ()
                && old.minX()+old.size() <= edit.minX()+edit.size()
                && old.minY()+old.size() <= edit.minY()+edit.size()
                && old.minZ()+old.size() <= edit.minZ()+edit.size();
    }
}
