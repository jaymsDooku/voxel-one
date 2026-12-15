package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.HashSet;
import org.junit.jupiter.api.Test;

class DensityBenchmarkTest {
    @Test void realMeshes() {
        for (int version : new int[]{3, 6}) {
            var solid = DensityFixtures.solid(version);
            assertEquals(16_777_216L, solid.occupied());
            checkMesh(solid, 6, 1296);

            var checker = DensityFixtures.checker(version, 1);
            assertEquals(2048, checker.occupied());
            checkMesh(checker, 12_288, 2_654_208);

            var rich = DensityFixtures.rich(version);
            assertEquals(32_768, rich.occupied());
            var materials = new HashSet<Integer>();
            for (int x = 0; x < 64; x++)
                for (int y = 0; y < 32; y++)
                    for (int z = 0; z < 16; z++)
                        materials.add(rich.chunk().material(x, y, z));
            assertEquals(6, materials.size());
            assertEquals("OK", DensityBenchmark.measure(rich.chunk(), MeshDataGenerator::generate).outcome());
        }
    }

    private static void checkMesh(DensityFixtures.Scene scene, long quads, long bytes) {
        var r = DensityBenchmark.measure(scene.chunk(), MeshDataGenerator::generate);
        assertEquals(quads, r.quads());
        assertEquals(bytes, r.bytes());
        assertTrue(r.fits());
        assertEquals("OK", r.outcome());
    }

    @Test void onlyTypedLimitsAreReported() {
        Chunk chunk = new Chunk();
        for (var limit : MeshDataGenerator.Limit.values()) {
            var r = DensityBenchmark.measure(chunk, ignored -> {
                throw new MeshDataGenerator.BudgetExceeded(limit);
            });
            assertEquals(limit + "_LIMIT", r.outcome());
            assertNull(r.quads());
            assertNull(r.bytes());
            assertNull(r.fits());
        }
        assertThrows(IllegalStateException.class, () -> DensityBenchmark.measure(chunk, ignored -> {
            throw new IllegalStateException("Chunk mesh exceeds bounded vertex budget");
        }));
        assertThrows(AssertionError.class, () -> DensityBenchmark.measure(chunk,
                ignored -> new MeshData(new float[0], new int[5])));
    }

    @Test void packedRoundTrip() {
        var size = PackedDensityVolume.size(2, 1);
        var slabs = PackedDensityVolume.fill(2, 1);
        var verified = PackedDensityVolume.verify(slabs, size);
        assertEquals(960, verified.size().occupied());
        assertEquals(64, verified.histogram()[0]);
        assertEquals(1024, Arrays.stream(verified.histogram()).sum());
        slabs[0][100] ^= 0x10;
        assertThrows(AssertionError.class, () -> PackedDensityVolume.verify(slabs, size));
    }

    @Test void largestSizeUsesLongCounts() {
        assertEquals(new PackedDensityVolume.Size(4_194_304, 1_073_741_824, 2_147_483_648L, 2_013_265_920),
                PackedDensityVolume.size(128, PackedDensityVolume.BRICKS));
    }
}
