package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.model.*;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.util.Random;

class VoxelModelTest {
    @Test
    void octreeMergesUniformRegionsAndSnapshotsRemainIndependent() throws Exception {
        SparseVoxelOctree tree = new SparseVoxelOctree(32);
        tree.fill(0, 0, 0, 32, 32, 32, 0xff554433);
        assertEquals(1, tree.nodes());
        assertEquals(32768, tree.occupied());
        var snapshot = tree.copy();
        tree.set(15, 17, 19, 0);
        assertEquals(32767, tree.occupied());
        assertEquals(0xff554433, snapshot.get(15, 17, 19));
        assertEquals(0, tree.get(15, 17, 19));
        tree.set(15, 17, 19, 0xff554433);
        assertEquals(1, tree.nodes());
        tree.freeze();
        assertThrows(IllegalStateException.class, () -> tree.set(0, 0, 0, 0));
        SparseVoxelOctree copy = tree.copy();
        copy.set(0, 0, 0, 0);
        assertEquals(0xff554433, tree.get(0, 0, 0));
        var bytes = new ByteArrayOutputStream();
        tree.write(new DataOutputStream(bytes));
        assertEquals(6, bytes.size());
        var loaded =
                SparseVoxelOctree.read(
                        new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        assertEquals(1, loaded.nodes());
        assertEquals(32768, loaded.occupied());
    }

    @Test
    void randomEditsSurviveOctreeSerializationAndInvalidDataIsRejected() throws Exception {
        SparseVoxelOctree tree = new SparseVoxelOctree(16);
        int[] dense = new int[4096];
        Random r = new Random(42);
        for (int i = 0; i < 1500; i++) {
            int x = r.nextInt(16),
                    y = r.nextInt(16),
                    z = r.nextInt(16),
                    c = r.nextBoolean() ? 0 : 0xff336699;
            tree.set(x, y, z, c);
            dense[x + 16 * y + 256 * z] = c;
        }
        var bytes = new ByteArrayOutputStream();
        tree.write(new DataOutputStream(bytes));
        var loaded =
                SparseVoxelOctree.read(
                        new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        for (int x = 0; x < 16; x++)
            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    assertEquals(dense[x + 16 * y + 256 * z], loaded.get(x, y, z));
        assertThrows(
                IOException.class,
                () ->
                        SparseVoxelOctree.read(
                                new DataInputStream(new ByteArrayInputStream(new byte[] {3, 2}))));
        byte[] malicious = new byte[10];
        malicious[0] = 8;
        java.util.Arrays.fill(malicious, 1, 10, (byte) 2);
        assertThrows(
                IOException.class,
                () ->
                        SparseVoxelOctree.read(
                                new DataInputStream(new ByteArrayInputStream(malicious))));
        assertThrows(IllegalArgumentException.class, () -> new ModelDefinition("../escape", tree));
    }

    @Test
    void flowerPotHasHolesPrecisePickingAndCompactSurface() throws Exception {
        var model = ModelGenerators.flowerPot();
        var tree = model.voxels();
        assertTrue(tree.occupied() > 1000);
        assertFalse(tree.intersects(.9f, .2f, .4f, .99f, .3f, .6f));
        assertFalse(tree.intersects(.60f, .34f, .49f, .62f, .36f, .51f));
        assertTrue(tree.intersects(.76f, .34f, .49f, .80f, .36f, .51f));
        assertNull(tree.raycast(.95f, .35f, 2, 0, 0, -1, 0, 3));
        var hit = tree.raycast(.5f, .35f, 2, 0, 0, -1, 0, 3);
        assertNotNull(hit);
        assertEquals(1, hit.nz());
        assertTrue(hit.distance() > 1 && hit.distance() < 2);
        var geometry = ModelMesher.mesh(tree);
        assertTrue(geometry.quads() < tree.occupied());
        var bytes = new ByteArrayOutputStream();
        model.write(new DataOutputStream(bytes));
        assertTrue(bytes.size() < 32768 * 4 / 5);
        assertEquals(
                model.fingerprint(),
                ModelDefinition.read(
                                new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())))
                        .fingerprint());
    }

    @Test
    void greedyMeshCullsInteriorsPreservesColorsAndHasOutwardWinding() throws Exception {
        SparseVoxelOctree tree = new SparseVoxelOctree(8);
        tree.fill(0, 0, 0, 8, 8, 8, 0xffd08040);
        var geometry = ModelMesher.mesh(tree);
        assertEquals(6, geometry.quads());
        for (int face = 0; face < 6; face++) {
            int o = face * 36;
            Vector3f
                    a =
                            new Vector3f(
                                    geometry.vertices()[o],
                                    geometry.vertices()[o + 1],
                                    geometry.vertices()[o + 2]),
                    b =
                            new Vector3f(
                                    geometry.vertices()[o + 9],
                                    geometry.vertices()[o + 10],
                                    geometry.vertices()[o + 11]),
                    c =
                            new Vector3f(
                                    geometry.vertices()[o + 18],
                                    geometry.vertices()[o + 19],
                                    geometry.vertices()[o + 20]);
            Vector3f normal =
                    new Vector3f(
                            geometry.vertices()[o + 3],
                            geometry.vertices()[o + 4],
                            geometry.vertices()[o + 5]);
            assertTrue(b.sub(a).cross(c.sub(a)).dot(normal) > 0);
            assertEquals(208 / 255f, geometry.vertices()[o + 6], 1e-6);
        }
        tree = new SparseVoxelOctree(8);
        tree.set(1, 1, 1, 0xffff0000);
        tree.set(2, 1, 1, 0xff00ff00);
        assertEquals(10, ModelMesher.mesh(tree).quads());
    }

    @Test
    void modelSnapshotsKeepStableIdsAndIndependentRegistration() throws Exception {
        var source = new ModelLibrary();
        var definition = ModelGenerators.flowerPot();
        definition.voxels().set(0, 0, 0, 0xffabcdef);
        var first = source.register(definition, "alice");
        var snapshot = source.copy();
        assertEquals(source.revision(), snapshot.revision());
        assertSame(first.definition(), snapshot.get(first.id()).definition());
        assertEquals(first.id(), snapshot.find(definition));
        assertThrows(RuntimeException.class,
                () -> snapshot.get(first.id()).definition().voxels().set(0, 0, 0, 0));
        definition.voxels().set(1, 0, 0, 0xff123456);
        var second = snapshot.register(definition, "bob");
        assertNull(source.get(second.id()));
        assertEquals(-1, source.find(definition));
        assertEquals(first.id(), source.find(first.definition()));
        assertEquals(source.revision() + 1, snapshot.revision());
        assertEquals(second.id(), source.register(definition, "alice").id());
    }

    private static SparseVoxelOctree threshold(boolean above) {
        var tree = new SparseVoxelOctree(32);
        // 1,362 isolated cubes, one two-colour domino and either another
        // domino (10 faces) or an L with three merged sides (11 faces).
        for (int i = 0; i < 1362; i++)
            tree.set(2 * (i % 16), 2 * (i / 16 % 16), 2 * (i / 256), 0xff123456);
        tree.set(0, 0, 20, 0xffabcdef);
        tree.set(1, 0, 20, 0xff123456);
        tree.set(0, 0, 24, 0xffabcdef);
        tree.set(1, 0, 24, above ? 0xffabcdef : 0xff123456);
        if (above) tree.set(1, 1, 24, 0xff123456);
        return tree;
    }

    @Test void pageBreakPreservesOrderColoursAndWinding() throws Exception {
        for (boolean above : new boolean[]{false, true}) {
            var tree = threshold(above);
            int count = above ? 8193 : 8192;
            var reference = ModelMesher.mesh(32, tree::get, count);
            assertEquals(count, reference.quads());
            assertEquals(new ModelMesher.Cost(count, above ? 2 : 1, count * 168L),
                    ModelMesher.preflight(tree));
            int[] first = {0};
            ModelMesher.pages(tree, page -> {
                int base = first[0];
                assertEquals(Math.min(8192, count - base), page.quads());
                assertArrayEquals(java.util.Arrays.copyOfRange(reference.vertices(), base * 36,
                        (base + page.quads()) * 36), page.vertices());
                for (int i = 0; i < page.indices().length; i++) {
                    assertTrue(page.indices()[i] >= 0 && page.indices()[i] < page.quads() * 4);
                    assertEquals(reference.indices()[base * 6 + i], base * 4 + page.indices()[i]);
                }
                first[0] += page.quads();
            });
            assertEquals(count, first[0]);
            var problem = assertThrows(IOException.class, () -> ModelMesher.mesh(32, tree::get, count - 1));
            assertTrue(problem.getMessage().contains(Integer.toString(count - 1)));
        }
    }

    @Test void maximumModelRoundTripsAndKeepsImmutableIdentity() throws Exception {
        var tree = new SparseVoxelOctree(32);
        for (int x = 0; x < 32; x++) for (int y = 0; y < 32; y++) for (int z = 0; z < 32; z++)
            if ((x + y + z) % 2 == 0) tree.set(x, y, z, 0xff336699);
        assertEquals(new ModelMesher.Cost(98304, 12, 16515072), ModelMesher.preflight(tree));
        int[] pages = {0};
        ModelMesher.pages(tree, page -> {
            pages[0]++;
            assertEquals(8192, page.quads());
            float[] v = page.vertices();
            for (int i = 0; i < v.length; i += 9) {
                for (int k = 0; k < 3; k++) assertTrue(v[i+k] >= 0 && v[i+k] <= 1);
                assertEquals(.2f, v[i+6]);
                assertEquals(.4f, v[i+7]);
                assertEquals(.6f, v[i+8]);
            }
        });
        assertEquals(12, pages[0]);
        var definition = new ModelDefinition("Checker", tree);
        var library = new ModelLibrary();
        var entry = library.register(definition, "alice");
        assertEquals(entry, library.register(definition, "alice"));
        var packet = new ByteArrayOutputStream();
        library.write(new DataOutputStream(packet));
        var restored = ModelLibrary.read(new DataInputStream(new ByteArrayInputStream(packet.toByteArray())));
        assertEquals(entry.id(), restored.find(definition));
        assertThrows(IOException.class, () -> restored.accept(entry));
        tree.set(0,0,0,0);
        assertEquals(0xff336699, entry.definition().voxels().get(0,0,0));
        assertThrows(IllegalStateException.class,
                () -> restored.get(entry.id()).definition().voxels().set(0,0,0,0));
        assertThrows(IOException.class, () -> ModelMesher.preflight(new SparseVoxelOctree(64)));
        ModelMesher.pages(new SparseVoxelOctree(8), p -> fail("Empty draft emitted geometry"));
    }
}
