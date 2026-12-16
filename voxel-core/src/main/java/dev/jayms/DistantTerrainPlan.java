package dev.jayms;

import dev.jayms.render.ScreenError;
import dev.jayms.render.GraphicsProfile;
import static dev.jayms.render.GraphicsProfile.Key.*;
import java.util.*;
import java.util.function.ToDoubleFunction;

/** Globally aligned quadtree tiles; coarse parents remain available while children build. */
public final class DistantTerrainPlan {
    public static final int RADIUS = 2048, ROOT_SIZE = 1024;

    public record Tile(int x, int z, int size) {
        public int step() {
            return size / 16;
        }

        public boolean touches(int bx, int bz) {
            return bx >= x - 1 && bx <= x + size && bz >= z - 1 && bz <= z + size;
        }
    }

    public record Node(Tile tile, List<Node> children) {
        public boolean available(Set<Tile> ready) {
            return ready.contains(tile)
                    || !children.isEmpty() && children.stream().allMatch(n -> n.available(ready));
        }

        public void select(Set<Tile> ready, List<Tile> out) {
            if (!children.isEmpty() && children.stream().allMatch(n -> n.available(ready)))
                children.forEach(n -> n.select(ready, out));
            else if (ready.contains(tile)) out.add(tile);
        }
    }

    enum Relief { OFF, REFINE, BALANCED }

    record Tuning(Relief relief, float margin, int maxStep, int exactRadius, int lookahead) {
        static final Tuning DEFAULT = new Tuning(Relief.BALANCED, .2f, 64, 96, 96);

        static Tuning from(GraphicsProfile p) {
            return new Tuning(Relief.valueOf(p.get(RELIEF)), p.number(SPLIT_MARGIN) / 100,
                    p.integer(MAX_STEP), p.integer(EXACT_RADIUS), p.integer(LOOKAHEAD));
        }

        int lead(int delta) {
            return Math.max(-lookahead, Math.min(lookahead, delta * 4));
        }
    }

    private final Tuning tuning;
    private final List<Node> roots = new ArrayList<>();
    private final List<Tile> tiles = new ArrayList<>();
    private final WorldBounds bounds, coverageBounds;
    private final int px, pz;
    private int coarsened, refined;
    private float errorPixels=12;
    private float projectionY; private int viewportHeight; private boolean orthographic; private float elevation;

    public DistantTerrainPlan(int px, int pz) { this(px,pz,0,0,false,0); }
    public DistantTerrainPlan(int px,int pz,float projectionY,int viewportHeight,boolean orthographic,float elevation){this(px,pz,projectionY,viewportHeight,orthographic,elevation,RADIUS,12);}
    public DistantTerrainPlan(int px,int pz,float projectionY,int viewportHeight,boolean orthographic,float elevation,int radius,float errorPixels) {
        this(px,pz,projectionY,viewportHeight,orthographic,elevation,radius,errorPixels,t -> Double.NaN);
    }

    DistantTerrainPlan(int px, int pz, float projectionY, int viewportHeight, boolean orthographic,
                       float elevation, int radius, float errorPixels, ToDoubleFunction<Tile> errors) {
        this(px,pz,projectionY,viewportHeight,orthographic,elevation,radius,errorPixels,errors,Tuning.DEFAULT);
    }

    DistantTerrainPlan(int px, int pz, float projectionY, int viewportHeight, boolean orthographic,
                       float elevation, int radius, float errorPixels, ToDoubleFunction<Tile> errors, Tuning tuning) {
        this.tuning = tuning;
        this.px = px;
        this.pz = pz;
        if(radius<512||radius>RADIUS||!Float.isFinite(errorPixels)||errorPixels<2||errorPixels>24)throw new IllegalArgumentException("Invalid visual LOD settings");
        this.errorPixels=errorPixels;
        this.projectionY=projectionY;this.viewportHeight=viewportHeight;this.orthographic=orthographic;this.elevation=elevation;
        int minX = Math.floorDiv(px - radius, ROOT_SIZE) * ROOT_SIZE;
        int minZ = Math.floorDiv(pz - radius, ROOT_SIZE) * ROOT_SIZE;
        int maxX = (Math.floorDiv(px + radius - 1, ROOT_SIZE) + 1) * ROOT_SIZE;
        int maxZ = (Math.floorDiv(pz + radius - 1, ROOT_SIZE) + 1) * ROOT_SIZE;
        bounds = new WorldBounds(px - radius, pz - radius, px + radius, pz + radius);
        coverageBounds = new WorldBounds(minX, minZ, maxX, maxZ);
        for (int x = minX; x < maxX; x += ROOT_SIZE)
            for (int z = minZ; z < maxZ; z += ROOT_SIZE) roots.add(build(x, z, ROOT_SIZE, errors));
        // Build inexpensive coverage first, refining the nearest regions next.
        tiles.sort(
                Comparator.<Tile>comparingInt(Tile::size)
                        .reversed()
                        .thenComparingDouble(t -> distance(t, px, pz)));
    }

    int coarsened() { return coarsened; }
    int refined() { return refined; }

    private boolean offscreen(int distance) {
        return orthographic && distance > Math.max(256, 4 / Math.max(.00001f, Math.abs(projectionY)));
    }

    private float range(int distance) {
        return (float) Math.hypot(Math.max(0, distance), elevation);
    }

    private int baseline(int distance) {
        if (distance < tuning.exactRadius) return 16; // Exact detailed-chunk replacement mask.
        if (viewportHeight == 0) return distance < 128 ? 16 : distance < 512 ? 64 : distance < 1536 ? 256 : 1024;
        int size = ScreenError.tileSize(range(distance), projectionY, viewportHeight, orthographic, errorPixels);
        // Sub-six-pixel requests add the densest leaves only near the camera.
        // Keep at least the old six-pixel quality on very large viewports.
        if (errorPixels < 6 && distance >= 256 && size < 64)
            size = Math.min(64, ScreenError.tileSize(range(distance), projectionY, viewportHeight, orthographic, 6));
        if (offscreen(distance)) return Math.max(size, distance < 512 ? 64 : distance < 1536 ? 256 : 1024);
        return size;
    }

    // Only reconsider the last split or the first leaf. A margin around the
    // pixel target prevents marginal estimates from changing the baseline.
    private int adjustment(Tile tile, int distance, int desired, float error) {
        if (tuning.relief == Relief.OFF || tile.step() > tuning.maxStep
                || viewportHeight == 0 || distance < tuning.exactRadius || offscreen(distance) || tile.step() == 1
                || !Float.isFinite(error) || error < 0) return 0;
        float pixels = ScreenError.pixels(error, range(distance), projectionY, viewportHeight, orthographic);
        if (tuning.relief == Relief.BALANCED && tile.size() == desired * 2
                && pixels < (1 - tuning.margin) * errorPixels) return 1;
        if (tile.size() == desired && pixels > (1 + tuning.margin) * errorPixels) return -1;
        return 0;
    }

    // Compare a family's visible error now and one short look-ahead away.
    double priority(Tile tile,double measured,int dx,int dz,long age) {
        float error=tuning.relief != Relief.OFF && Double.isFinite(measured) ? (float)measured : tile.step();
        double current=urgency(error,distance(tile,px,pz));
        double ahead=urgency(error,distance(tile,px+dx,pz+dz));
        // Let older families win among comparable errors, without evicting
        // the camera path just because an expensive build finished late.
        return .75*current+.25*ahead+Math.min(4,age/120.);
    }

    private double urgency(float error,int distance) {
        float pixels=viewportHeight==0 ? 512*error/Math.max(1,range(distance))
                : ScreenError.pixels(error,range(distance),projectionY,viewportHeight,orthographic);
        return Math.min(16,pixels/errorPixels)+(distance<16 ? 32 : distance<tuning.exactRadius ? 16 : 0);
    }

    boolean changesSplit(Tile tile, float error) {
        int distance = distance(tile, px, pz);
        return adjustment(tile, distance, baseline(distance), error) != 0;
    }

    private Node build(int x, int z, int size, ToDoubleFunction<Tile> errors) {
        Tile tile = new Tile(x, z, size);
        tiles.add(tile);
        int distance = distance(tile, px, pz);
        int desired = baseline(distance);
        int change = adjustment(tile, distance, desired, (float) errors.applyAsDouble(tile));
        if (change > 0) {
            coarsened++;
            desired *= 2;
        } else if (change < 0) {
            refined++;
            desired /= 2;
        }
        desired = Math.min(desired, tuning.maxStep * 16);
        List<Node> children = new ArrayList<>();
        if (size > desired) {
            int half = size / 2;
            for (int a = 0; a < 2; a++)
                for (int b = 0; b < 2; b++)
                    children.add(build(x + a * half, z + b * half, half, errors));
        }
        return new Node(tile, List.copyOf(children));
    }

    private static int distance(Tile t, int px, int pz) {
        return Math.max(
                Math.max(t.x - px, px - t.x - t.size), Math.max(t.z - pz, pz - t.z - t.size));
    }

    public WorldBounds coverageBounds() {
        return coverageBounds;
    }

    public WorldBounds bounds() {
        return bounds;
    }

    List<Node> roots() { return Collections.unmodifiableList(roots); }

    public List<Tile> tiles() {
        return Collections.unmodifiableList(tiles);
    }

    /** Independent of camera visibility, transitions and detail mask. At most 25
     * roots with 16 tiles each, plus three extra children for each of at most
     * 25 camera-adjacent 256-block tiles. Keep the parent until all siblings arrive. */
    List<Tile> shadowCut(Set<Tile> ready) {
        List<Tile> result = new ArrayList<>();
        for (Node root : roots) shadowCut(root, ready, result);
        return result;
    }

    private void shadowCut(Node node, Set<Tile> ready, List<Tile> out) {
        Tile tile = node.tile();
        if (!ready.contains(tile)) return;
        int target = distance(tile, px, pz) < 512 ? 128 : 256;
        if (tile.size() > target && !node.children().isEmpty()
                && node.children().stream().allMatch(child -> ready.contains(child.tile()))) {
            for (Node child : node.children()) shadowCut(child, ready, out);
        } else out.add(tile);
    }

    public List<Tile> select(Set<Tile> ready) {
        List<Tile> result = new ArrayList<>();
        roots.forEach(n -> n.select(ready, result));
        return result;
    }
}
