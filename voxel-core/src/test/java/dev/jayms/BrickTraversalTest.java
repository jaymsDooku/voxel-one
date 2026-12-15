package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.net.Blocks;
import dev.jayms.net.BrickEdits;
import dev.jayms.net.WorldVoxels;
import org.junit.jupiter.api.Test;

class BrickTraversalTest {
    private static final ChunkPos POS = new ChunkPos(0,0,0);

    @Test void preflightSelectsOnlyOverBudgetGeometry() {
        for (int version : new int[]{3,6}) {
            var within = DensityFixtures.checker(version,25).chunk();
            var over = DensityFixtures.checker(version,26).chunk();
            assertFalse(MeshDataGenerator.exceedsBudget(within));
            assertTrue(MeshDataGenerator.exceedsBudget(over));
            assertTrue(DetailedMeshScheduler.bytes(MeshDataGenerator.generate(MeshDataGenerator.coarse(over)))
                    + 65536L*4 < MeshDataGenerator.PAGE_QUADS * MeshDataGenerator.QUAD_BYTES);
        }
    }

    @Test void frozenPayloadAndPaletteMatchTheFineCellSource() throws Exception {
        try (var world = new World()) {
            var c = DensityFixtures.rich(6).chunk();
            c.setBlock(15,15,15,Blocks.GRANITE);
            world.addChunk(POS,c);
            var frozen = new ChunkSnapshot(world,POS,c,true);
            c.setBlock(0,0,0,Blocks.WATER);
            var data = BrickData.pack(frozen);
            assertNotNull(data);
            int[] words = data.slice(0,data.bytes()/4);
            assertEquals(Blocks.GRANITE,words[4095]);
            assertEquals(WorldVoxels.color(Blocks.GRANITE)&0xffffff, words[4096+Blocks.GRANITE]&0xffffff);
            for (int z=0;z<16;z++) for (int y=0;y<32;y++) for (int x=0;x<64;x++) {
                int address=words[(x>>4)+16*(y>>4)];
                int index=(x&15)+16*(y&15)+256*z;
                int value=words[address+index/4]>>>(8*(index&3)) & 255;
                assertEquals(frozen.material(x,y,z),value);
            }
            words[4095]=0;
            assertEquals(Blocks.GRANITE,data.slice(4095,1)[0]);
            assertNull(BrickData.pack(new ChunkSnapshot(world,POS,c,true)));
        }
    }

    @Test void refusesUnsupportedMaterialsAndOutOfRangePayloads() throws Exception {
        try (var world = new World()) {
            var c = new Chunk();
            world.addChunk(POS,c);
            for (int type : new int[]{Blocks.ICE,Blocks.WATER,Blocks.GLASS,Blocks.LED,Blocks.FLOWER_POT}) {
                c.setBlock(15,15,15,type);
                assertNull(BrickData.pack(new ChunkSnapshot(world,POS,c,true)));
            }
            c.setBlock(15,15,15,0);
            c.apply(BrickEdits.fine(255,255,255,Blocks.piece(Blocks.LED,4),0xabcdef));
            assertNull(BrickData.pack(new ChunkSnapshot(world,POS,c,true)));
            c.setBlock(15,15,15,0);
            for (int i=0;i<=BrickData.MAX_MIXED;i++) {
                c.apply(BrickEdits.fine((i%16)*16,(i/16)*16,0,Blocks.piece(Blocks.STONE,4),0));
                if (i+1==BrickData.MAX_MIXED) {
                    var data=BrickData.pack(new ChunkSnapshot(world,POS,c,true));
                    assertNotNull(data);
                    assertTrue(data.bytes() <= 65536*4);
                }
            }
            assertNull(BrickData.pack(new ChunkSnapshot(world,POS,c,true)));
        }
    }
}
