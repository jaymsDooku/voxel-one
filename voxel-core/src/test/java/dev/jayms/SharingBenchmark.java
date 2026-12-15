package dev.jayms;

import dev.jayms.net.model.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in. Equal occupancy and palette cardinality, distinct raw colours per unique leaf. */
class SharingBenchmark {
    private static final int SIZE=128;
    private static final int[] template=new int[4096];
    static {
        var tree=ModelGenerators.arcadeWindow().voxels();
        for(int i=0;i<4096;i++) template[i]=tree.get(i&15,i>>4&15,i>>8);
    }

    private static int cell(int x,int y,int z,boolean unique) {
        int value=template[(x&15)+16*(y&15)+256*(z&15)];
        int leaf=x/16+8*(y/16+8*(z/16));
        return value==0 || !unique ? value : value^(leaf*0x9e3779b9&0xffffff);
    }

    private static long median(long[] ns) { Arrays.sort(ns);return ns[ns.length/2]; }

    @Test void compare() throws Exception {
        var rows=new ArrayList<String>();
        rows.add("scene,sharing,unique_leaves,groups,hits,collisions,bypasses,payload,metadata,index,total,build_ns,scan_ns,checksum");
        for (boolean unique:new boolean[]{false,true}) {
            long expected=0;
            for(String mode:List.of("none","leaf","group")) {
                long[] build=new long[5],scan=new long[5];
                for(int pass=-2;pass<5;pass++) {
                    long start=System.nanoTime();
                    try(var pool=mode.equals("none") ? null : new BrickVolume.Pool(mode.equals("group"))) {
                        var volume=BrickVolume.build(SIZE,16,(x,y,z)->cell(x,y,z,unique),pool);
                        long ready=System.nanoTime();
                        long checksum=0;
                        for(int z=0;z<SIZE;z++) for(int y=0;y<SIZE;y++) for(int x=0;x<SIZE;x++)
                            checksum=31*checksum+volume.get(x,y,z);
                        long end=System.nanoTime();
                        if (pass<0) continue;
                        build[pass]=ready-start;
                        scan[pass]=end-ready;
                        if (mode.equals("none")) expected=checksum;
                        assertEquals(expected,checksum);
                        if (pass!=4) continue;
                        for(int z=0;z<SIZE;z++) for(int y=0;y<SIZE;y++) for(int x=0;x<SIZE;x++)
                            if(volume.get(x,y,z)!=cell(x,y,z,unique)) fail("Changed cell");
                        var stored=volume.retained();
                        var stats=pool==null ? new BrickVolume.Pool.Stats(0,0,0,0,0,0,0) : pool.stats();
                        assertEquals(unique || pool==null ? 512 : 1,stored.leaves());
                        assertEquals(0,stats.bypasses());
                        rows.add((unique?"unique":"repeated")+","+mode+","+stored.leaves()+","+stats.groups()+","
                                +stats.hits()+","+stats.collisions()+","+stats.bypasses()+","+stored.payloadBytes()+","
                                +stored.metadataBytes()+","+stats.indexBytes()+","+(stored.totalBytes()+stats.indexBytes())
                                +","+median(build)+","+median(scan)+","+checksum);
                    }
                }
            }
        }
        Files.write(Path.of("voxel-core/target/sharing.csv"),rows);
    }
}
