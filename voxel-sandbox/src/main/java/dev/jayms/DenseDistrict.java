package dev.jayms;

import dev.jayms.net.*;
import dev.jayms.physics.VoxelQueries;
import dev.jayms.player.Player;
import org.joml.Vector3f;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.model.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import static dev.jayms.net.Blocks.*;

/** Reproducible benchmark neighbourhood in an ordinary editable sandbox save. */
public final class DenseDistrict {
    public static final long SEED=748291;
    public static final int VERSION=3;
    public static final Edit PANEL=new Edit(6,28,17,LED).withColor(0xff0808);
    public static final Edit BLUE=PANEL.withColor(0x0808ff);
    private final SurvivalWorld save;

    private DenseDistrict(SurvivalWorld save) { this.save=save; }

    public static SurvivalWorld create(Path path) throws IOException {
        if (Files.exists(path)) throw new IOException("Expected a fresh district save");
        var save=new SurvivalWorld(path,SEED,VERSION);
        new DenseDistrict(save).build();
        save.save();
        return save;
    }

    private void put(int x,int y,int z,int type) { put(new Edit(x,y,z,type)); }
    private void put(Edit edit) { WorldVoxels.remember(save.edits,edit); }

    private void build() throws IOException {
        int window=save.models.register(ModelGenerators.arcadeWindow(),"offline").id();
        var terrain=new Terrain(SEED,VERSION);
        for (int x=-31;x<=47;x++) for (int z=-11;z<=67;z++) {
            for (int y=terrain.surfaceHeight(x,z)+1;y<26;y++) put(x,y,z,STONE);
            int dx=Math.abs(Math.floorMod(x,16)-8),dz=Math.abs(Math.floorMod(z+4,16)-8);
            boolean park=Math.abs(x-8)<=5 && Math.abs(z-28)<=5;
            int type=park ? GRASS : dx<=5 && dz<=5 ? PLANKS : dx==6 || dz==6 ? STONE : ASPHALT;
            if (dx==8 && z%4==0 || dz==8 && x%4==0) type=SAND;
            put(x,26,z,type);
            for(int y=27;y<=36;y++) if(terrain.block(x,y,z)!=AIR) put(x,y,z,AIR);
        }
        for(int i=0;i<5;i++) for(int j=0;j<5;j++) {
            if (i==2 && j==2) continue; // park and spawn
            building(-24+i*16,-4+j*16,5*i+j,window);
        }
        for(int x:new int[]{4,12}) for(int z:new int[]{26,30}) {
            for(int y=27;y<=30;y++) put(x,y,z,WOOD);
            for(int a=-1;a<=1;a++) for(int b=-1;b<=1;b++) put(x+a,31,z+b,LEAVES);
            put(x,32,z,LEAVES);
        }
        put(PANEL);
    }

    private void building(int cx,int cz,int id,int window) {
        int floors=2+(id*7+id/5)%4;
        int wall=switch(id%4) { case 0 -> BRICKS; case 1 -> SAND; case 2 -> STONE; default -> PLANKS; };
        for(int f=0;f<floors;f++) {
            int floor=26+5*f;
            for(int dx=-5;dx<=5;dx++) for(int dz=-5;dz<=5;dz++) {
                int x=cx+dx,z=cz+dz;
                boolean edge=Math.abs(dx)==5 || Math.abs(dz)==5;
                if (dx!= -4+f%2 || dz< -2 || dz>2)
                    put(x,floor+5,z,edge ? WOOD : f+1==floors ? STONE : PLANKS);
                if (!edge) continue;
                for(int h=1;h<=4;h++) {
                    if (f==0 && dz==5 && Math.abs(dx)<=1 && h<=3) continue;
                    boolean bay=h>=2 && h<=3;
                    int material=wall;
                    if (Math.abs(dx)==5 && Math.abs(dz)==5) material=WOOD;
                    else if (bay && dz==5 && (Math.abs(dx)==3 || Math.abs(dx)==4)) material=window;
                    else if (bay && (dz== -5 && Math.abs(dx)%3==1 || Math.abs(dx)==5 && Math.abs(dz)%3==1))
                        material=GLASS;
                    put(x,floor+h,z,material);
                }
            }
            // Alternating flights with open landings and desks inside each storey.
            for(int h=1;h<=5;h++) put(cx-4+f%2,floor+h,cz+(f%2==0?1:-1)*(h-3),PLANKS);
            for (int x=1;x<=3;x++) put(cx+x,floor+1,cz-2,WOOD);
            put(new Edit(cx,floor+4,cz+5,LED).withColor(0x404040|((id*4+f+1)*0x9e3779&0xbfbfbf)));
            for (int dx:new int[]{-2,2}) {
                // A real eighth-block stone corbel under each balcony.
                put(new Edit(cx+dx,floor+4,cz+6,piece(STONE,1),1,0,1,0));
            }
        }
        int top=26+5*floors;
        for(int i=-5;i<=5;i++) for (int sign:new int[]{-1,1}) {
            put(cx+i,top+1,cz+5*sign,wall);
            put(cx+5*sign,top+1,cz+i,wall);
        }
    }

    /** Canonical by edit key. Undo can move a restored whole block to the end. */
    public static String digest(SurvivalWorld state) throws IOException {
        try {
            var hash=MessageDigest.getInstance("SHA-256");
            try(var out=new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),hash))) {
                out.writeLong(state.seed);
                out.writeInt(state.generatorVersion);
                state.models.write(out);
                for(var edit:new TreeMap<>(state.edits).values()) edit.write(out);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch(NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static boolean fixed(ChunkPos p) {
        return p.chunkX()>=-3 && p.chunkX()<=3 && p.chunkZ()>=-2 && p.chunkZ()<=4;
    }

    public record Count(int chunks,long occupied,long nodes,int windows) {}
    public static Count count(World world,boolean districtOnly) {
        long cells=0,nodes=0;
        int chunks=0,windows=0;
        var window=world.models().get(9).definition().voxels();
        if (window.size()!=16) throw new IllegalStateException("Expected a 16³ window");
        int correction=4096-window.occupied();
        for(var entry:world.getLoadedChunks().entrySet()) {
            if (districtOnly && !fixed(entry.getKey())) continue;
            var chunk=entry.getValue();
            cells+=chunk.occupiedCells();
            nodes+=chunk.logicalNodes();
            for(int type:chunk.models().values()) {
                if (type!=9) throw new IllegalStateException("Unexpected model");
                cells-=correction;
                windows++;
            }
            chunks++;
        }
        return new Count(chunks,cells,nodes,windows);
    }

    // Normalized time, x, feet y, z, yaw, pitch. Travel through the open front,
    // turn in the lobby, leave again and rise over the street before circling.
    private static final float[][] PATH={
        {0,6.5f,27.01f,21.5f,-90,0},{.34f,6.5f,27.01f,21.5f,-90,0},
        {.39f,8.5f,27.01f,21,-90,0},{.47f,8.5f,27.01f,12,-90,0},
        {.55f,8.5f,27.01f,12,90,-6},{.62f,8.5f,27.01f,21,90,0},
        {.68f,16.5f,28,21,180,0},{.75f,16.5f,57,21,220,-42},
        {.84f,36,61,-3,142,-38},{.92f,-12,61,8,42,-42},
        {.97f,8.5f,56,21,-90,-45},{1,8.5f,27.01f,21,-90,0}
    };

    public static final int ROUTE_MASK=(1<<(PATH.length-1))-1;
    public record View(Vector3f position,float yaw,float pitch,int segment) {}

    public static View camera(float time) {
        int i=1;
        while (i<PATH.length-1 && time>=PATH[i][0]) i++;
        float[] a=PATH[i-1],b=PATH[i];
        float mix=(time-a[0])/(b[0]-a[0]);
        var pos=new Vector3f(a[1],a[2],a[3]).lerp(new Vector3f(b[1],b[2],b[3]),mix);
        return new View(pos,a[4]+mix*(b[4]-a[4]),a[5]+mix*(b[5]-a[5]),i-1);
    }

    public static int checkRoute(World world) {
        float r=Player.RADIUS;
        int samples=4096;
        for(int i=0;i<=samples;i++) {
            var p=camera((float)i/samples).position();
            if (VoxelQueries.collides(world,new VoxelQueries.Box(p.x-r,p.y,p.z-r,p.x+r,p.y+Player.HEIGHT,p.z+r)))
                throw new AssertionError("Blocked route "+i+" at "+p);
        }
        return samples+1;
    }

    /** Sample both indexed surfaces and collision rays across the road at X=16. */
    public static int checkRoad(World world) {
        int checked=0;
        for(int x:new int[]{15,16}) {
            var pos=ChunkPos.fromBlock(x,26,20);
            var data=MeshDataGenerator.generate(world.getLoadedChunks().get(pos));
            float[] v=data.vertices();
            for(int i=0;i<64;i++) {
                float wx=x==15 ? 15.999f : 16.001f,wz=19+(i+.5f)/16;
                var hit=BlockRaycaster.cast(world,new org.joml.Vector3f(wx,29,wz),new org.joml.Vector3f(0,-1,0),4);
                if(hit==null || hit.y()!=26 || hit.normalY()!=1) throw new AssertionError("Wrong road hit "+hit);
                int found=0;
                for(int k=0;k<data.indices().length;k+=6) {
                    int a=data.indices()[k]*9,b=data.indices()[k+2]*9;
                    if (v[a+4]!=1 || v[a+1]+16!=27) continue;
                    float u=wx-16*pos.chunkX(),w=wz-16*pos.chunkZ();
                    if(u>Math.min(v[a],v[b]) && u<Math.max(v[a],v[b]) &&
                            w>Math.min(v[a+2],v[b+2]) && w<Math.max(v[a+2],v[b+2])) found++;
                }
                if (found!=1) throw new AssertionError("Road seam "+wx+","+wz+" faces="+found);
                checked++;
            }
        }
        return checked;
    }

    public static String audit(World world,SurvivalWorld state) {
        Count fixed=count(world,true);
        if (fixed.chunks()!=490 || fixed.occupied()<=2_000_000_000L)
            throw new IllegalStateException("Incomplete district "+fixed);
        var roots=new ArrayList<SparseVoxelOctree>();
        world.getLoadedChunks().forEach((p,c)->{if (fixed(p)) roots.add(c.snapshot());});
        var window=world.models().get(9).definition().voxels();
        roots.add(window);
        long authored=0;
        var colors=new HashSet<Integer>();
        for (var edit:state.edits.values()) {
            if(world.regionValue(edit)!=WorldVoxels.encode(edit)) throw new AssertionError("Lost edit "+edit);
            if (edit.type()==AIR) continue;
            colors.add(WorldVoxels.encode(edit));
            authored+=edit.type()==9 ? window.occupied() : 4096L>>(3*edit.depth());
        }
        return "fixed="+fixed+" authored_cells="+authored+" remaining_generated_cells="+(fixed.occupied()-authored)
                +" distinct_edit_codes="+colors.size()+" overrides="+state.edits.size()
                +" model_cells_once="+window.occupied()+" "+SparseVoxelOctree.storage(roots)
                +" pool="+(world.bricks==null ? "off" : world.bricks.stats());
    }
}
