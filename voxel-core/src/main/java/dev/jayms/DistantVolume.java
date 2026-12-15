package dev.jayms;

import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.*;
import dev.jayms.net.Protocol.Edit;
import java.util.*;
import java.util.concurrent.CancellationException;

/** Tile-local, disposable 3D cut. A whole 8x8 footprint changes owner together. */
final class DistantVolume {
    static final int MAX_BRICKS = 48, MAX_FACES = 2048;
    private static final int NONE = Terrain.MAX_Y+1;
    private final Tile tile;
    private final Terrain terrain;
    private final DistantTerrainMesher source;
    private final Map<Integer,Group> candidates = new LinkedHashMap<>();
    private final Group[] selected;
    private final List<Quad> faces = new ArrayList<>();
    private int remaining = MAX_BRICKS, fallback;

    record Stats(int bricks,int ones,int twos,int fours,int eights,int descended,int fallback) {}
    record Quad(Face face,int x,int y,int z,int w,int h,int d,int type) {}

    private static final class Group {
        final int x,z;
        int floor = NONE;
        final BitSet layers = new BitSet();
        final BrickHierarchy.Surface[] bricks = new BrickHierarchy.Surface[(NONE-Terrain.MIN_Y)/8];
        final int[] counts = new int[5];
        final List<DistantStructures.Box> pieces = new ArrayList<>();
        Group(int x,int z) { this.x=x; this.z=z; }
    }

    DistantVolume(DistantTerrainMesher source,Terrain terrain,Tile tile) {
        this.source = source;
        this.terrain = terrain;
        this.tile = tile;
        selected = new Group[tile.step()<=8 ? tile.size()*tile.size()/64 : 0];
    }

    private static int layer(int y) { return Math.floorDiv(y-Terrain.MIN_Y,8); }
    private int key(int x,int z) { return x/8 + z/8*(tile.size()/8); }
    private boolean inside(int x,int z) { return x>=0 && z>=0 && x<tile.size() && z<tile.size(); }
    boolean owns(int x,int z) { return selected.length>0 && selected[key(x,z)]!=null; }
    boolean replaces(int x,int z) { return owns(x,z) && selected[key(x,z)].floor!=NONE; }

    private Group group(int x,int z) {
        return candidates.computeIfAbsent(key(x,z),k -> new Group(x&~7,z&~7));
    }

    void overflow() {
        // Candidate discovery stopped mid-footprint. No partial ownership.
        candidates.clear();
        fallback++;
    }

    void seed(List<Edit> edits) {
        var first = edits.get(0);
        int x = first.x()-tile.x(), z = first.z()-tile.z();
        if (!inside(x,z)) return;
        int h = terrain.surfaceHeight(first.x(),first.z());
        var g = group(x,z);
        for (var edit : edits) {
            int y = edit.y();
            if (y<Terrain.MIN_Y || y>=NONE) continue;
            if (y<=h) g.floor = Math.min(g.floor,y&~7);
            if (y!=h || edit.type()==Blocks.AIR || edit.depth()!=0) g.layers.set(layer(y));
        }
    }

    // Only probe steep transitions from the existing 18x18 halo. The generator
    // starts caves six blocks below ground. Require a solid lip at the opening.
    private void cliffs(float[][] heights) {
        int step = tile.step(), probes = 64;
        for (int a=1;a<=16;a++) for (int b=1;b<=16;b++) {
            float low = Math.min(Math.min(heights[a-1][b],heights[a+1][b]),
                    Math.min(heights[a][b-1],heights[a][b+1]));
            if (heights[a][b]-low<6) continue;
            int x = (a-1)*step+step/2, z = (b-1)*step+step/2;
            int wx = x+tile.x(), wz = z+tile.z(), h = terrain.surfaceHeight(wx,wz);
            for (int y=h-6;y>=Math.max(low,h-16);y--) {
                if (--probes<0) return;
                if (terrain.block(wx,y,wz)==Blocks.AIR && solid(terrain.block(wx,y+1,wz))) {
                    var g = group(x,z);
                    g.floor = Math.min(g.floor,y&~7);
                    g.layers.set(layer(y));
                    break;
                }
            }
        }
    }

    void prepare(DistantStructures structures,float[][] heights) {
        if (selected.length==0) return;
        structures.candidates(tile,this);
        if (fallback>0) return;
        if (tile.step()<=4) cliffs(heights);
        int pieceFaces = 0;
        var accepted = new ArrayList<Group>();
        for (var g : candidates.values()) {
            if (g.layers.isEmpty()) continue; // flat material painting stays with the surface path
            if (remaining==0 || !sample(g)) { fallback++; continue; }
            int cost = g.pieces.size()*6;
            if (pieceFaces+cost>MAX_FACES) { fallback++; continue; }
            selected[key(g.x,g.z)] = g;
            accepted.add(g);
            pieceFaces += cost;
        }
        // Stage geometry before changing a single height. Removing a neighbour
        // exposes new faces, so rebuild the cut on budget overflow.
        retry: while (!accepted.isEmpty()) {
            faces.clear();
            for (var g : accepted) {
                mesh(g);
                if (faces.size()+pieceFaces>MAX_FACES) {
                    int i = accepted.indexOf(g);
                    while (accepted.size()>i) {
                        var drop = accepted.remove(accepted.size()-1);
                        selected[key(drop.x,drop.z)] = null;
                        pieceFaces -= drop.pieces.size()*6;
                        fallback++;
                    }
                    faces.clear();
                    continue retry;
                }
            }
            break;
        }
        for (var g : accepted) if (g.floor!=NONE)
            for (int x=g.x;x<g.x+8;x+=tile.step()) for (int z=g.z;z<g.z+8;z+=tile.step())
                heights[1+x/tile.step()][1+z/tile.step()] = g.floor;
    }

    private static void check() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private static boolean solid(int type) {
        return type!=Blocks.AIR && type!=Blocks.WATER && !Blocks.isModel(type);
    }

    private boolean sample(Group g) {
        check();
        int[] ground = new int[64];
        // Visit layers bottom up. Keep roofs over underground gaps and
        // portal rims at full height even when the air is in the brick below.
        long gap=0;
        if (g.floor!=NONE) {
            int high = g.floor;
            for (int x=0;x<8;x++) for (int z=0;z<8;z++) {
                int h = terrain.surfaceHeight(tile.x()+g.x+x,tile.z()+g.z+z);
                ground[x+8*z] = h;
                g.floor = Math.min(g.floor,h&~7);
                high = Math.max(high,h);
            }
            g.layers.set(layer(g.floor),layer(high)+1);
        }
        if (g.layers.cardinality()>remaining) return false;
        remaining -= g.layers.cardinality();
        for (int l=g.layers.nextSetBit(0);l>=0;l=g.layers.nextSetBit(l+1)) {
            check();
            int wx=tile.x()+g.x, wy=Terrain.MIN_Y+8*l, wz=tile.z()+g.z;
            var entry=source.hierarchy.sample(source,terrain,wx,wy,wz,g.floor==NONE?null:ground,gap);
            if (entry==null) return false;
            gap|=entry.gaps;
            for (var edit : entry.edits) {
                if (edit==null) continue;
                int x=edit.x()-tile.x(),y=edit.y(),z=edit.z()-tile.z();
                if (edit.depth()==0 && edit.type()==Blocks.LED) {
                    g.pieces.add(new DistantStructures.Box(x,y,z,1,1,1,Blocks.LED,edit.color()));
                } else if (edit.depth()!=0) {
                    var world = new WorldVoxels(terrain);
                    for (var piece : source.pieces(edit.x(),y,edit.z())) world.apply(piece);
                    DistantStructures.pieces(world.cell(edit.x(),y,edit.z()),g.pieces,x,y,z,0,0,0,16);
                    if (g.pieces.size()*6>MAX_FACES) return false;
                }
            }
            var surface=g.bricks[l]=source.hierarchy.select(entry,tile.step());
            surface.cut.count(g.counts);
        }
        return true;
    }

    private boolean occupied(int x,int y,int z) {
        if (y<Terrain.MIN_Y || y>=NONE) return false;
        if (!inside(x,z)) {
            var edit = source.edit(tile.x()+x,y,tile.z()+z);
            return edit!=null && edit.depth()==0 && solid(edit.type());
        }
        var g = selected[key(x,z)];
        if (g==null) return false;
        if (g.floor!=NONE && y<g.floor) return true;
        var brick = g.bricks[layer(y)];
        return brick!=null && brick.cut.get(x&7,y&7,z&7)!=0;
    }

    private void mesh(Group g) {
        int[] plane = new int[64];
        for (int l=g.layers.nextSetBit(0);l>=0;l=g.layers.nextSetBit(l+1)) {
            check();
            int base = Terrain.MIN_Y+8*l;
            var brick = g.bricks[l];
            // Interior cells depend only on the cut. Recheck exactly the six
            // touching planes, including after an ownership rollback.
            long[] mask=new long[6];
            for (Face f:Face.values()) for(int v=0;v<8;v++) for(int u=0;u<8;u++) {
                int x=f.dx()==0 ? u : f.dx()>0 ? 7 : 0;
                int y=f.dy()==0 ? (f.dx()==0?v:u) : f.dy()>0 ? 7 : 0;
                int z=f.dz()==0 ? v : f.dz()>0 ? 7 : 0;
                if (brick.cut.get(x,y,z)!=0 && occupied(g.x+x+f.dx(),base+y+f.dy(),g.z+z+f.dz()))
                    mask[f.ordinal()]|=1L<<(u+8*v);
            }
            var cached=source.hierarchy.lookup(brick,mask);
            if (cached!=null) {
                faces.addAll(cached);
                if (faces.size()>MAX_FACES) return;
                continue;
            }
            int begin=faces.size(), bx=g.x+tile.x(), bz=g.z+tile.z();
            for (Face f : Face.values()) for (int s=0;s<8;s++) {
                for (int v=0;v<8;v++) for (int u=0;u<8;u++) {
                    int x = f.dx()!=0?s:u, y = f.dy()!=0?s:f.dx()!=0?u:v, z = f.dz()!=0?s:v;
                    int type = brick.cut.get(x,y,z);
                    boolean edge=s==(f.dx()+f.dy()+f.dz()>0 ? 7 : 0);
                    boolean hidden=edge ? (mask[f.ordinal()]&(1L<<(u+8*v)))!=0
                            : brick.cut.get(x+f.dx(),y+f.dy(),z+f.dz())!=0;
                    plane[u+8*v]=hidden ? 0 : type;
                }
                for (int v=0;v<8;v++) for (int u=0;u<8;u++) {
                    int i=u+8*v, type=plane[i];
                    if (type==0) continue;
                    int w=1,h=1;
                    while (u+w<8 && plane[i+w]==type) w++;
                    rows: while (v+h<8) {
                        for (int k=0;k<w;k++) if (plane[i+8*h+k]!=type) break rows;
                        h++;
                    }
                    for (int k=0;k<h;k++) Arrays.fill(plane,i+8*k,i+8*k+w,0);
                    if (f.dx()!=0) faces.add(new Quad(f,bx+s,base+u,bz+v,1,w,h,type));
                    else if (f.dy()!=0) faces.add(new Quad(f,bx+u,base+s,bz+v,w,1,h,type));
                    else faces.add(new Quad(f,bx+u,base+v,bz+s,w,h,1,type));
                    if (faces.size()>MAX_FACES) return;
                }
            }
            source.hierarchy.store(brick,mask,faces.subList(begin,faces.size()));
        }
    }

    Stats emit(DistantTerrainMesher.Builder mesh) {
        int n=0;
        int[] counts = new int[5];
        for (Group g : selected) if (g!=null) {
            n += g.layers.cardinality();
            for (int i=0;i<5;i++) counts[i]+=g.counts[i];
            for (var b : g.pieces) for (Face side : Face.values())
                mesh.face(side,b.x(),b.y(),b.z(),b.width(),b.height(),b.depth(),b.material(),b.color());
        }
        for (var q : faces) mesh.face(q.face,q.x-tile.x(),q.y,q.z-tile.z(),q.w,q.h,q.d,q.type);
        return new Stats(n,counts[0],counts[1],counts[2],counts[3],counts[4],fallback);
    }
}
