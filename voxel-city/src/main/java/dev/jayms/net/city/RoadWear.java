package dev.jayms.net.city;

import dev.jayms.net.Terrain;
import dev.jayms.net.city.Polygon.Cell;
import dev.jayms.physics.RegionalWeather;
import java.io.*;
import java.util.*;

/** One subgrade per explicit road voxel, shared by all crossing streets. */
public final class RoadWear {
    private static final int CYCLE = 600; // city steps of 100 ms
    private static final float MAX_TRACK = .18f, MAX_SLIP = .12f;
    private static final Condition NEW = new Condition(0, 0, 0, 0);
    private static final Comparator<Cell> ORDER = Comparator.comparingInt(Cell::x).thenComparingInt(Cell::z);

    /** Saturation and plastic compaction are fractions. Rut and lateral creep are metres. */
    public record Condition(float moisture, float compaction, float trackDepth, float slopeMovement) {
        public Condition {
            if (!(moisture >= 0 && moisture <= 1 && compaction >= 0 && compaction <= 1
                    && trackDepth >= 0 && trackDepth <= MAX_TRACK
                    && slopeMovement >= 0 && slopeMovement <= MAX_SLIP))
                throw new IllegalArgumentException("Invalid road condition");
        }

        public float support() {
            return 1 - .24f * moisture - .14f * compaction
                    - .28f * trackDepth / MAX_TRACK - .22f * slopeMovement / MAX_SLIP;
        }

        public float travelCost() { return 1 + 1.6f * (1 - support()); }

        boolean damaged() { return compaction > 0 || trackDepth > 0 || slopeMovement > 0; }

        Condition wet(float saturation) { return new Condition(saturation, compaction, trackDepth, slopeMovement); }
    }

    public record State(int phase, double remainder, Map<Cell, Condition> cells) {
        static final State EMPTY = new State(0, 0, Map.of());

        public State {
            if (phase < 0 || phase >= CYCLE || !(remainder >= 0 && remainder < .1) || cells.size() > 8192)
                throw new IllegalArgumentException("Invalid road weather state");
            cells = Map.copyOf(cells);
        }

        void write(DataOutput out) throws IOException {
            out.writeInt(phase);
            out.writeDouble(remainder);
            out.writeInt(cells.size());
            for (var cell : cells.keySet().stream().sorted(ORDER).toList()) {
                out.writeInt(cell.x());
                out.writeInt(cell.z());
                var c = cells.get(cell);
                out.writeFloat(c.moisture);
                out.writeFloat(c.compaction);
                out.writeFloat(c.trackDepth);
                out.writeFloat(c.slopeMovement);
            }
        }

        static State read(DataInput in, List<CityFrame.Road> roads) throws IOException {
            int phase = in.readInt();
            double remainder = in.readDouble();
            int count = in.readInt();
            if (count < 0 || count > roads.size()) throw new IOException("Invalid road wear count");
            var valid = new HashSet<Cell>();
            for (var r : roads)
                if (!valid.add(new Cell(r.x(), r.z()))) throw new IOException("Duplicate road");
            var cells = new HashMap<Cell, Condition>();
            try {
                for (int i = 0; i < count; i++) {
                    var cell = new Cell(in.readInt(), in.readInt());
                    if (!valid.remove(cell)) throw new IOException("Orphan or duplicate road wear");
                    cells.put(cell, new Condition(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat()));
                }
                return new State(phase, remainder, cells);
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid road wear data", e);
            }
        }
    }

    private final RegionalWeather weather;
    private final Terrain terrain;
    private final Map<Cell, Integer> types;
    private final Map<Cell, Condition> cells = new HashMap<>();
    private final Map<Cell, Float> slopes = new HashMap<>();
    private int phase;

    RoadWear(Terrain terrain, Map<Cell, Integer> types, State saved) {
        this.terrain = terrain;
        this.types = types;
        weather = new RegionalWeather(terrain.seed);
        phase = saved.phase;
        cells.putAll(saved.cells);
    }

    State snapshot(double remainder) {
        if (phase == 0 && remainder == 0 && cells.isEmpty()) return State.EMPTY;
        return new State(phase, remainder, cells);
    }

    Condition at(Cell c) { return cells.getOrDefault(c, NEW); }

    private void put(Cell c, Condition next) {
        if (next.equals(NEW)) cells.remove(c);
        else cells.put(c, next);
    }

    void remove(Cell c) {
        cells.remove(c);
        slopes.remove(c);
    }

    void repair(Cell c) { put(c, NEW.wet(at(c).moisture)); }

    void step() {
        phase = (phase + 1) % CYCLE;
        // Integrate the melt pulse at 10 Hz. Drain between storms at 1 Hz.
        if (phase > 40 && phase <= 65) {
            var before = weather.frame((phase - 1) * 12L);
            var after = weather.frame(phase * 12L);
            types.forEach((cell, type) -> {
                float x = cell.x() + .5f, z = cell.z() + .5f;
                float melt = before.surface(x,z).snow() - after.surface(x,z).snow();
                if (melt <= 0) return;
                var c = at(cell);
                float infiltration = (type == 0 ? 1 : .4f) * (1 - .5f * c.compaction);
                put(cell, c.wet(Math.min(1, c.moisture + infiltration * melt)));
            });
        } else if (phase % 10 == 0) {
            cells.replaceAll((cell, c) -> c.moisture == 0 ? c : c.wet(Math.max(0, c.moisture - .025f)));
            cells.values().removeIf(NEW::equals);
        }
    }

    float cost(float x, float z) { return at(cell(x,z)).travelCost(); }

    private static Cell cell(float x, float z) { return new Cell((int)Math.floor(x), (int)Math.floor(z)); }

    // Collision slices are at most 25 cm. Attribute each successful slice once at its midpoint.
    void moved(float x, float z, float nx, float nz, double transit, boolean mounted) {
        var key = cell((x + nx) * .5f, (z + nz) * .5f);
        var type = types.get(key);
        if (type == null) return;
        float distance = (float)Math.hypot(nx - x, nz - z);
        if (distance == 0) return;
        var c = at(key);
        float load = transit > 2.2 ? 1 : mounted ? .35f : .025f;
        float pressure = load * distance * (type == 0 ? 1 : .25f);
        float compaction = c.compaction + pressure * .04f * (1 - c.compaction);
        float rut = c.trackDepth + pressure * (.001f + .012f * c.moisture) * (1 - .5f * c.compaction);
        float slip = c.slopeMovement + pressure * .006f * c.moisture * slopes.computeIfAbsent(key, this::slope);
        put(key, new Condition(c.moisture, Math.min(1, compaction), Math.min(MAX_TRACK, rut), Math.min(MAX_SLIP, slip)));
    }

    // Sample the generator before any placed road blocks, including at negative coordinates.
    private float slope(Cell c) {
        int x = c.x(), z = c.z(), h = terrain.surfaceHeight(x,z);
        int relief = Math.max(Math.abs(h - terrain.surfaceHeight(x+1,z)), Math.abs(h - terrain.surfaceHeight(x-1,z)));
        relief = Math.max(relief, Math.max(Math.abs(h - terrain.surfaceHeight(x,z+1)), Math.abs(h - terrain.surfaceHeight(x,z-1))));
        return Math.min(1, relief * .5f);
    }
}
