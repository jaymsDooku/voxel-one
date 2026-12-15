package dev.jayms;

import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.*;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.model.SparseVoxelOctree;
import java.util.*;
import java.util.concurrent.CancellationException;

/** Spatial index of the ordered snapshot. All sampling and geometry work runs on the mesh worker. */
final class DistantStructures {
    static final int MAX_BOXES = 512;
    private static final int MAX_COLUMNS = 8192, MAX_EDITS = 32768, MAX_RUNS = 8;
    private record Bucket(int x, int z) {}
    private record Run(int bottom, int top, int material) {}
    record Box(float x, float y, float z, float width, float height, float depth, int material, int color) {
        Box(float x,float y,float z,float width,float height,float depth,int material) {
            this(x,y,z,width,height,depth,material,0xffffff);
        }
    }

    private final Map<Bucket, Map<Integer,List<Edit>>> buckets = new HashMap<>();

    // Conservative edit guard for a coarse terrain footprint.
    boolean touched(int x,int z,int size) {
        if (buckets.isEmpty()) return false;
        for (int a=Math.floorDiv(x,32);a*32<x+size;a++)
            for (int b=Math.floorDiv(z,32);b*32<z+size;b++)
                if (buckets.containsKey(new Bucket(a,b))) return true;
        return false;
    }

    void index(Edit edit) {
        var bucket = new Bucket(Math.floorDiv(edit.x(),32), Math.floorDiv(edit.z(),32));
        int key = Math.floorMod(edit.z(),32)*32 + Math.floorMod(edit.x(),32);
        buckets.computeIfAbsent(bucket,k -> new TreeMap<>())
                .computeIfAbsent(key,k -> new ArrayList<>()).add(edit);
    }

    /** Local block coordinates. Keep separate runs above gaps, even on the coarsest tiles. */
    List<Box> build(Terrain terrain, Tile tile, float[][] heights) {
        return build(terrain,tile,heights,null);
    }

    void candidates(Tile tile, DistantVolume volume) {
        int remaining = MAX_EDITS;
        for (int bz = Math.floorDiv(tile.z(),32); bz*32 < tile.z()+tile.size(); bz++)
            for (int bx = Math.floorDiv(tile.x(),32); bx*32 < tile.x()+tile.size(); bx++) {
                var bucket = buckets.get(new Bucket(bx,bz));
                if (bucket == null) continue;
                for (var edits : bucket.values()) {
                    if ((remaining -= edits.size()) < 0) {
                        volume.overflow();
                        return;
                    }
                    volume.seed(edits);
                }
            }
    }

    List<Box> build(Terrain terrain, Tile tile, float[][] heights, DistantVolume volume) {
        if (buckets.isEmpty()) return List.of();
        var footprints = new LinkedHashMap<Run,TreeSet<Integer>>();
        var boxes = new ArrayList<Box>();
        // V6 only emits a wall on the higher side of a join. Mirror the
        // adjacent coarse grade in the halo, without borrowing geometry.
        int halo = Terrain.detailedVersion(terrain.version) ? tile.step() : 0;
        int[] columns = new int[2], count = new int[2];
        for (int bz = Math.floorDiv(tile.z()-halo,32); bz*32 < tile.z()+tile.size()+halo; bz++)
            for (int bx = Math.floorDiv(tile.x()-halo,32); bx*32 < tile.x()+tile.size()+halo; bx++) {
                var bucket = buckets.get(new Bucket(bx,bz));
                if (bucket == null) continue;
                if (columns[0] >= MAX_COLUMNS && (halo == 0 || columns[1] >= MAX_COLUMNS)) break;
                if (columns[0] >= MAX_COLUMNS && bx*32 >= tile.x() && bz*32 >= tile.z()
                        && bx*32+32 <= tile.x()+tile.size() && bz*32+32 <= tile.z()+tile.size()) continue;
                for (var entry : bucket.entrySet()) {
                    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                    int x = bx*32 + entry.getKey()%32 - tile.x();
                    int z = bz*32 + entry.getKey()/32 - tile.z();
                    if (x < -halo || z < -halo || x >= tile.size()+halo || z >= tile.size()+halo) continue;
                    boolean inside = x >= 0 && z >= 0 && x < tile.size() && z < tile.size();
                    if (inside && volume != null && volume.owns(x,z)) continue;
                    int budget = inside ? 0 : 1;
                    if (++columns[budget] > MAX_COLUMNS || entry.getValue().size() > MAX_EDITS-count[budget]) continue;
                    count[budget] += entry.getValue().size();
                    var runs = column(terrain,tile,x,z,entry.getValue(),heights,inside ? boxes : null);
                    if (!inside) continue;
                    for (var run : runs)
                        footprints.computeIfAbsent(run,k -> new TreeSet<>()).add(z*tile.size()+x);
                }
            }
        footprints.forEach((run,cells) -> rectangles(tile.size(),run,cells,boxes));
        if (boxes.size() > MAX_BOXES) {
            // Prefer larger visible surfaces and tall silhouettes over isolated detail.
            boxes.sort(Comparator.comparingDouble((Box b) ->
                    b.width*b.depth + b.height*(b.width+b.depth)).reversed());
            return List.copyOf(boxes.subList(0,MAX_BOXES));
        }
        return boxes;
    }

    private static List<Run> column(Terrain terrain, Tile tile, int x, int z,
                                    List<Edit> changes, float[][] heights, List<Box> boxes) {
        int wx = tile.x()+x, wz = tile.z()+z;
        var cells = new TreeMap<Integer,List<Edit>>();
        for (var edit : changes) {
            var group = cells.computeIfAbsent(edit.y(),key -> new ArrayList<>());
            if (edit.depth() == 0) group.clear();
            group.add(edit);
        }
        int original = terrain.surfaceHeight(wx,wz);
        int support = original;
        // Only cut a continuous edited stack starting at the surface. Air in a
        // cellar must not lower an intact landscape above it.
        while (support >= Terrain.MIN_Y && cells.containsKey(support)) support--;
        int u = Math.floorDiv(x,tile.step())+1, v = Math.floorDiv(z,tile.step())+1;
        float grade = heights[u][v];
        var runs = new ArrayList<Run>();
        for (var entry : cells.tailMap(support,false).entrySet()) {
            int y = entry.getKey();
            var group = entry.getValue();
            if (group.get(group.size()-1).depth() != 0) {
                if (boxes != null && boxes.size() < MAX_BOXES) {
                    var world = new WorldVoxels(terrain);
                    for (var edit : group) world.apply(edit);
                    pieces(world.cell(wx,y,wz),boxes,x,y,z,0,0,0,16);
                }
                if (y <= original) grade = Math.min(grade,y);
                continue;
            }
            int type = group.get(0).type();
            if (type == Blocks.AIR || Blocks.isModel(type)) continue;
            Run last = runs.isEmpty() ? null : runs.get(runs.size()-1);
            if (last != null && last.top == y && last.material == type)
                runs.set(runs.size()-1,new Run(last.bottom,y+1,type));
            else runs.add(new Run(y,y+1,type));
        }
        // Keep road tops clear of the coarse surface without widening their footprint.
        // Ground under a suspended deck stays at its original elevation.
        if (support < original) {
            int top = support+1;
            for (var run : runs) {
                if (run.bottom > top) break;
                top = run.top;
            }
            grade = Math.min(grade,top == support+1 ? top : top-.03125f);
        }
        if (!runs.isEmpty()) {
            Run first = runs.get(0);
            grade = Math.min(grade,first.top-.03125f);
            if (first.bottom == support+1 && first.bottom > grade) {
                // A grounded structure sampled on a slope needs a short foundation.
                int base = (int)Math.floor(grade);
                runs.set(0,new Run(base,first.top,first.material));
            }
        }
        heights[u][v] = grade;
        if (runs.size() > MAX_RUNS)
            runs.subList(MAX_RUNS-1,runs.size()-1).clear(); // always retain the roof
        return runs;
    }

    /** Grow exact rectangles, never a bounding box spanning missing columns. */
    private static void rectangles(int size, Run run, TreeSet<Integer> cells, List<Box> boxes) {
        while (!cells.isEmpty()) {
            int key = cells.pollFirst(), x = key%size, z = key/size;
            int width = 1, depth = 1;
            while (x+width < size && cells.remove(key+width)) width++;
            rows:
            while (z+depth < size) {
                int row = key+depth*size;
                for (int i = 0; i < width; i++) if (!cells.contains(row+i)) break rows;
                for (int i = 0; i < width; i++) cells.remove(row+i);
                depth++;
            }
            boxes.add(new Box(x,run.bottom,z,width,run.top-run.bottom,depth,run.material));
        }
    }

    // Replay fractional overrides, including later air cuts. Emit only occupied
    // octants so a half slab cannot become a solid cell at distance.
    static void pieces(SparseVoxelOctree tree, List<Box> boxes, int x, int y, int z,
                               int a, int b, int c, int side) {
        if (boxes.size() >= MAX_BOXES) return;
        int value = tree.uniform(a,b,c,side);
        if (value == -1 && side > 1) {
            int half = side/2;
            for (int i = 0; i < side; i += half)
                for (int j = 0; j < side; j += half)
                    for (int k = 0; k < side; k += half)
                        pieces(tree,boxes,x,y,z,a+i,b+j,c+k,half);
        } else {
            int type = WorldVoxels.decode(value);
            if (type != Blocks.AIR && !Blocks.isModel(type))
                boxes.add(new Box(x+a/16f,y+b/16f,z+c/16f,side/16f,side/16f,side/16f,type,WorldVoxels.lightColor(value)));
        }
    }
}
