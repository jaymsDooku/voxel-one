package dev.jayms;

import dev.jayms.net.WorldVoxels;
import dev.jayms.net.model.SparseVoxelOctree;
import java.util.HashMap;
import java.util.Map;

/** Persistent octree roots and immutable border cells. No live world access on a mesh worker. */
public final class ChunkSnapshot extends Chunk {
    private record Cell(int x,int y,int z) {}
    private record ReadView(SparseVoxelOctree tree, EditedBlocks edits) {
        ReadView(Chunk chunk) { this(chunk.snapshot(), chunk.editedSnapshot()); }
        int get(int x, int y, int z) {
            return edits == null ? tree.get(x,y,z) : edits.read(tree,x,y,z);
        }
    }
    private final ReadView root;
    private final Map<Cell,SparseVoxelOctree> borders = new HashMap<>();
    private final Map<ChunkPos,ReadView> neighbors = new HashMap<>();
    private final boolean empty,sealed,fractional;
    private Face[] fallback;
    private int fallbackFaces, captured;
    private static final Face[] FACES=Face.values();

    public ChunkSnapshot(World world,ChunkPos pos,Chunk chunk){this(world,pos,chunk,false);}
    public ChunkSnapshot(World world,ChunkPos pos,Chunk chunk,boolean sealed) {
        this(world,pos,chunk,sealed,false);
    }
    private ChunkSnapshot(World world,ChunkPos pos,Chunk chunk,boolean sealed,boolean deferred) {
        terrainVersion = chunk.terrainVersion;
        generated = Map.copyOf(chunk.generated);
        this.sealed=sealed;root=new ReadView(chunk);empty=chunk.isEmpty();fractional=chunk.hasFractional();
        boolean fineBorders=fractional && !dev.jayms.net.Terrain.detailedVersion(terrainVersion);
        for(Face face:FACES) {
            Chunk adjacent=world.getLoadedChunks().get(new ChunkPos(pos.chunkX()+face.dx(),pos.chunkY()+face.dy(),pos.chunkZ()+face.dz()));
            if(adjacent!=null)neighbors.put(new ChunkPos(face.dx(),face.dy(),face.dz()),new ReadView(adjacent));
            // Loaded faces already have an immutable view, preferred by value() for every leaf.
            else if (fineBorders) {
                if (fallback == null) fallback = new Face[FACES.length];
                fallback[fallbackFaces++] = face;
            }
        }
        if(!deferred)pump(world,pos,Long.MAX_VALUE,1536);
    }
    static ChunkSnapshot begin(World world,ChunkPos pos,Chunk chunk,boolean sealed){return new ChunkSnapshot(world,pos,chunk,sealed,true);}
    boolean complete(){return captured==fallbackFaces*256;}
    /** Only partial cells on an outer face can sample a fine border. Check each unit's deadline. */
    boolean pump(World world,ChunkPos pos,long deadline,int cells) {
        int end=captured+Math.min(fallbackFaces*256-captured,cells);
        while(captured<end&&System.nanoTime()<deadline) {
            int i=captured++,a=(i%256)/16,b=i%16;Face face=fallback[i/256];
            int x=face.dx()==0?a:face.dx()<0?-1:16;
            int y=face.dy()==0?(face.dx()==0?b:a):face.dy()<0?-1:16;
            int z=face.dz()==0?b:face.dz()<0?-1:16;
            if(face.dz()!=0){x=a;y=b;}if(face.dy()!=0){x=a;z=b;}
            if(getBlock(clamp(x,15),clamp(y,15),clamp(z,15))!=dev.jayms.net.Blocks.PARTIAL)continue;
            borders.put(new Cell(x,y,z),world.cell(pos.chunkX()*16+x,pos.chunkY()*16+y,pos.chunkZ()*16+z).copy().freeze());
        }
        return complete();
    }
    @Override public boolean hasFractional(){return fractional;}
    @Override public boolean isEmpty(){return empty;}
    @Override public int getBlock(int x,int y,int z) {
        return x<0||y<0||z<0||x>=16||y>=16||z>=16?0:WorldVoxels.decode(root.tree.uniform(x*16,y*16,z*16,16));
    }
    @Override public int neighbor(int x,int y,int z) {
        if(x>=0&&y>=0&&z>=0&&x<16&&y<16&&z<16)return getBlock(x,y,z);
        int neighbor = paletteNeighbor(x,y,z);
        int own=getBlock(clamp(x,15),clamp(y,15),clamp(z,15));
        if (!sealed || !opaque(neighbor)) return neighbor;
        // Generated partials are opaque where occupied. Match value()'s per-leaf
        // rule so a disappearing adjacent detailed column cannot open a hole.
        if (opaque(own) || generatedAt(clamp(x,15),clamp(y,15),clamp(z,15)) != null) return 0;
        return neighbor;
    }
    @Override int paletteNeighbor(int x,int y,int z) {
        if(x>=0&&y>=0&&z>=0&&x<16&&y<16&&z<16)return getBlock(x,y,z);
        var view=neighbors.get(new ChunkPos(Math.floorDiv(x,16),Math.floorDiv(y,16),Math.floorDiv(z,16)));
        return view==null?0:WorldVoxels.decode(view.tree.uniform(Math.floorMod(x,16)*16,Math.floorMod(y,16)*16,Math.floorMod(z,16)*16,16));
    }
    @Override public int material(int x, int y, int z) {
        return WorldVoxels.decode(value(x,y,z));
    }
    @Override public int value(int x,int y,int z) {
        if(x>=0&&y>=0&&z>=0&&x<256&&y<256&&z<256)return root.get(x,y,z);
        // Prefer the captured loaded neighbor. Legacy unloaded edges use captured world cells.
        var tree = neighbors.get(new ChunkPos(Math.floorDiv(x,256),Math.floorDiv(y,256),Math.floorDiv(z,256)));
        if (tree != null || dev.jayms.net.Terrain.detailedVersion(terrainVersion)) {
            if (tree == null) return 0;
            int value = tree.get(Math.floorMod(x,256),Math.floorMod(y,256),Math.floorMod(z,256));
            int own = root.get(clamp(x,255),clamp(y,255),clamp(z,255));
            return sealed && opaque(WorldVoxels.decode(own)) && opaque(WorldVoxels.decode(value)) ? 0 : value;
        }
        var cell=borders.get(new Cell(Math.floorDiv(x,16),Math.floorDiv(y,16),Math.floorDiv(z,16)));
        int raw=cell==null?0:cell.get(Math.floorMod(x,16),Math.floorMod(y,16),Math.floorMod(z,16));
        int own=root.get(clamp(x,255),clamp(y,255),clamp(z,255));
        return sealed&&opaque(WorldVoxels.decode(own))&&opaque(WorldVoxels.decode(raw))?0:raw;
    }
    private static int clamp(int value,int max){return Math.max(0,Math.min(max,value));}
    private static boolean opaque(int type){return type!=0&&type!=dev.jayms.net.Blocks.PARTIAL&&type!=dev.jayms.net.Blocks.WATER&&type!=dev.jayms.net.Blocks.GLASS&&!dev.jayms.net.Blocks.isModel(type);}
    @Override public SparseVoxelOctree cell(int x,int y,int z){return root.tree.region(x*16,y*16,z*16,16);}
    @Override public SparseVoxelOctree snapshot(){return root.tree;}
}
