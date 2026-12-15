package dev.jayms.physics;

import dev.jayms.physics.VoxelStructures.Cell;
import java.util.*;
import java.util.function.Predicate;
import org.joml.Vector3d;
import org.joml.Vector3f;

/** Static centre-line beam approximation for the registered six-face lattice. */
public final class StructuralLoads {
    public enum Mode { COMPRESSION, TENSION, SHEAR, BENDING }
    public record Demand(Cell cell, Mode mode, double stressPa, double limitPa) {
        public double utilization() { return stressPa / limitPa; }
    }
    public record Reaction(double xN, double yN, double zN) {}
    public record Report(List<Demand> demands, Map<Cell, Reaction> reactions, Set<Cell> deferred) {
        public Report {
            demands = List.copyOf(demands);
            reactions = Map.copyOf(reactions);
            deferred = Set.copyOf(deferred);
        }

        /** Largest load/limit ratio first. Exact ties use coordinates then mode. */
        public Optional<Demand> failure() {
            return demands.stream().filter(d -> d.utilization() > 1).min(
                    Comparator.comparingDouble(Demand::utilization).reversed()
                            .thenComparing(Demand::cell, ORDER).thenComparing(Demand::mode));
        }
    }

    private static final Comparator<Cell> ORDER = Comparator.comparingInt(Cell::x)
            .thenComparingInt(Cell::y).thenComparingInt(Cell::z);
    private final Map<Cell, VoxelCompound.Cell> cells;
    private final Map<Cell, Load> loads = new HashMap<>();
    private final List<Demand> demands = new ArrayList<>();
    private final Map<Cell, Reaction> reactions = new HashMap<>();

    private static final class Load {
        final Vector3d force = new Vector3d(), moment = new Vector3d();

        // Shift the reference point before combining two resultants.
        void add(Load other, Vector3d arm) {
            moment.add(other.moment).add(arm.cross(other.force));
            force.add(other.force);
        }
    }

    private StructuralLoads(Map<Cell, VoxelCompound.Cell> cells) {
        this.cells = cells;
    }

    static Report analyze(Map<Cell, VoxelCompound.Cell> cells, Set<Cell> foundations, Predicate<Cell> known,
                          Vector3f gravity, Map<Cell, Vector3f> applied) {
        if (!gravity.isFinite()) throw new IllegalArgumentException("Invalid gravity");
        var solver = new StructuralLoads(cells);
        for (var entry : applied.entrySet())
            if (!cells.containsKey(entry.getKey()) || entry.getValue() == null || !entry.getValue().isFinite())
                throw new IllegalArgumentException("Expected finite force at a registered cell");
        var remaining = new TreeSet<>(ORDER);
        remaining.addAll(cells.keySet());
        var deferred = new HashSet<Cell>();
        while (!remaining.isEmpty()) {
            var component = new ArrayList<Cell>();
            var roots = new TreeSet<>(ORDER);
            component.add(remaining.pollFirst());
            boolean complete = true;
            for (int i = 0; i < component.size(); i++) {
                var c = component.get(i);
                if (foundations.contains(c)) roots.add(c);
                complete &= known.test(c);
                for (var n : VoxelStructures.neighbors(c)) {
                    complete &= known.test(n);
                    if (remaining.remove(n)) component.add(n);
                }
            }
            if (!complete || roots.isEmpty()) {
                deferred.addAll(component);
                continue;
            }
            for (var c : component) {
                var load = new Load();
                load.force.set(gravity).mul(cells.get(c).solid().massKg());
                if (applied.containsKey(c)) load.force.add(new Vector3d(applied.get(c)));
                solver.loads.put(c, load);
            }
            solver.solve(roots);
        }
        return new Report(solver.demands, solver.reactions, deferred);
    }

    /** BFS gives a deterministic shortest support path, even in a cyclic grid. */
    private Map<Cell, Cell> parents(Collection<Cell> roots) {
        var parent = new LinkedHashMap<Cell, Cell>();
        var queue = new ArrayDeque<>(roots);
        for (var c : roots) parent.put(c, c);
        while (!queue.isEmpty()) {
            var c = queue.remove();
            for (var n : VoxelStructures.neighbors(c)) {
                if (loads.containsKey(n) && parent.putIfAbsent(n, c) == null) queue.add(n);
            }
        }
        return parent;
    }

    private Vector3d arm(Cell from, Cell to) {
        // Subtract lattice coordinates before adding the centre offsets, so
        // neighboring cells remain distinct even far from the origin.
        double offset = (double) cells.get(from).collider().halfSize.x - cells.get(to).collider().halfSize.x;
        return new Vector3d((double) from.x() - to.x() + offset, (double) from.y() - to.y() + offset,
                (double) from.z() - to.z() + offset);
    }

    private void solve(NavigableSet<Cell> roots) {
        var supports = new ArrayList<>(roots);
        if (roots.size() == 2) {
            // Treat the path between two foundations as a simply supported span.
            var path = parents(List.of(roots.first()));
            supports.clear();
            for (var c = roots.last(); !c.equals(roots.first()); c = path.get(c)) supports.add(c);
            supports.add(roots.first());
            Collections.reverse(supports);
        }
        var parent = parents(supports);
        var order = new ArrayList<>(parent.keySet());
        Collections.reverse(order);
        for (var c : order) {
            var p = parent.get(c);
            if (c.equals(p)) continue;
            var load = loads.get(c);
            var lever = arm(c, p);
            var atRoot = new Load();
            atRoot.add(load, new Vector3d(lever));
            recordDemands(c, stresses(c, lever.normalize(), atRoot));
            loads.get(p).force.add(atRoot.force);
            loads.get(p).moment.add(atRoot.moment);
        }
        if (roots.size() == 2) bridge(supports);
        else for (var root : roots) reaction(root, new Vector3d(loads.get(root).force).negate());
    }

    private void reaction(Cell c, Vector3d force) {
        reactions.put(c, new Reaction(force.x, force.y, force.z));
    }

    private void bridge(List<Cell> path) {
        var left = path.get(0);
        var right = path.get(path.size() - 1);
        var span = arm(right, left);
        var total = new Load();
        for (var c : path) total.add(loads.get(c), arm(c, left));
        // Balance transverse moments about the left support. Split axial force equally.
        var rb = new Vector3d(span).cross(total.moment).fma(-.5 * total.force.dot(span), span)
                .div(span.lengthSquared());
        var ra = new Vector3d(total.force).negate().sub(rb);
        reaction(left, ra);
        reaction(right, rb);

        var section = loads.get(left);
        section.force.add(ra);
        for (int i = 1; i < path.size() - 1; i++) {
            var c = path.get(i);
            var lever = arm(path.get(i - 1), c);
            section.moment.add(new Vector3d(lever).cross(section.force));
            // Evaluate both sides of the point load; retain the larger demand per mode.
            var before = stresses(c, lever.normalize(), section);
            section.add(loads.get(c), new Vector3d());
            var after = stresses(c, arm(c, path.get(i + 1)).normalize(), section);
            for (int j = 0; j < before.length; j++) before[j] = Math.max(before[j], after[j]);
            recordDemands(c, before);
        }
    }

    private double[] stresses(Cell c, Vector3d axis, Load load) {
        double side = Math.cbrt(cells.get(c).solid().volumeM3());
        double area = side * side;
        double axial = load.force.dot(axis);
        double shear = new Vector3d(load.force).cross(axis).length();
        double bending = new Vector3d(load.moment).cross(axis).length();
        return new double[]{Math.max(0, -axial) / area, Math.max(0, axial) / area,
                1.5 * shear / area, 6 * bending / (area * side)};
    }

    private void recordDemands(Cell c, double[] stress) {
        var material = cells.get(c).solid().material();
        demands.add(new Demand(c, Mode.COMPRESSION, stress[0], material.compressionPa()));
        demands.add(new Demand(c, Mode.TENSION, stress[1], material.tensionPa()));
        demands.add(new Demand(c, Mode.SHEAR, stress[2], material.shearPa()));
        demands.add(new Demand(c, Mode.BENDING, stress[3], material.bendingPa()));
    }
}
