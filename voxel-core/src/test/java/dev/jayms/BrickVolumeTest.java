package dev.jayms;

import static dev.jayms.net.model.BrickVolume.Encoding.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import dev.jayms.net.WorldVoxels;
import dev.jayms.net.model.BrickVolume;
import dev.jayms.net.model.SparseVoxelOctree;
import java.util.Random;
import org.junit.jupiter.api.Test;

class BrickVolumeTest {
    @Test void allPaletteWidthsDirectAndSparseRoundTrip() {
        for (int edge : new int[]{8,16}) {
            int cells = edge * edge * edge;
            for (int count : new int[]{1,2,3,4,5,16,17,256,257}) {
                var volume = BrickVolume.build(edge, edge,
                        (x,y,z) -> 0xfe000000 | (x + edge * (y + edge * z)) % count);
                assertEquals(count == 1 ? UNIFORM : count > 256 ? DIRECT : PALETTE,
                        volume.encoding(0,0,0));
                int bits = count <= 2 ? 1 : count <= 4 ? 2 : count <= 16 ? 4 : count <= 256 ? 8 : 32;
                assertEquals(count == 1 ? 4 : (long) cells * bits / 8, volume.storage().payloadBytes());
                for (int i = 0; i < cells; i++)
                    assertEquals(0xfe000000 | i % count, volume.get(i % edge, i / edge % edge, i / edge / edge));
            }
            var air = BrickVolume.build(edge, edge, (x,y,z) -> 0);
            assertSame(air, air.with(0,0,0,0));
            var sparse = air.with(edge-1,edge-1,edge-1,-1).with(0,0,0,0xfe000000);
            assertEquals(SPARSE, sparse.encoding(0,0,0));
            assertEquals(0, air.get(0,0,0));
            assertEquals(-1, sparse.get(edge-1,edge-1,edge-1));
            assertEquals(0xfe000000, sparse.get(0,0,0));
            assertEquals(0, sparse.get(0,1,0));
            assertEquals(UNIFORM, sparse.with(0,0,0,0).with(edge-1,edge-1,edge-1,0).encoding(0,0,0));
        }
    }

    @Test void editsAndIndependentSnapshotsMatchPersistentOctree() {
        for (int edge : new int[]{8,16}) {
            int size = 80;
            var random = new Random(748291);
            var tree = new SparseVoxelOctree(128);
            var volume = BrickVolume.build(size, edge, (x,y,z) -> 0);
            for (int i = 0; i < 250; i++) {
                int x = random.nextInt(size), y = random.nextInt(size), z = random.nextInt(size);
                int raw = 0xfe000000 | random.nextInt(1 << 24);
                var old = volume;
                volume = volume.with(x,y,z,raw);
                assertEquals(tree.get(x,y,z), old.get(x,y,z));
                tree.fill(x,y,z,x+1,y+1,z+1,raw);
                assertEquals(raw, volume.get(x,y,z));
            }
            for (int z = 0; z < size; z++) for (int y = 0; y < size; y++) for (int x = 0; x < size; x++)
                assertEquals(tree.get(x,y,z), volume.get(x,y,z));
        }
    }

    @Test void rejectInvalidSizesAndCoordinatesBeforeFlattening() {
        for (int size : new int[]{-1,0,7,17,257,Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class, () -> BrickVolume.build(size,8,(x,y,z) -> 0));
        assertThrows(IllegalArgumentException.class, () -> BrickVolume.build(32,32,(x,y,z) -> 0));
        var v = BrickVolume.build(32,8,(x,y,z) -> 0);
        for (int bad : new int[]{Integer.MIN_VALUE,-1,32,Integer.MAX_VALUE}) {
            assertThrows(IndexOutOfBoundsException.class, () -> v.get(bad,0,0));
            assertThrows(IndexOutOfBoundsException.class, () -> v.with(0,bad,0,1));
            assertThrows(IndexOutOfBoundsException.class, () -> v.encoding(0,0,bad));
        }
    }

    @Test void gameReadsAndCapturedBordersUseExactRawValuesAcrossChanges() throws Exception {
        for (int version : new int[]{3,6}) try (var world = new World()) {
            Chunk left = new Chunk(), right = new Chunk();
            left.terrainVersion = right.terrainVersion = version;
            var pos = new ChunkPos(0,0,0);
            world.addChunk(pos, left);
            world.addChunk(new ChunkPos(1,0,0), right);
            int led = Blocks.piece(Blocks.LED,4);
            for (int i = 0; i < 320; i++)
                left.apply(new Protocol.Edit(15,2,3,led,4,i%16,i/16%16,i/256).withColor(i));
            right.apply(new Protocol.Edit(16,2,3,led,4,0,0,0).withColor(0x123456));
            var raw = left.snapshot();
            var cold = new ChunkSnapshot(world,pos,left);
            for (int z = 48; z < 64; z++) for (int y = 32; y < 48; y++) for (int x = 240; x < 256; x++) {
                assertEquals(raw.get(x,y,z), left.value(x,y,z));
                assertEquals(WorldVoxels.decode(raw.get(x,y,z)), left.material(x,y,z));
            }
            var warm = new ChunkSnapshot(world,pos,left);
            left.apply(new Protocol.Edit(15,2,3,led,4,0,0,0).withColor(0xffffff));
            right.setBlock(0,2,3,Blocks.STONE);
            assertEquals(0xfeffffff, left.value(240,32,48));
            assertEquals(Blocks.STONE, left.material(256,32,48));
            left.setBlock(15,2,3,Blocks.AIR);
            assertNull(left.editedSnapshot());
            assertEquals(0, left.value(240,32,48));
            for (var snapshot : new ChunkSnapshot[]{cold,warm}) {
                assertEquals(0xfe000000, snapshot.value(240,32,48));
                assertEquals(Blocks.LED, snapshot.material(240,32,48));
                assertEquals(0xfe123456, snapshot.value(256,32,48));
                assertEquals(0xfe00013f, snapshot.value(255,35,49));
            }
        }
    }

    @Test void reducedEngineReadbackMatchesIndependentPackedFixture() {
        for (int edge : new int[]{8,16}) {
            var result = BrickBenchmark.verify(1,edge);
            assertEquals(1L << 24, result.slots());
            assertEquals(15L << 20, result.occupied());
            assertEquals(1L << 23, result.payload());
            assertTrue(result.metadata() > 0);
            assertEquals(1L << 20, result.histogram()[0]);
        }
    }
}
