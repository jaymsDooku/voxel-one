package dev.jayms.render;

import dev.jayms.*;
import dev.jayms.net.*;
import java.util.*;
import dev.jayms.net.model.*;

/** Sparse vertical sky paths for loaded geometry beyond the local GI volume.
 * Exact leaf footprints block roofs without allocating a planet-wide light grid. */
public final class WorldSkyVisibility {
    public static final int MAX_COLUMN_SEGMENTS=128,MAX_INTS=8_000_000;
    private static void cancelled(){if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();}
    private record Column(int x,int z) implements Comparable<Column>{
        public int compareTo(Column b){int c=Integer.compare(x,b.x);return c==0?Integer.compare(z,b.z):c;}
    }
    private record Segment(float x0,float y0,float z0,float x1,float y1,float z1,float transmission){}
    public record Geometry(ChunkPos position,SparseVoxelOctree root) {}
    public record EditedCell(int x,int y,int z,SparseVoxelOctree root) {}
    public record Input(List<Geometry> chunks,List<EditedCell> edits,ModelLibrary models) {}
    public final int[] data;
    public final int columns;
    /** Optional bounded GPU directory; headers/segments keep their reference encoding. */
    public final int indexOrigin,indexSpan,indexOffset;
    private WorldSkyVisibility(int[] payload,int columns){
        cancelled();this.columns=columns;
        long span=columns==0?0:(long)payload[(columns-1)*4]-payload[0]+1;
        if(span<=0||span>512||payload.length+span*3>MAX_INTS){data=payload;indexOrigin=indexSpan=indexOffset=0;return;}
        indexOrigin=payload[0];indexSpan=(int)span;indexOffset=payload.length;
        data=Arrays.copyOf(payload,payload.length+indexSpan*3);
        int cursor=0;
        while(cursor<columns){cancelled();
            int first=cursor,x=payload[cursor*4],z=payload[cursor*4+1];
            while(cursor<columns&&payload[cursor*4]==x){cancelled();cursor++;}
            int count=cursor-first,lastZ=payload[(cursor-1)*4+1],p=indexOffset+(x-indexOrigin)*3;
            data[p]=z;data[p+1]=(long)lastZ-z+1==count?count:-1;data[p+2]=first;
        }
    }
    /** Bit i indicates whether (x, minZ + i) is known without sampling geometry. */
    public long knownColumnMask(int x, int minZ, int count) {
        if (count < 0 || count > Long.SIZE) throw new IllegalArgumentException("Sky query width");
        if (count == 0) return 0;
        if (indexSpan > 0) {
            long row = (long) x - indexOrigin;
            if (row < 0 || row >= indexSpan) return 0;
            int entry = indexOffset + (int) row * 3;
            int length = data[entry + 1];
            if (length == 0) return 0;
            if (length > 0) return contiguousMask(minZ, count, data[entry], length);
            // Negative lengths describe sparse rows. Search their sorted headers below.
        }
        long mask = 0;
        for (int i = lowerBound(x, minZ); i < columns && data[i * 4] == x; i++) {
            long bit = (long) data[i * 4 + 1] - minZ;
            if (bit >= count) break;
            mask |= 1L << bit;
        }
        return mask;
    }

    private static long contiguousMask(int minZ, int count, int rowStart, int length) {
        long first = Math.max(minZ, rowStart);
        long end = Math.min((long) minZ + count, (long) rowStart + length);
        if (end <= first) return 0;
        long bits = end - first;
        long mask = bits == Long.SIZE ? -1L : (1L << bits) - 1;
        return mask << (first - minZ);
    }

    /** First sorted column at or after (x,z), or columns when the key is past the end. */
    private int lowerBound(int x, int z) {
        int low = 0;
        int high = columns;
        while (low < high) {
            int middle = (low + high) >>> 1;
            int header = middle * 4;
            if (data[header] < x || (data[header] == x && data[header + 1] < z)) low = middle + 1;
            else high = middle;
        }
        return low;
    }

    private int payloadLength(){return indexSpan==0?data.length:indexOffset;}
    public static WorldSkyVisibility build(World world){
        cancelled();
        var paths=new TreeMap<Column,List<Segment>>();
        for(var entry:world.getLoadedChunks().entrySet()){cancelled();
            var p=entry.getKey();
            // Empty loaded chunks still establish known outdoor columns.
            for(int x=0;x<16;x++)for(int z=0;z<16;z++){cancelled();paths.computeIfAbsent(new Column(p.chunkX()*16+x,p.chunkZ()*16+z),k->new ArrayList<>());}
            for(var leaf:entry.getValue().snapshot().leavesInterruptibly()){
                int type=WorldVoxels.decode(leaf.color());if(type==Blocks.AIR)continue;
                float x=p.chunkX()*16+leaf.x()/16f,y=p.chunkY()*16+leaf.y()/16f,z=p.chunkZ()*16+leaf.z()/16f,size=leaf.side()/16f;
                expand(paths,world.models(),type,x,y,z,size);
            }
        }
        // Unloaded edited roofs must also occlude the loaded geometry below them.
        var cells=new HashSet<String>();
        for(var edit:world.editsSnapshot().values())if(!world.isLoaded(edit.x(),edit.y(),edit.z())&&cells.add(edit.x()+","+edit.y()+","+edit.z())){
            for(var leaf:world.cell(edit.x(),edit.y(),edit.z()).leavesInterruptibly()){
                int type=WorldVoxels.decode(leaf.color());if(type==Blocks.AIR)continue;
                float x=edit.x()+leaf.x()/16f,y=edit.y()+leaf.y()/16f,z=edit.z()+leaf.z()/16f,size=leaf.side()/16f;
                expand(paths,world.models(),type,x,y,z,size);
            }
        }
        return pack(paths);
    }
    /** Worker entry point. Inputs contain immutable roots and no live World or Chunk. */
    public static WorldSkyVisibility build(Input input) {
        cancelled();
        var paths=new TreeMap<Column,List<Segment>>();
        for(var geometry:input.chunks){cancelled();
            var p=geometry.position;
            for(int x=0;x<16;x++)for(int z=0;z<16;z++){cancelled();paths.computeIfAbsent(new Column(p.chunkX()*16+x,p.chunkZ()*16+z),k->new ArrayList<>());}
            for(var leaf:geometry.root.leavesInterruptibly()) {
                int type=WorldVoxels.decode(leaf.color());if(type==Blocks.AIR)continue;
                expand(paths,input.models,type,p.chunkX()*16+leaf.x()/16f,p.chunkY()*16+leaf.y()/16f,p.chunkZ()*16+leaf.z()/16f,leaf.side()/16f);
            }
        }
        for(var cell:input.edits)for(var leaf:cell.root.leavesInterruptibly()) {
            int type=WorldVoxels.decode(leaf.color());if(type==Blocks.AIR)continue;
            expand(paths,input.models,type,cell.x+leaf.x()/16f,cell.y+leaf.y()/16f,cell.z+leaf.z()/16f,leaf.side()/16f);
        }
        return pack(paths);
    }
    private static WorldSkyVisibility pack(TreeMap<Column,List<Segment>> paths) {
        cancelled();
        paths.replaceAll((column,segments)->compact(segments));
        int count=paths.size(),length=count*4;
        for(var segments:paths.values()){cancelled();length=Math.addExact(length,segments.size()<=MAX_COLUMN_SEGMENTS?segments.size()*7:0);}
        if(length>MAX_INTS)throw new IllegalStateException("Loaded sky visibility exceeds bounded buffer capacity");
        int[] packed=new int[Math.max(1,length)];int header=0,offset=count*4;
        for(var entry:paths.entrySet()){cancelled();
            var segments=entry.getValue();segments.sort((a,b)->{cancelled();return Float.compare(b.y1,a.y1);});
            packed[header++]=entry.getKey().x;packed[header++]=entry.getKey().z;packed[header++]=offset;
            if(segments.size()>MAX_COLUMN_SEGMENTS){packed[header-1]=Float.floatToRawIntBits(segments.get(0).y1);packed[header++]=-1;continue;} // Conservative overflow, never an open roof.
            packed[header++]=segments.size();
            for(var a:segments){cancelled();for(float value:new float[]{a.x0,a.y0,a.z0,a.x1,a.y1,a.z1,a.transmission})packed[offset++]=Float.floatToRawIntBits(value);}
        }
        return new WorldSkyVisibility(packed,count);
    }
    /** Merge immutable, disjoint 16x16 column tiles without rebuilding their geometry. */
    public static WorldSkyVisibility merge(List<WorldSkyVisibility> parts) {
        cancelled();
        int count=0,length=0;for(var p:parts){cancelled();count=Math.addExact(count,p.columns);if(p.columns!=0)length=Math.addExact(length,p.payloadLength());}
        if(length>MAX_INTS)throw new IllegalStateException("Loaded sky visibility exceeds bounded buffer capacity");
        int[] data=new int[Math.max(1,length)];
        final class Cursor { final WorldSkyVisibility p;int i;Cursor(WorldSkyVisibility p){this.p=p;} }
        var queue=new PriorityQueue<Cursor>(Comparator.<Cursor>comparingInt(c->c.p.data[c.i]).thenComparingInt(c->c.p.data[c.i+1]));
        for(var p:parts){cancelled();if(p.columns!=0)queue.add(new Cursor(p));}int header=0,offset=count*4;
        while(!queue.isEmpty()) {
            cancelled();
            var c=queue.remove();int n=c.p.data[c.i+3];data[header++]=c.p.data[c.i];data[header++]=c.p.data[c.i+1];
            data[header++]=n<0?c.p.data[c.i+2]:offset;data[header++]=n;
            if(n>=0){System.arraycopy(c.p.data,c.p.data[c.i+2],data,offset,n*7);offset+=n*7;}
            c.i+=4;if(c.i<c.p.columns*4)queue.add(c);
        }
        return new WorldSkyVisibility(data,count);
    }
    /** Same model footprint contract for streamed chunks and persisted edits. */
    private static void expand(Map<Column,List<Segment>> paths,ModelLibrary models,int type,float x,float y,float z,float size){
        if(Blocks.isModel(type)){
            var model=models.get(type);
            if(model==null){add(paths,new Segment(x,y,z,x+size,y+size,z+size,0));return;}
            // A merged uniform octree leaf can contain several repeated model cells.
            if(size<1){add(paths,new Segment(x,y,z,x+size,y+size,z+size,0));return;}
            float scale=1f/model.definition().voxels().size();
            var leaves=model.definition().voxels().leavesInterruptibly();
            for(int dx=0;dx<(int)size;dx++)for(int dy=0;dy<(int)size;dy++)for(int dz=0;dz<(int)size;dz++)
                for(var cell:leaves)add(paths,new Segment(x+dx+cell.x()*scale,y+dy+cell.y()*scale,z+dz+cell.z()*scale,x+dx+(cell.x()+cell.side())*scale,y+dy+(cell.y()+cell.side())*scale,z+dz+(cell.z()+cell.side())*scale,0));
        }else add(paths,new Segment(x,y,z,x+size,y+size,z+size,type==Blocks.GLASS||type==Blocks.WATER?.7f:0));
    }
    private static final Comparator<Segment> MERGE_X = mergeOrder(true);
    private static final Comparator<Segment> MERGE_Z = mergeOrder(false);

    private static Comparator<Segment> mergeOrder(boolean alongX) {
        Comparator<Segment> order = Comparator.comparingDouble(Segment::y0)
                .thenComparingDouble(Segment::y1)
                .thenComparingDouble(Segment::transmission)
                .thenComparingDouble(s -> alongX ? s.z0 : s.x0)
                .thenComparingDouble(s -> alongX ? s.z1 : s.x1)
                .thenComparingDouble(s -> alongX ? s.x0 : s.z0);
        return (a, b) -> {
            cancelled();
            return order.compare(a, b);
        };
    }

    private static List<Segment> compact(List<Segment> source) {
        cancelled();
        if (source.size() < 2) return source;
        var visible = discardBuriedSegments(source);
        // Octree leaves can split one thin planar roof into many small rectangles.
        var strips = mergeTouching(visible, true);
        return mergeTouching(strips, false);
    }

    private static List<Segment> discardBuriedSegments(List<Segment> source) {
        Segment ceiling = null;
        for (var segment : source) {
            cancelled();
            boolean opaqueColumn = segment.transmission == 0
                    && segment.x1 - segment.x0 == 1
                    && segment.z1 - segment.z0 == 1;
            if (opaqueColumn && (ceiling == null || segment.y1 > ceiling.y1)) ceiling = segment;
        }
        if (ceiling == null) return source;

        // A full opaque ceiling hides everything below it, even across a cave.
        var visible = new ArrayList<Segment>();
        for (var segment : source) {
            cancelled();
            if (segment == ceiling || segment.y1 > ceiling.y1) visible.add(segment);
        }
        return visible;
    }

    private static List<Segment> mergeTouching(List<Segment> segments, boolean alongX) {
        if (segments.size() < 2) return segments;
        segments.sort(alongX ? MERGE_X : MERGE_Z);
        var merged = new ArrayList<Segment>();
        for (var next : segments) {
            cancelled();
            int last = merged.size() - 1;
            Segment joined = last < 0 ? null : join(merged.get(last), next, alongX);
            if (joined == null) merged.add(next);
            else merged.set(last, joined);
        }
        return merged;
    }

    private static Segment join(Segment a, Segment b, boolean alongX) {
        if (a.y0 != b.y0 || a.y1 != b.y1 || a.transmission != b.transmission) return null;
        if (alongX) {
            if (a.z0 != b.z0 || a.z1 != b.z1 || a.x1 != b.x0) return null;
            return new Segment(a.x0, a.y0, a.z0, b.x1, a.y1, a.z1, a.transmission);
        }
        if (a.x0 != b.x0 || a.x1 != b.x1 || a.z1 != b.z0) return null;
        return new Segment(a.x0, a.y0, a.z0, a.x1, a.y1, b.z1, a.transmission);
    }

    private static void add(Map<Column,List<Segment>> paths,Segment a){
        cancelled();
        for(int x=(int)Math.floor(a.x0);x<(int)Math.ceil(a.x1);x++)for(int z=(int)Math.floor(a.z0);z<(int)Math.ceil(a.z1);z++){cancelled();
            paths.computeIfAbsent(new Column(x,z),k->new ArrayList<>()).add(new Segment(Math.max(x,a.x0),a.y0,Math.max(z,a.z0),Math.min(x+1,a.x1),a.y1,Math.min(z+1,a.z1),a.transmission));}
    }
    /** CPU mirror for coverage and fine-geometry regression checks. */
    public float sample(float x,float y,float z){return sampleKnown(x,y,z,0);}
    public float sampleKnown(float x, float y, float z, float unknown) {
        int cx = (int) Math.floor(x);
        int cz = (int) Math.floor(z);
        int column = lowerBound(cx, cz);
        if (column == columns) return unknown;
        int header = column * 4;
        if (data[header] != cx || data[header + 1] != cz) return unknown;

        int count = data[header + 3];
        int offset = data[header + 2];
        // A negative count stores the opaque ceiling height directly in the header.
        if (count < 0) return y >= Float.intBitsToFloat(offset) ? 1 : 0;
        float transmission = 1;
        for (int i = 0; i < count; i++, offset += 7) {
            if (y >= Float.intBitsToFloat(data[offset + 4])) break;
            if (x >= Float.intBitsToFloat(data[offset])
                    && x < Float.intBitsToFloat(data[offset + 3])
                    && z >= Float.intBitsToFloat(data[offset + 2])
                    && z < Float.intBitsToFloat(data[offset + 5])) {
                transmission *= Float.intBitsToFloat(data[offset + 6]);
                if (transmission == 0) return 0;
            }
        }
        return transmission;
    }
}
