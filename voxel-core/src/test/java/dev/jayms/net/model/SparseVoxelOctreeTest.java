package dev.jayms.net.model;

import dev.jayms.net.Blocks;
import dev.jayms.net.TerrainCell;
import dev.jayms.net.WorldVoxels;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SparseVoxelOctreeTest {
    private static final int BLUE = 0xff1324ea, WHITE = 0xffffffff, TERRAIN = 0xfe112233;

    private static byte[] bytes(SparseVoxelOctree tree) throws IOException {
        var out = new ByteArrayOutputStream();
        tree.write(new DataOutputStream(out));
        return out.toByteArray();
    }

    private static SparseVoxelOctree read(byte[] data) throws IOException {
        return SparseVoxelOctree.read(new DataInputStream(new ByteArrayInputStream(data)));
    }

    @Test void mixedEditsAgainstMapAndOriginalWireFormat() throws Exception {
        var random = new Random(17652);
        var digest = MessageDigest.getInstance("SHA-256");
        for (int n=1; n<=256; n*=2) {
            var tree = new SparseVoxelOctree(n);
            var expected = new HashMap<Integer,Integer>();
            for (int i=0; i<400; i++) {
                int x=random.nextInt(n), y=random.nextInt(n), z=random.nextInt(n);
                int color=i%4==0 ? 0 : random.nextInt() | 0xff000000;
                int width=1;
                if (i%5==0) {
                    width=Math.min(3,n-Math.max(x,Math.max(y,z)));
                    if (i%7==0) color=TERRAIN;
                    tree.fill(x,y,z,x+width,y+width,z+width,color);
                } else {
                    tree.set(x,y,z,color);
                    tree.set(x,y,z,color);
                }
                for (int a=x; a<x+width; a++) for (int b=y; b<y+width; b++) for (int c=z; c<z+width; c++) {
                    int key=a | b<<8 | c<<16;
                    if (color==0) expected.remove(key);
                    else expected.put(key,color);
                    assertEquals(color,tree.get(a,b,c));
                }
                if (i%41==0) {
                    int a=random.nextInt(n), b=random.nextInt(n), c=random.nextInt(n);
                    assertEquals(expected.getOrDefault(a | b<<8 | c<<16,0),tree.get(a,b,c));
                    assertEquals(expected.size(),tree.occupied());
                }
            }
            byte[] wire=bytes(tree);
            digest.update(wire);
            var decoded=read(wire);
            assertArrayEquals(wire,bytes(decoded));
            assertEquals(tree.leaves(),decoded.leaves());
            assertEquals(expected.size(),decoded.occupied());
            expected.forEach((k,v) -> assertEquals(v,decoded.get(k&255,k>>>8&255,k>>>16)));
        }
        // Captured on f8fcfc5 before changing point traversal.
        assertEquals("7aabd3df7c60990329112068b2b9944243239b2b304c3a13a15a5c9517bed11f",HexFormat.of().formatHex(digest.digest()));
    }

    @Test void sharedPathsRemainIndependentInBothDirections() throws IOException {
        var cells = new TerrainCell[4096];
        cells[0]=TerrainCell.full(Blocks.STONE);
        var tree=SparseVoxelOctree.generated(cells);
        assertEquals(WorldVoxels.encode(Blocks.STONE),tree.get(15,15,15));
        tree.set(13,9,11,BLUE);
        var sibling=tree.copy();
        var region=tree.region(8,8,8,8);
        var nested=region.region(4,0,0,4);
        byte[] original=bytes(tree);
        tree.set(13,9,11,0);
        assertArrayEquals(original,bytes(sibling));
        sibling.set(13,9,11,WHITE);
        assertEquals(0,tree.get(13,9,11));
        assertEquals(BLUE,region.get(5,1,3));
        region.set(5,1,3,0);
        assertEquals(BLUE,nested.get(1,1,3));
        nested.set(1,1,3,WHITE);
        assertEquals(0,region.get(5,1,3));
        assertEquals(WHITE,sibling.get(13,9,11));
        var frozen=sibling.freeze();
        var snapshot=bytes(frozen);
        var editable=frozen.copy();
        editable.fill(0,0,0,16,16,16,0);
        frozen.region(0,0,0,16).set(13,9,11,0);
        assertArrayEquals(snapshot,bytes(frozen));
        assertThrows(IllegalStateException.class,()->frozen.set(0,0,0,0));
        assertThrows(IllegalStateException.class,()->frozen.fill(0,0,0,1,1,1,0));
    }

    @Test void collapseAndValidation() throws IOException {
        var tree=new SparseVoxelOctree(256);
        tree.fill(0,0,0,256,256,256,BLUE);
        tree.set(255,0,171,0);
        tree.set(255,0,171,BLUE);
        assertEquals(1,tree.nodes());
        assertEquals(BLUE,tree.uniform(0,0,0,256));
        tree.fill(0,0,0,256,256,256,0);
        tree.set(0,255,0,WHITE);
        tree.set(0,255,0,0);
        assertTrue(tree.isEmpty());
        assertEquals(0,tree.get(-1,0,0));
        assertEquals(0,tree.get(0,0,256));
        assertThrows(IndexOutOfBoundsException.class,()->tree.set(0,256,0,BLUE));
        assertThrows(IllegalArgumentException.class,()->tree.set(0,0,0,TERRAIN));
        assertThrows(IllegalArgumentException.class,()->tree.region(1,0,0,2));
        assertThrows(IllegalArgumentException.class,()->new SparseVoxelOctree(3));
        assertThrows(IOException.class,()->read(new byte[]{1,2}));
        assertThrows(IOException.class,()->read(new byte[]{1,1,0,1,2,3}));
    }
}
