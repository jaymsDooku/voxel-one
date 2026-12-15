package dev.jayms;

import static dev.jayms.net.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.DistantTerrainPlan.Tile;
import dev.jayms.net.Protocol.Edit;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Opt-in. Expand indexed quads into unit faces on either side of a negative-coordinate seam. */
class HierarchyBenchmark {
    private record Cell(int x,int y,int z) {
        Cell neighbor(Face f) { return new Cell(x+f.dx(),y+f.dy(),z+f.dz()); }
    }
    private record Plane(int axis,int x,int y,int z) {}
    private record Sample(Face normal,int material) {}
    private static final int[] MATERIALS={WOOD,BRICKS,PLANKS,LEAVES,PINE_NEEDLES};
    private static final String[] FIXTURES={"shaft","arch","bridge","foliage","rail"};

    // 16x8x8 authored block fixtures above a flat grade. The west/east join is X=0.
    private static int material(String name,int x,int y,int z) {
        return switch(name) {
            case "shaft" -> x>=-2 && x<=1 && z>=2 && z<=5
                    && (x==-2 || x==1 || z==2 || z==5) ? BRICKS : AIR;
            case "arch" -> z>=3 && z<=4 && (y==7 || x<=-6 || x>=5
                    || y==6 && (x<=-4 || x>=3)) ? BRICKS : AIR;
            case "bridge" -> y==4 && z>=1 && z<=6 ? WOOD
                    : y==5 && (z==1 || z==6) ? PLANKS
                    : y<4 && (x==-7 || x==6) && (z==2 || z==5) ? BRICKS : AIR;
            case "foliage" -> x==0 && z==3 && y<5 ? WOOD
                    : y>=3 && y<=6 && z>=1 && z<=6 && (x*5+y*3+z*7)%4!=0
                    ? (y==6 ? PINE_NEEDLES : LEAVES) : AIR;
            case "rail" -> y==3 && z==3 || y<3 && (x==-7 || x==6) && z==3 ? PLANKS : AIR;
            default -> throw new AssertionError(name);
        };
    }

    private static Map<Plane,Sample> reference(Map<Cell,Integer> cells) {
        var faces=new HashMap<Plane,Sample>();
        cells.forEach((c,type)->{
            for(var f:Face.values()) if(!cells.containsKey(c.neighbor(f))) {
                int axis=f.dx()!=0?0:f.dy()!=0?1:2;
                var p=new Plane(axis,c.x+Math.max(0,f.dx()),c.y+Math.max(0,f.dy()),c.z+Math.max(0,f.dz()));
                faces.put(p,new Sample(f,type));
            }
        });
        return faces;
    }

    private static int type(float[] vertices,int base) {
        for(int type:MATERIALS) {
            var rgb=color(type);
            if(vertices[base+6]==rgb[0] && vertices[base+7]==rgb[1] && vertices[base+8]==rgb[2])return type;
        }
        throw new AssertionError("Unexpected colour in authored fixture");
    }

    private static int read(Tile tile,DistantTerrainMesher.Prepared mesh,Map<Plane,Sample> faces) {
        assertEquals(0,mesh.ranges().volume().fallback());
        int[] indices=mesh.data().indices();
        float[] v=mesh.data().vertices();
        int duplicate=0;
        for(int k=0;k<mesh.ranges().base();k+=6) {
            int a=indices[k]*9,b=indices[k+2]*9;
            if(Math.min(v[a+1],v[b+1])<32)continue;
            int axis=v[a+3]!=0?0:v[a+4]!=0?1:2;
            var normal=Face.values()[axis*2+(v[a+3+axis]>0?0:1)];
            var sample=new Sample(normal,type(v,a));
            int x0=(int)Math.min(v[a],v[b]),y0=(int)Math.min(v[a+1],v[b+1]),z0=(int)Math.min(v[a+2],v[b+2]);
            int x1=(int)Math.max(v[a],v[b]),y1=(int)Math.max(v[a+1],v[b+1]),z1=(int)Math.max(v[a+2],v[b+2]);
            for(int x=x0;x<Math.max(x0+1,x1);x++) for(int y=y0;y<Math.max(y0+1,y1);y++)
                for(int z=z0;z<Math.max(z0+1,z1);z++)
                    if(faces.put(new Plane(axis,x+tile.x(),y,z+tile.z()),sample)!=null)duplicate++;
        }
        return duplicate;
    }

    // Signed Y crossings give occupied cells independently of the source cuts.
    private static Set<Cell> reconstruct(Map<Plane,Sample> actual) {
        var result=new HashSet<Cell>();
        for(int x=-8;x<8;x++)for(int z=0;z<8;z++) {
            boolean inside=false;
            for(int y=39;y>=32;y--) {
                var face=actual.get(new Plane(1,x,y+1,z));
                if(face!=null)inside=face.normal==Face.TOP;
                if(inside)result.add(new Cell(x,y,z));
            }
        }
        return result;
    }

    // Three silhouettes, one bit per orthographic ray.
    private static BitSet silhouette(Collection<Cell> cells) {
        var result=new BitSet(320);
        for(var c:cells) {
            result.set(c.y-32+8*c.z);
            result.set(64+c.x+8+16*c.z);
            result.set(192+c.x+8+16*(c.y-32));
        }
        return result;
    }

    private static int difference(Set<?> a,Set<?> b) {
        return (int)a.stream().filter(value->!b.contains(value)).count();
    }

    private static int unpinned(Map<Cell,Integer> cells,int origin,int step) {
        var input=new VoxelBrick.Input(null);
        cells.forEach((c,t)->{
            if(c.x>=origin && c.x<origin+8)input.set(VoxelBrick.index(c.x-origin,c.y-32,c.z),t,false);
        });
        var cut=new VoxelBrick(input,null).select(step);
        int changed=0;
        for(int i=0;i<512;i++) if(input.material[i]!=cut.get(i&7,i>>3&7,i>>6))changed++;
        return changed;
    }

    @Test void compare() throws Exception {
        var lines=new ArrayList<String>();
        lines.add("fixture,west,east,edit,occupied,unit_faces,false_solid,false_air,material_errors,normal_errors,"
                +"silhouette_errors,blocked_rays,seam_errors,duplicates,unpinned_changes,cold,reused,leaves,parents,cuts,meshes,seams");
        for(String fixture:FIXTURES)for(int west:new int[]{1,2,4,8})for(int east:new int[]{1,2,4,8}) {
            if(Math.max(west,east)>2*Math.min(west,east))continue;
            var terrain=BrickHierarchyTest.flat();
            var hierarchy=new BrickHierarchy();
            var base=new LinkedHashMap<Cell,Integer>();
            for(int x=-8;x<8;x++)for(int y=0;y<8;y++)for(int z=0;z<8;z++) {
                int type=material(fixture,x,y,z);
                if(type!=AIR)base.put(new Cell(x,y+32,z),type);
            }
            var changed=base.keySet().stream().filter(c->c.x==-1 && base.containsKey(c.neighbor(Face.RIGHT)))
                    .findFirst().orElseThrow();
            for(String phase:List.of("initial","carve","refill")) {
                var before=hierarchy.stats();
                var cells=new LinkedHashMap<>(base);
                if(phase.equals("carve"))cells.remove(changed);
                var edits=new ArrayList<Edit>();
                cells.forEach((c,t)->edits.add(new Edit(c.x,c.y,c.z,t)));
                if(phase.equals("carve"))edits.add(new Edit(changed.x,changed.y,changed.z,AIR));
                var source=new DistantTerrainMesher(terrain,edits,hierarchy);
                var fresh=new DistantTerrainMesher(terrain,edits);
                var expected=reference(cells);
                var actual=new HashMap<Plane,Sample>();
                int duplicates=0;
                for(var tile:List.of(new Tile(-16*west,0,16*west),new Tile(0,0,16*east))) {
                    var mesh=source.prepare(tile);
                    BrickHierarchyTest.same(fresh.prepare(tile),mesh);
                    duplicates+=read(tile,mesh,actual);
                }
                var result=reconstruct(actual);
                int solid=difference(result,cells.keySet()),air=difference(cells.keySet(),result);
                int materials=0,normals=0,seam=0;
                var planes=new HashSet<>(actual.keySet());
                planes.addAll(expected.keySet());
                for(var p:planes) {
                    Sample a=actual.get(p),e=expected.get(p);
                    if (a==null || e==null || a.normal!=e.normal)normals++;
                    else if (a.material!=e.material) materials++;
                    if(p.axis==0 && p.x==0 && !Objects.equals(a,e))seam++;
                }
                var blocked=silhouette(result);
                blocked.andNot(silhouette(cells.keySet()));
                var errors=silhouette(result);
                errors.xor(silhouette(cells.keySet()));
                int raw=unpinned(cells,-8,west)+unpinned(cells,0,east);
                var after=hierarchy.stats();
                var row=String.join(",",fixture,""+west,""+east,phase,""+cells.size(),""+expected.size(),
                        ""+solid,""+air,""+materials,""+normals,""+errors.cardinality(),""+blocked.cardinality(),
                        ""+seam,""+duplicates,""+raw,""+(after.cold()-before.cold()),""+(after.reused()-before.reused()),
                        ""+(after.leaves()-before.leaves()),""+(after.parents()-before.parents()),
                        ""+(after.cuts()-before.cuts()),""+(after.meshes()-before.meshes()),""+(after.seams()-before.seams()));
                assertEquals(0,solid+air+materials+normals+seam+duplicates+errors.cardinality(),row);
                if(!phase.equals("initial")) {
                    assertEquals(1,after.reused()-before.reused(),row);
                    assertEquals(1,after.seams()-before.seams(),row);
                }
                lines.add(row);
            }
        }
        assertEquals(151,lines.size());
        Files.write(Path.of("voxel-core","target","density-hierarchy.csv"),lines);
    }
}
