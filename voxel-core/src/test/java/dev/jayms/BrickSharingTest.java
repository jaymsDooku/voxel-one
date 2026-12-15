package dev.jayms;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import dev.jayms.net.model.BrickVolume;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BrickSharingTest {
    @Test void equalRawHashesStillCompareEveryBit() {
        // Arrays.hashCode multiplies by 31. Adjacent changes of +1 and -31 cancel.
        for(int edge:new int[]{8,16}) for(int colors:new int[]{0,2,4096}) {
            try(var pool=new BrickVolume.Pool(false)) {
                BrickVolume.Source source=(x,y,z)->{
                    int i=x+edge*(y+edge*z);
                    return i==0 ? 1 : i==1 ? 32 : colors==0 ? 0 : 0xfe000000|(i%colors);
                };
                var a=BrickVolume.build(edge,edge,source,pool);
                var b=BrickVolume.build(edge,edge,(x,y,z)-> y==0 && z==0 && x<2 ? (x==0 ? 2 : 1)
                        : source.get(x,y,z),pool);
                assertEquals(2,pool.stats().unique());
                assertEquals(1,pool.stats().collisions());
                assertEquals(32,a.get(1,0,0));
                assertEquals(1,b.get(1,0,0));
                BrickVolume.build(edge,edge,source,pool);
                assertEquals(1,pool.stats().hits());
            }
        }
    }

    @Test void copiedGroupAndLeafDetachWithoutAlteringSiblingsOrClosedSnapshots() {
        for (boolean group:new boolean[]{false,true}) {
            BrickVolume initial,changed;
            try(var pool=new BrickVolume.Pool(group)) {
                initial=BrickVolume.build(64,16,(x,y,z)->(x&15)+16*(y&15)+256*(z&15),pool);
                assertEquals(1,initial.retained().leaves());
                assertEquals(group ? 1 : 0,pool.stats().groups());
                changed=initial.with(33,18,51,-1,pool);
                assertEquals(2,changed.retained().leaves());
                assertSame(initial,initial.with(0,0,0,0,pool));
                assertEquals(801,changed.get(1,2,3));
            }
            assertEquals(801,initial.get(33,18,51));
            assertEquals(-1,changed.get(33,18,51));
            assertEquals(801,changed.get(49,18,51));
        }
    }

    @Test void saturationBypassesUniqueDirectLeavesWithoutDroppingTheirValues() {
        try(var pool=new BrickVolume.Pool(true)) {
            var volume=BrickVolume.build(128,16,(x,y,z)->x+128*(y+128*z),pool);
            assertTrue(pool.stats().bypasses()>0);
            assertTrue(pool.stats().retainedBytes()<=4L<<20);
            assertEquals(128*128*128-1,volume.get(127,127,127));
            assertEquals(512,volume.retained().leaves());
        }
    }

    @Test void detachedReadsShareWithinOneWorldAndSurviveClose() throws Exception {
        String old=System.getProperty("voxel.shareBricks");
        System.setProperty("voxel.shareBricks","true");
        try {
            ChunkSnapshot snapshot;
            BrickVolume.Pool pool;
            try(var first=new World();var other=new World()) {
                assertNotSame(first.bricks,other.bricks);
                pool=first.bricks;
                var pos=new ChunkPos(0,0,0);
                var chunk=new Chunk();
                first.addChunk(pos,chunk);
                for(int x=0;x<3;x++) chunk.apply(new Protocol.Edit(x,0,0,Blocks.piece(Blocks.LED,4),4,0,0,0)
                        .withColor(0x123456));
                snapshot=new ChunkSnapshot(first,pos,chunk);
                var worker=CompletableFuture.supplyAsync(()->snapshot.value(16,0,0));
                assertEquals(0xfe123456,chunk.value(0,0,0));
                assertEquals(0xfe123456,worker.get(5,TimeUnit.SECONDS));
                assertEquals(1,pool.stats().hits());
                assertEquals(0,other.bricks.stats().unique());
                chunk.setBlock(1,0,0,Blocks.AIR);
                assertEquals(0,chunk.value(16,0,0));
                assertEquals(0xfe123456,snapshot.value(16,0,0));
            }
            assertEquals(0,pool.stats().unique());
            assertEquals(0xfe123456,snapshot.value(32,0,0));
            assertEquals(0,pool.stats().unique());
        } finally {
            if (old==null) System.clearProperty("voxel.shareBricks");
            else System.setProperty("voxel.shareBricks",old);
        }
    }
}
