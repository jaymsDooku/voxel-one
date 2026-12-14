package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import dev.jayms.net.Protocol;
import dev.jayms.render.MaterialTextures;

import org.junit.jupiter.api.Test;

class MeshDataGeneratorTest {
    @Test
    void fractionalAndFullBlocksKeepSeparateVertexRanges() {
        Chunk chunk = new Chunk();
        chunk.apply(new Protocol.Edit(0, 0, 0, Blocks.piece(Blocks.GLASS, 1), 1, 0, 0, 0));
        chunk.setBlock(3, 0, 0, Blocks.STONE);
        MeshData mesh = MeshDataGenerator.generate(chunk);

        // Two isolated cubes. The fractional cube is emitted first.
        assertEquals(72, mesh.indices().length);
        assertEquals(48 * MeshData.VERTEX_FLOATS, mesh.vertices().length);
        assertEquals(48 * MeshData.SURFACE_FLOATS, mesh.surface().length);
        for (int i = 0; i < mesh.indices().length; i++) {
            int vertex = mesh.indices()[i];
            boolean glass = i < 36;
            assertTrue(glass ? vertex >= 0 && vertex < 24 : vertex >= 24 && vertex < 48);
            int surface = vertex * MeshData.SURFACE_FLOATS;
            assertEquals(glass ? .12f : .85f, mesh.surface()[surface + 1]);
            assertEquals(
                    MaterialTextures.layer(glass ? Blocks.GLASS : Blocks.STONE),
                    mesh.surface()[surface + 2]);
        }
    }

    @Test
    void reusingScratchDoesNotLeakFacesOrMutateEarlierMeshes() {
        Chunk chunk = new Chunk();
        for (int x = 0; x < 6; x++)
            for (int z = 0; z < 3; z++) chunk.setBlock(x, 0, z, Blocks.GRASS);
        MeshData first = MeshDataGenerator.generate(chunk);
        float[] vertices = first.vertices().clone();
        int[] indices = first.indices().clone();
        float[] surface = first.surface().clone();

        Chunk next = new Chunk();
        next.setBlock(15, 15, 15, Blocks.WATER);
        assertEquals(36, MeshDataGenerator.generate(next).indices().length);
        assertEquals(0, MeshDataGenerator.generate(new Chunk()).indices().length);
        assertArrayEquals(vertices, first.vertices());
        assertArrayEquals(indices, first.indices());
        assertArrayEquals(surface, first.surface());
    }
}
