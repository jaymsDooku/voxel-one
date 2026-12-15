package dev.jayms.physics;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.World;
import dev.jayms.physics.VoxelStructures.Cell;
import java.util.*;

/** Incremental support classification over the explicitly registered cells of one scene. */
final class StructuralIndex {
    private static final Comparator<Cell> ORDER = Comparator.comparingInt(Cell::x)
            .thenComparingInt(Cell::y).thenComparingInt(Cell::z);

    private final World world;
    private final boolean streamed;
    private final Set<Cell> cells, foundations;
    private final NavigableSet<Cell> seeds = new TreeSet<>(ORDER);
    private final Map<Cell, Component> owner = new HashMap<>();
    private final Map<ChunkPos, Set<Component>> watchers = new HashMap<>();
    private final Map<ChunkPos, Chunk> ready = new HashMap<>();
    private final Map<ChunkPos, Integer> missing = new HashMap<>();
    private int deferred;
    private long overruns;
    private Search search;

    // Component identity, not value equality, distinguishes disconnected regions
    // that depend on the same boundary. Invalid labels are replaced as BFS visits them.
    private static final class Component {
        final Cell first;
        final Set<ChunkPos> dependencies;
        final Set<ChunkPos> unknown;
        boolean invalid;

        Component(Search search) {
            first = search.seen.first();
            dependencies = search.dependencies;
            unknown = search.unknown;
        }
    }

    private static final class Search {
        final NavigableSet<Cell> seen = new TreeSet<>(ORDER);
        final ArrayDeque<Cell> frontier = new ArrayDeque<>();
        final Set<ChunkPos> dependencies = new HashSet<>(), unknown = new HashSet<>();
        boolean supported;

        void enqueue(Cell cell) {
            if (seen.add(cell)) frontier.add(cell);
        }
    }

    StructuralIndex(World world, boolean streamed, Set<Cell> cells, Set<Cell> foundations) {
        this.world = world;
        this.streamed = streamed;
        this.cells = cells;
        this.foundations = foundations;
    }

    void changed(Cell cell) {
        // After a cut every surviving branch has at least one neighbor of the cut.
        mark(cell);
        for (var adjacent : VoxelStructures.neighbors(cell)) mark(adjacent);
    }

    private void mark(Cell cell) {
        if (search != null && search.seen.contains(cell)) search = null;
        invalidate(owner.remove(cell));
        if (cells.contains(cell)) seeds.add(cell);
        else seeds.remove(cell);
    }

    private void invalidate(Component component) {
        if (component == null || component.invalid) return;
        component.invalid = true;
        if (!component.unknown.isEmpty()) deferred--;
        for (var chunk : component.unknown)
            missing.compute(chunk, (k, n) -> n == 1 ? null : n - 1);
        for (var chunk : component.dependencies) {
            var labels = watchers.get(chunk);
            labels.remove(component);
            if (labels.isEmpty()) watchers.remove(chunk);
        }
    }

    private Chunk resident(ChunkPos pos) {
        if (!world.isLoaded(pos.chunkX() * Chunk.WIDTH, pos.chunkY() * Chunk.HEIGHT,
                pos.chunkZ() * Chunk.LENGTH)) return null;
        return world.getLoadedChunks().get(pos);
    }

    void setReady(ChunkPos pos, boolean available) {
        if (!streamed) throw new IllegalStateException("Isolated scene has no streamed boundaries");
        var current = available ? resident(pos) : null;
        if (available && current == null) throw new IllegalStateException("Structural chunk is not loaded");
        if (ready.get(pos) == current) return;
        if (available) ready.put(pos, current);
        else ready.remove(pos);
        if (search != null && search.dependencies.contains(pos)) search = null;
        for (var label : List.copyOf(watchers.getOrDefault(pos, Set.of()))) {
            seeds.add(label.first);
            invalidate(label);
        }
    }

    /** Read-only boundary check for load analysis, including unacknowledged reloads. */
    boolean known(Cell cell) {
        if (!streamed) return true;
        var pos = ChunkPos.fromBlock(cell.x(), cell.y(), cell.z());
        return ready.containsKey(pos) && ready.get(pos) == resident(pos);
    }

    private void dependOn(Cell c) {
        var pos = ChunkPos.fromBlock(c.x(), c.y(), c.z());
        if (search.dependencies.add(pos) && !ready.containsKey(pos)) search.unknown.add(pos);
    }

    List<List<Cell>> scan(int budget) {
        if (budget < 1) throw new IllegalArgumentException("Positive cell budget required");
        // Readiness belongs to a particular chunk instance. Even an unload and
        // reload between calls must be acknowledged by the structure owner.
        if (streamed) for (var pos : List.copyOf(ready.keySet()))
            if (resident(pos) != ready.get(pos)) setReady(pos, false);

        int visited = 0;
        var detached = new ArrayList<List<Cell>>();
        while (!seeds.isEmpty() && visited < budget) {
            if (search == null) {
                search = new Search();
                search.enqueue(seeds.first());
            }
            var cell = search.frontier.remove();
            visited++;
            search.supported |= foundations.contains(cell);
            if (streamed) dependOn(cell);
            for (var adjacent : VoxelStructures.neighbors(cell)) {
                if (streamed) dependOn(adjacent);
                if (cells.contains(adjacent)) search.enqueue(adjacent);
            }
            if (search.frontier.isEmpty()) {
                complete(detached);
                search = null;
            }
        }
        if (!seeds.isEmpty()) overruns++;
        var unknown = new HashSet<>(missing.keySet());
        if (search != null) unknown.addAll(search.unknown);
        report = new Destruction.Scan(visited, !seeds.isEmpty(), overruns, seeds.size(), deferred, Set.copyOf(unknown));
        detached.sort(Comparator.comparing(group -> group.get(0), ORDER));
        return detached;
    }

    private void complete(List<List<Cell>> detached) {
        // Seeds stay live until completion, so invalidating a partial search
        // never loses pending work and no partial debris can be published.
        for (var cell : search.seen) {
            seeds.remove(cell);
            invalidate(owner.remove(cell));
        }
        if (!search.supported && search.unknown.isEmpty()) {
            detached.add(List.copyOf(search.seen));
            return;
        }
        var label = new Component(search);
        for (var cell : search.seen) owner.put(cell, label);
        for (var chunk : label.dependencies)
            watchers.computeIfAbsent(chunk, ignored -> new HashSet<>()).add(label);
        if (!label.unknown.isEmpty()) deferred++;
        for (var chunk : label.unknown) missing.merge(chunk, 1, Integer::sum);
    }

    private Destruction.Scan report = new Destruction.Scan(0, false, 0, 0, 0, Set.of());
    Destruction.Scan report() { return report; }
}
