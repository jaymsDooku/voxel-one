package dev.jayms;

import dev.jayms.net.*;
import dev.jayms.render.MaterialTextures;

import java.util.*;

/**
 * Heightfield with sparse volumetric replacements. Finest tiles include trees and known edits; far tiles use broad
 * cells.
 */
public final class DistantTerrainMesher {
    private record Position(int x, int y, int z) {}

    private record Column(int x, int z) {}

    private final Terrain terrain;
    final BrickHierarchy hierarchy;
    final Object token=new Object();
    private final DistantStructures structures = new DistantStructures();
    private final Map<Position, Protocol.Edit> edits = new HashMap<>();
    private final Map<Position,List<Protocol.Edit>> pieces = new HashMap<>();
    private final Map<Column,Integer> lowestAir = new HashMap<>();
    private final Map<Column, List<Protocol.Edit>> columns = new HashMap<>();

    public DistantTerrainMesher(Terrain terrain, Collection<Protocol.Edit> snapshot) {
        this(terrain,snapshot,new BrickHierarchy());
    }

    DistantTerrainMesher(Terrain terrain, Collection<Protocol.Edit> snapshot, BrickHierarchy hierarchy) {
        this.hierarchy=hierarchy;
        this.terrain = terrain;
        for (var edit : snapshot) {
            structures.index(edit);
            Position p = new Position(edit.x(),edit.y(),edit.z());
            if (edit.depth() != 0) {
                var group = pieces.computeIfAbsent(p,k -> new ArrayList<>());
                if (group.isEmpty() && edits.containsKey(p)) group.add(edits.get(p));
                group.add(edit);
                // The exact cell is emitted independently, above its support.
                if (edits.put(p,edit.withType(Blocks.AIR)) != null) continue;
            } else {
                pieces.remove(p);
                edits.put(p,edit);
            }
            columns.computeIfAbsent(new Column(edit.x(), edit.z()), k -> new ArrayList<>())
                    .add(edit);
        }
        // Index only final overrides. Refilled tunnels must stop exposing the
        // adjoining tile, regardless of earlier cuts at the same coordinate.
        if (Terrain.detailedVersion(terrain.version)) for (var edit : edits.values())
            if (edit.type()==Blocks.AIR && edit.y()>=Terrain.MIN_Y)
                lowestAir.merge(new Column(edit.x(),edit.z()),edit.y(),Math::min);
    }

    Protocol.Edit[] overrides(int x,int y,int z) {
        var result=new Protocol.Edit[512];
        for(int dx=0;dx<8;dx++) for(int dz=0;dz<8;dz++) {
            var column=columns.get(new Column(x+dx,z+dz));
            if (column==null) continue;
            for(var change:column) if(change.y()>=y && change.y()<y+8)
                result[VoxelBrick.index(dx,change.y()-y,dz)]=edit(x+dx,change.y(),z+dz);
        }
        return result;
    }

    Protocol.Edit edit(int x,int y,int z) { return edits.get(new Position(x,y,z)); }
    List<Protocol.Edit> pieces(int x,int y,int z) { return pieces.get(new Position(x,y,z)); }

    private int block(int x, int y, int z) {
        Protocol.Edit edited = edits.get(new Position(x, y, z));
        return edited == null ? terrain.cell(x, y, z).topMaterial() : edited.type();
    }

    private int ground(int x, int z, boolean fine) {
        int h = terrain.surfaceHeight(x, z);
        var changes = fine ? columns.get(new Column(x,z)) : null;
        if (changes != null) {
            if (Terrain.detailedVersion(terrain.version)) {
                // A side cut needs an exact wall above it, including any overhang.
                int low = Math.min(Math.min(terrain.surfaceHeight(x-1,z),terrain.surfaceHeight(x+1,z)),
                        Math.min(terrain.surfaceHeight(x,z-1),terrain.surfaceHeight(x,z+1)));
                for (var edit : changes)
                    if (edit.y() >= low && edit.y() <= h) h = edit.y()-1;
            }
            while (h >= Terrain.MIN_Y && (block(x, h, z) == 0 || Blocks.isModel(block(x, h, z))))
                h--;
        }
        return h + 1;
    }

    record Ranges(int base, int border, int all, int casters, DistantVolume.Stats volume) {}
    record Prepared(MeshData data, Ranges ranges, float error) {}

    public MeshData build(DistantTerrainPlan.Tile tile) {
        return prepare(tile).data();
    }

    // Immediate coverage only. At most 80 quads per root, with skirts at
    // every patch boundary. No worker cache, edit replay or shadow casters.
    static Prepared cover(Terrain terrain,DistantTerrainPlan.Tile tile) {
        var mesh=new Builder(false);
        mesh.partition=false;
        int side=tile.size()/4;
        for(int x=0;x<tile.size();x+=side) for(int z=0;z<tile.size();z+=side) {
            int wx=tile.x()+x+side/2,wz=tile.z()+z+side/2;
            int y=terrain.surfaceHeight(wx,wz);
            // Avoid fine terrain, tree and snow replay on the context thread.
            var column=terrain.column(wx,wz);
            int type=y>column.height() ? Blocks.WATER : switch (column.biome()) {
                case DESERT -> Blocks.SAND;
                case SNOWY_MOUNTAINS -> Blocks.SNOW;
                default -> Blocks.GRASS;
            };
            if (terrain.stressGrid()!=null && terrain.stressGrid().contains(wx,wz))
                type=terrain.stressGrid().surface(wx,wz);
            mesh.face(Face.TOP,x,y+1,z,side,0,side,type);
            mesh.skirt(Face.LEFT,x,z,side,y+1,type);
            mesh.skirt(Face.RIGHT,x+side,z,side,y+1,type);
            mesh.skirt(Face.FRONT,x,z+side,side,y+1,type);
            mesh.skirt(Face.BACK,x,z,side,y+1,type);
        }
        return new Prepared(mesh.finish(),new Ranges(mesh.i,mesh.i,mesh.i,0,
                new DistantVolume.Stats(0,0,0,0,0,0,0)),0);
    }

    static final class Oversize extends IllegalStateException {}

    // Half the rise between adjacent cell tops estimates relief lost at their
    // shared edge. Include the halo on all four sides, but skip its corners.
    private static float boundaryError(float[][] heights) {
        float rise = 0;
        for (int i = 1; i <= 16; i++)
            for (int j = 1; j <= 17; j++) {
                rise = Math.max(rise, Math.abs(heights[i][j] - heights[i][j-1]));
                rise = Math.max(rise, Math.abs(heights[j][i] - heights[j-1][i]));
            }
        return rise * .5f;
    }

    Prepared prepare(DistantTerrainPlan.Tile tile) {
        int step = tile.step();
        Builder mesh = step<=4 ? new Builder(true) : Builder.coarse();
        boolean fine = step == 1;
        boolean evolved = Terrain.evolvedVersion(terrain.version);
        int canopy = evolved ? 14 : 9;
        boolean detailed = Terrain.detailedVersion(terrain.version);
        float[][] heights = new float[18][18];
        int[][] materials = new int[18][18];
        var coverage = detailed ? new TerrainPalette.Coverage[16][16] : null;
        int[] groundFaces = step >= 8 ? new int[256] : null;
        boolean wet = false, dry = false;
        int[][][] samples = new int[16][16][];
        for (int a = -1; a <= 16; a++) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            for (int b = -1; b <= 16; b++) {
                int x = tile.x() + a * step, z = tile.z() + b * step;
                int cx = x + step / 2, cz = z + step / 2;
                boolean inside = a >= 0 && a < 16 && b >= 0 && b < 16;
                if (detailed && (!fine || !columns.containsKey(new Column(cx,cz)))) {
                    var sample = TerrainPalette.coverage(terrain,x,z,step);
                    heights[a+1][b+1] = sample.top();
                    materials[a+1][b+1] = sample.material();
                    if (inside) coverage[a][b] = sample;
                    continue;
                }
                int h = ground(cx, cz, fine);
                heights[a+1][b+1] = h;
                if (detailed && h > Terrain.MIN_Y && !edits.containsKey(new Position(cx,h-1,cz)))
                    heights[a+1][b+1] = h-1+terrain.cell(cx,h-1,cz).height()/16f;
                if (evolved && !fine) {
                    int[] footprint = TerrainPalette.samples(terrain, x, z, step);
                    if (inside) samples[a][b] = footprint;
                    materials[a+1][b+1] = TerrainPalette.majority(footprint);
                } else if (inside || evolved) {
                    materials[a+1][b+1] = fine ? block(cx,h-1,cz) : terrain.cell(cx,h-1,cz).topMaterial();
                }
            }
        }
        // Measure terrain before volume replacements lower their support floors.
        float error = fine ? 0 : boundaryError(heights);
        var volume = new DistantVolume(this,terrain,tile);
        volume.prepare(structures,heights);
        List<DistantStructures.Box> buildings = fine ? List.of() : structures.build(terrain,tile,heights,volume);
        if (step<=8 && !lowestAir.isEmpty()) excavationHalo(tile,heights);
        var ridges = RidgeCells.select(tile,coverage,heights,structures,volume);
        for (int a = 0; a < 16; a++)
            for (int b = 0; b < 16; b++) {
                int x = tile.x() + a * step, z = tile.z() + b * step;
                float h = heights[a + 1][b + 1];
                int type = materials[a+1][b+1];
                if (!fine) {
                    if (type == Blocks.WATER) wet = true;
                    else dry = true;
                    if (detailed) {
                        error = Math.max(error, coverage[a][b].error());
                    } else {
                        // Probe one corner in 16 cells to catch features between centres.
                        if ((a & 3) == 1 && (b & 3) == 1)
                            error = Math.max(error, Math.abs(h - (terrain.surfaceHeight(x,z) + 1)));
                    }
                }
                if (detailed && !fine) {
                    var sample=coverage[a][b];
                    boolean natural=sample.mountain() && h==sample.top() && !volume.owns(a*step,b*step)
                            && !structures.touched(x,z,step);
                    mesh.mountain=natural ? sample : null;
                    mesh.step=step;
                    mesh.slope=natural ? slope(heights,materials,a+1,b+1,step) : 0;
                }
                if (groundFaces != null) groundFaces[a*16+b] = mesh.v;
                int width = ridges==null ? step : ridges.width(a,b);
                int depth = ridges==null ? step : ridges.depth(a,b);
                if (h > Terrain.MIN_Y) for (int u0=0;u0<step;u0+=width) for (int v0=0;v0<step;v0+=depth) {
                    int base = mesh.v;
                    float top = ridges==null ? h : ridges.height(a*step+u0,b*step+v0);
                    mesh.face(Face.TOP, a*step+u0, top, b*step+v0, width, 0, depth, type);
                    if (evolved) {
                        for (int j = 0; j < 4; j++) {
                            int dx = (int)Face.TOP.vertices()[j*3] * 2;
                            int dz = (int)Face.TOP.vertices()[j*3+2] * 2;
                            TerrainPalette.blend(mesh.vertices, base+j*9+6, type,
                                    materials[a+dx][b+1], materials[a+1][b+dz]);
                        }
                        if (detailed && coverage[a][b] != null) coverage[a][b].blend(mesh.vertices,base);
                        else if (!fine) TerrainPalette.accent(mesh.vertices,base,type,samples[a][b]);
                    }
                    if (mesh.mountain!=null) mesh.mountain.tint(mesh.vertices,base,Face.TOP,step,1);
                    if (TerrainPalette.ground(type)) {
                        float mean = step > 4 ? MaterialTextures.mean(MaterialTextures.layer(type)) : 1;
                        for (int j = 0; j < 4; j++) {
                            int u = a + (int) Face.TOP.vertices()[j*3];
                            int v = b + (int) Face.TOP.vertices()[j*3+2];
                            float shade = mean * cornerShade(heights, u, v, top, step);
                            for (int k = base+j*9+6; k < base+j*9+9; k++) mesh.vertices[k] *= shade;
                        }
                    }
                }
                if (ridges!=null) {
                    ridges.walls(mesh,a,b,type,false);
                    continue;
                }
                float west = !detailed && a == 0 ? Terrain.MIN_Y : heights[a][b + 1];
                float east = !detailed && a == 15 ? Terrain.MIN_Y : heights[a + 2][b + 1];
                float north = !detailed && b == 0 ? Terrain.MIN_Y : heights[a + 1][b];
                float south = !detailed && b == 15 ? Terrain.MIN_Y : heights[a + 1][b + 2];
                int side = type == Blocks.GRASS ? Blocks.DIRT : type;
                if (h > west)
                    mesh.face(Face.LEFT, a * step, west, b * step, 0, h - west, step, side);
                if (h > east)
                    mesh.face(Face.RIGHT, (a + 1) * step, east, b * step, 0, h - east, step, side);
                if (h > north)
                    mesh.face(Face.BACK, a * step, north, b * step, step, h - north, 0, side);
                if (h > south)
                    mesh.face(
                            Face.FRONT, a * step, south, (b + 1) * step, step, h - south, 0, side);
                if (fine) {
                    var c = terrain.column(x,z);
                    int base = c.height();
                    if (!volume.owns(a,b) && detailed && columns.containsKey(new Column(x,z))) {
                        for (int y=(int)Math.ceil(h); y<=terrain.surfaceHeight(x,z); y++) {
                            var p = new Position(x,y,z);
                            if (pieces.containsKey(p)) continue;
                            if (!edits.containsKey(p) && terrain.block(x,y,z) == Blocks.PARTIAL)
                                addPieces(mesh,tile,p,List.of());
                            else addVoxel(mesh,tile,x,y,z);
                        }
                    }
                    if (evolved || c.biome() == Terrain.Biome.FOREST
                            || columns.containsKey(new Column(x, z))) {
                        int top = detailed ? terrain.surfaceHeight(x,z) : base;
                        for (int y = Math.max((int)Math.ceil(h), top + 1); y <= base + canopy; y++)
                            if (!volume.owns(a,b) || edit(x,y,z)==null)
                                addVoxel(mesh, tile, x, y, z);
                        if (volume.owns(a,b)) continue;
                        for (var edit : columns.getOrDefault(new Column(x, z), List.of())) {
                            var pos = new Position(x,edit.y(),z);
                            var group = pieces.get(pos);
                            if (group != null && edit.y() >= h) addPieces(mesh,tile,pos,group);
                            else if (edit.y() > base + canopy) addVoxel(mesh,tile,x,edit.y(),z);
                        }
                    }
                }
            }
        mesh.mountain = null;
        mesh.slope = 0;
        mesh.groundPass = false;
        if (!fine) {
            forest(mesh, tile, heights, materials, groundFaces, buildings, volume, ridges);
            for (var box : buildings)
                for (Face side : Face.values())
                    mesh.face(side,box.x(),box.y(),box.z(),box.width(),box.height(),box.depth(),box.material(),box.color());
        }
        var volumeStats = volume.emit(mesh);
        int base = mesh.i;
        mesh.partition = false; // Subsequent skirts must stay outside the caster prefix.
        mesh.groundPass = true;
        if (detailed) skirts(mesh,heights,materials,step,true);
        int border = mesh.i;
        if (ridges!=null && step<=16) {
            for (int a=0;a<16;a++) for (int b=0;b<16;b++)
                ridges.walls(mesh,a,b,materials[a+1][b+1],true);
        } else if (detailed && step > 1 && step <= 16) skirts(mesh,heights,materials,step,false);
        // Preserve the step proxy where a single tile straddles the water line.
        if (wet && dry) error = Math.max(error, step);
        return new Prepared(mesh.finish(),new Ranges(base,border,mesh.i,mesh.casters,volumeStats),error);
    }

    // V6 draws a shared wall only on the high side. An underground air cut
    // below an intact roof leaves the neighbour's sampled grade unchanged.
    // Extend its base wall down to that air cut even when skirts are disabled.
    // If both sides have tunnels, their replacement floors lie below the cuts.
    private void excavationHalo(DistantTerrainPlan.Tile tile,float[][] heights) {
        int n = tile.size();
        for (int i=0;i<n;i++) {
            int k = i/tile.step()+1;
            heights[0][k] = exposure(tile.x()-1,tile.z()+i,heights[0][k]);
            heights[17][k] = exposure(tile.x()+n,tile.z()+i,heights[17][k]);
            heights[k][0] = exposure(tile.x()+i,tile.z()-1,heights[k][0]);
            heights[k][17] = exposure(tile.x()+i,tile.z()+n,heights[k][17]);
        }
    }

    private float exposure(int x,int z,float grade) {
        var floor = lowestAir.get(new Column(x,z));
        return floor==null ? grade : Math.min(grade,floor);
    }

    // Eight downhill directions at three grades. Very abrupt discontinuities
    // keep the geometric face normal instead of suggesting a continuous slope.
    static int slope(float[][] heights,int[][] materials,int x,int z,int step) {
        if (materials[x-1][z]==Blocks.WATER || materials[x+1][z]==Blocks.WATER
                || materials[x][z-1]==Blocks.WATER || materials[x][z+1]==Blocks.WATER) return 0;
        float dx=heights[x-1][z]-heights[x+1][z], dz=heights[x][z-1]-heights[x][z+1];
        double grade=Math.hypot(dx,dz)/(2*step);
        if (grade<.14 || grade>4) return 0;
        int direction=(int)Math.round(Math.atan2(dz,dx)*4/Math.PI)&7;
        return 1+direction+(grade<.55 ? 0 : grade<1.2 ? 8 : 16);
    }

    // The four columns sharing a world corner include the one-cell halo at tile edges.
    // Equal-height faces on either side therefore receive exactly the same attenuation.
    static float cornerShade(float[][] heights, int u, int v, float top, int step) {
        float highest = Math.max(Math.max(heights[u][v], heights[u+1][v]),
                Math.max(heights[u][v+1], heights[u+1][v+1]));
        return 1 - .16f * Math.min(1, Math.max(0, highest - top) / step);
    }

    // Globally aligned nested subsets. Even a 1024-block tile probes at most
    // twelve lattice positions per axis, including partially overlapping cells.
    static int treeStride(int size, int spacing) {
        int stride = 1;
        while (stride * spacing * 11 < size) stride *= 2;
        return stride;
    }

    /** Index the changed columns once, rather than scanning every edit for each cached tile. */
    static Set<DistantTerrainPlan.Tile> changedTiles(Terrain terrain, Map<String,Protocol.Edit> before,
                                                     Map<String,Protocol.Edit> after) {
        var changed = new HashMap<Column,Protocol.Edit>();
        after.forEach((key,edit) -> {
            if (!edit.equals(before.get(key))) changed.put(new Column(edit.x(),edit.z()),edit);
        });
        before.forEach((key,edit) -> {
            if (!after.containsKey(key)) changed.put(new Column(edit.x(),edit.z()),edit);
        });
        var result = new HashSet<DistantTerrainPlan.Tile>();
        for (var edit : changed.values()) {
            for (int size = 16; size <= DistantTerrainPlan.ROOT_SIZE; size *= 2) {
                boolean halo = size > 16 && Terrain.detailedVersion(terrain.version);
                int margin = halo ? Math.max(3,size/16) : 3;
                int left = Math.floorDiv(edit.x()-margin,size)*size;
                int back = Math.floorDiv(edit.z()-margin,size)*size;
                for (int x = left; x <= edit.x()+margin; x += size)
                    for (int z = back; z <= edit.z()+margin; z += size) {
                        var tile = new DistantTerrainPlan.Tile(x,z,size);
                        if (halo || affected(terrain,tile,edit)) result.add(tile);
                    }
            }
        }
        return result;
    }

    static boolean affected(Terrain terrain, DistantTerrainPlan.Tile tile, Protocol.Edit edit) {
        int x = edit.x(), z = edit.z();
        if (tile.step()<=8 && tile.touches(x,z)) return true;
        if (tile.step()==1) return false;
        if (owns(tile,x,z)) return true;
        if (x < tile.x()-3 || x >= tile.x()+tile.size()+3 || z < tile.z()-3 || z >= tile.z()+tile.size()+3)
            return false;
        int spacing = terrain.treeSpacing(), stride = treeStride(tile.size(), spacing);
        for (int a = Math.floorDiv(x-3,spacing); a <= Math.floorDiv(x+3,spacing); a++)
            for (int b = Math.floorDiv(z-3,spacing); b <= Math.floorDiv(z+3,spacing); b++) {
                if (a % stride != 0 || b % stride != 0) continue;
                var candidate = terrain.treeCandidate(a,b);
                if (owns(tile,candidate.x(),candidate.z())
                        && Math.abs(candidate.x()-x) + Math.abs(candidate.z()-z) <= 3) return true;
            }
        return false;
    }

    private static boolean owns(DistantTerrainPlan.Tile tile, int x, int z) {
        return x >= tile.x() && x < tile.x()+tile.size() && z >= tile.z() && z < tile.z()+tile.size();
    }

    private boolean edited(Terrain.TreeSite site) {
        if (columns.isEmpty()) return false;
        for (int dx = -3; dx <= 3; dx++) {
            int radius = 3 - Math.abs(dx);
            for (int dz = -radius; dz <= radius; dz++) {
                var changes = columns.get(new Column(site.x()+dx,site.z()+dz));
                if (changes != null) for (var edit : changes)
                    if (dx == 0 && dz == 0 && edit.y() == site.ground()
                            || site.voxel(edit.x(),edit.y(),edit.z()) != Blocks.AIR) return true;
            }
        }
        return false;
    }

    private static boolean intersects(List<DistantStructures.Box> boxes, float x, float z,
                                      float bottom, float top, float radius) {
        for (var box : boxes)
            if (box.y() < top && box.y()+box.height() >= bottom
                    && box.x() < x+radius && box.x()+box.width() > x-radius
                    && box.z() < z+radius && box.z()+box.depth() > z-radius) return true;
        return false;
    }

    private void forest(Builder mesh, DistantTerrainPlan.Tile tile, float[][] heights,
                        int[][] materials, int[] groundFaces, List<DistantStructures.Box> buildings, DistantVolume volume, RidgeCells ridges) {
        int step = tile.step(), spacing = terrain.treeSpacing(), stride = treeStride(tile.size(),spacing);
        int firstX = Math.floorDiv(tile.x(),spacing*stride)*stride;
        int firstZ = Math.floorDiv(tile.z(),spacing*stride)*stride;
        int[] broad = step >= 8 ? new int[256] : null;
        int[] needles = step >= 8 ? new int[256] : null;
        for (int a = firstX; a*spacing < tile.x()+tile.size(); a += stride) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            for (int b = firstZ; b*spacing < tile.z()+tile.size(); b += stride) {
                var tree = terrain.treeSite(a,b);
                if (tree == null || !owns(tile,tree.x(),tree.z())) continue;
                int x = tree.x() - tile.x(), z = tree.z() - tile.z();
                int u = x/step, v = z/step;
                float h = volume.replaces(x,z) ? tree.ground()+1 : heights[u+1][v+1];
                if (ridges!=null && ridges.refined(u,v)) h = ridges.height(x,z);
                if (h <= Terrain.MIN_Y || materials[u+1][v+1] == Blocks.WATER || edited(tree)) continue;
                boolean broadleaf = tree.foliage() == Blocks.LEAVES;
                float width = step <= 4 ? (broadleaf ? 4 : 3)
                        : Math.min(step*.8f, tree.height() * (broadleaf ? 1f : .65f));
                if (intersects(buildings,x+.5f,z+.5f,h,h+tree.height(),width/2)) continue;
                float trunk = Math.max(1, tree.height() - (broadleaf ? 3 : 5));
                if (step <= 4) {
                    mesh.box(x+.5f,h,z+.5f,1,trunk,Blocks.WOOD);
                } else {
                    // The rendered ground and crown close the ends of the support.
                    for (Face side : Face.values())
                        if (side.dy() == 0) mesh.face(side,x,h,z,1,trunk,1,Blocks.WOOD);
                    // One sampled tree represents its stand. Feather coverage across
                    // neighbouring dry cells, preserving the local species mixture.
                    int[] weight = tree.foliage() == Blocks.LEAVES ? broad : needles;
                    for (int i = Math.max(0,u-1); i <= Math.min(15,u+1); i++)
                        for (int j = Math.max(0,v-1); j <= Math.min(15,v+1); j++)
                            weight[i*16+j] += 4 - 2*Math.abs(i-u) - 2*Math.abs(j-v);
                }
                mesh.box(x+.5f,h+trunk,z+.5f,width,tree.height()-trunk,tree.foliage());
            }
        }
        if (step < 8) return;
        for (int i = 0; i < 256; i++) {
            int sum = broad[i] + needles[i];
            if (sum == 0 || !TerrainPalette.ground(materials[i/16+1][i%16+1])) continue;
            float amount = Math.min(.72f,sum*.14f);
            int points = ridges==null ? 4 : ridges.topVertices(i/16,i%16);
            for (int c = 0; c < 3; c++) {
                float shade = .75f * (broad[i]*LEAVES[c] + needles[i]*NEEDLES[c]) / sum;
                for (int j = 0; j < points; j++) {
                    int k = groundFaces[i] + j*9 + 6 + c;
                    mesh.vertices[k] += amount * (shade - mesh.vertices[k]);
                }
            }
        }
    }

    private static final float[] LEAVES = Blocks.color(Blocks.LEAVES);
    private static final float[] NEEDLES = Blocks.color(Blocks.PINE_NEEDLES);

    // Keep ordinary height differences in the main mesh. Two trailing index ranges
    // seal tile edges and internal detailed-column cuts only when actually required.
    private static void skirts(Builder mesh, float[][] heights, int[][] materials, int step,
                               boolean outer) {
        for (int a=0;a<16;a++) for (int b=0;b<16;b++) {
            int x = a*step, z = b*step;
            float top = heights[a+1][b+1];
            int type = materials[a+1][b+1];
            int side = type == Blocks.GRASS ? Blocks.DIRT : type;
            if (outer ? a == 0 : a != 0 && x%16 == 0)
                mesh.skirt(Face.LEFT,x,z,step,Math.min(top,heights[a][b+1]),side);
            if (outer ? a == 15 : a != 15 && (x+step)%16 == 0)
                mesh.skirt(Face.RIGHT,x+step,z,step,Math.min(top,heights[a+2][b+1]),side);
            if (outer ? b == 0 : b != 0 && z%16 == 0)
                mesh.skirt(Face.BACK,x,z,step,Math.min(top,heights[a+1][b]),side);
            if (outer ? b == 15 : b != 15 && (z+step)%16 == 0)
                mesh.skirt(Face.FRONT,x,z+step,step,Math.min(top,heights[a+1][b+2]),side);
        }
    }

    private void addPieces(Builder mesh, DistantTerrainPlan.Tile tile, Position p, List<Protocol.Edit> edits) {
        // Only edited cells pay the full-resolution mesh cost. Rebuild on the worker
        // from the same immutable snapshot and ordered overrides as the simulation.
        var world = new WorldVoxels(terrain);
        for (var edit : edits) world.apply(edit);
        var tree = world.cell(p.x,p.y,p.z);
        if (tree.isEmpty()) return;
        try {
            var data = dev.jayms.net.model.ModelMesher.mesh(16,
                    (x,y,z) -> WorldVoxels.surfaceColor(tree.get(x,y,z)), 6*4096);
            mesh.append(data,p.x-tile.x(),p.y,p.z-tile.z());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Edited surface exceeded mesh budget",e);
        }
    }

    private void addVoxel(Builder mesh, DistantTerrainPlan.Tile tile, int x, int y, int z) {
        int type = block(x, y, z);
        if (type == 0 || Blocks.isModel(type)) return;
        for (Face face : Face.values()) {
            int neighbor = block(x + face.dx(), y + face.dy(), z + face.dz());
            if (neighbor == 0 || Blocks.isModel(neighbor))
                mesh.face(face, x - tile.x(), y, z - tile.z(), 1, 1, 1, type);
        }
    }

    static final class Builder {
        private float[] vertices = new float[16384];
        private int[] indices = new int[4096];
        private int v, i, casters;
        private boolean partition;
        private float[] surface;
        private byte[] layers;
        private boolean groundPass = true;
        private TerrainPalette.Coverage mountain;
        private int step, slope;

        Builder(boolean textured) {
            partition = !textured; // The shadow cut never descends below 128 blocks.
            if (textured) surface = new float[3 * 2048];
        }

        static Builder coarse() {
            var mesh = new Builder(false);
            mesh.layers = new byte[2048];
            return mesh;
        }

        private void check(int points,int elements) {
            long floats=v+(long)points;
            long layerBytes = layers==null ? 0 : floats/9;
            if (4*(floats+i+elements+(surface==null?0:floats/3))+layerBytes>TerrainBuildQueue.RESULT)
                throw new Oversize();
        }

        private void attributes(int count, int layer) {
            if (surface == null) return;
            int start = v / 9 * 3, end = start + count * 3;
            if (end > surface.length) surface = Arrays.copyOf(surface, Math.max(end, surface.length * 2));
            for (int k = start; k < end; k += 3) {
                surface[k+1] = slope>0 && layer>=0 && layer<=4 ? -slope : .85f;
                surface[k+2] = layer;
            }
        }

        void box(float cx, float y, float cz, float width, float height, int type) {
            for (Face side : Face.values())
                face(side,cx-width/2,y,cz-width/2,width,height,width,type);
        }

        void skirt(Face face, int x, int z, int step, float top, int type) {
            if (top > Terrain.MIN_Y)
                face(face,x,Terrain.MIN_Y,z,face.dx()==0 ? step : 0,top-Terrain.MIN_Y,
                        face.dz()==0 ? step : 0,type);
        }

        void face(Face face, float x, float y, float z, float w, float h, float d, int type) {
            face(face,x,y,z,w,h,d,type,0xffffff);
        }

        void face(Face face,float x,float y,float z,float w,float h,float d,int type,int tint) {
            check(36,6);
            if (v + 36 > vertices.length) vertices = Arrays.copyOf(vertices, vertices.length * 2);
            if (i + 6 > indices.length) indices = Arrays.copyOf(indices, indices.length * 2);
            int first = v / 9;
            int material = type == Blocks.GRASS && face != Face.TOP ? Blocks.DIRT : type;
            int layer = material == Blocks.LED || material == Blocks.WATER ? -1 : MaterialTextures.layer(material);
            attributes(4, layer);
            if (layers!=null) {
                if (first+4>layers.length) layers=Arrays.copyOf(layers,layers.length*2);
                int code = groundPass && layer>=0 && layer<=4 ? -2-layer-5*slope : -1;
                Arrays.fill(layers,first,first+4,(byte)code);
            }
            boolean road = type >= Blocks.ASPHALT && type <= Blocks.ROAD_LINE_Z;
            float shade = surface == null && layer >= 0 && (road || face != Face.TOP && TerrainPalette.ground(type))
                    ? MaterialTextures.mean(layer) : 1;
            float[] color = Blocks.color(type), corners = face.vertices();
            if (type==Blocks.LED && tint!=0xffffff)
                color = new float[]{(tint>>16&255)/255f,(tint>>8&255)/255f,(tint&255)/255f};
            for (int a = 0; a < 4; a++) {
                vertices[v++] = x + corners[a * 3] * w;
                vertices[v++] = y + corners[a * 3 + 1] * h;
                vertices[v++] = z + corners[a * 3 + 2] * d;
                vertices[v++] = face.dx();
                vertices[v++] = face.dy();
                vertices[v++] = face.dz();
                for (float channel : color) vertices[v++] = channel * shade;
            }
            if (mountain!=null && face.dy()==0 && type!=Blocks.DIRT)
                mountain.tint(vertices,first*9,face,step,shade);
            // Keep opaque coarse faces contiguous for one indexed depth draw. Move
            // the displaced non-caster quad to the end without duplicating geometry.
            int offset = i;
            if (partition && material != Blocks.WATER && material != Blocks.GLASS
                    && material != Blocks.ICE && !(face.dy() == 0 && y == Terrain.MIN_Y)) {
                offset = casters;
                if (offset != i) System.arraycopy(indices, offset, indices, i, 6);
                casters += 6;
            }
            for (int index : new int[] {0, 1, 2, 2, 3, 0}) indices[offset++] = first + index;
            i += 6;
        }

        void append(dev.jayms.net.model.ModelMesher.Geometry data, int x, int y, int z) {
            float[] points = data.vertices();
            check(points.length,data.indices().length);
            attributes(points.length / 9, -1);
            if (v+points.length > vertices.length)
                vertices = Arrays.copyOf(vertices,Math.max(v+points.length,vertices.length*2));
            if (i+data.indices().length > indices.length)
                indices = Arrays.copyOf(indices,Math.max(i+data.indices().length,indices.length*2));
            for (int index : data.indices()) indices[i++] = v/9+index;
            for (int j=0; j<points.length; j+=9) {
                vertices[v++] = points[j]+x;
                vertices[v++] = points[j+1]+y;
                vertices[v++] = points[j+2]+z;
                for (int k=3; k<9; k++) vertices[v++] = points[j+k];
            }
        }

        MeshData finish() {
            return new MeshData(Arrays.copyOf(vertices, v), Arrays.copyOf(indices, i),
                    surface == null ? null : Arrays.copyOf(surface, v / 9 * 3),
                    layers == null ? null : Arrays.copyOf(layers,v/9));
        }
    }
}
