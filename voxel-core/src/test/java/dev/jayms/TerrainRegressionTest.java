package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.net.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Real generators and meshes. Runs in the ordinary Linux and Windows Maven verify jobs. */
class TerrainRegressionTest {
    @Test void independentSamplesAgreeAcrossBothChunkAxes() throws Exception {
        int checked = 0, occupied = 0, air = 0;
        for (int i=0; i<32; i++) {
            long seed = 748291L + i * 104729L;
            int version = i%2 == 0 ? 5 : Terrain.snapshotVersion(i%17, AlpineSettings.Season.values()[(i/2)%4]);
            Terrain generator = new Terrain(seed,version), reference = new Terrain(seed,version);
            int x = (i*11)%39 - 19, z = -48 + i%7;
            int y = Math.floorDiv(reference.surfaceHeight(x*16,z*16),16);
            var corner = new ChunkPos(x,y,z);
            try (Chunk here = ChunkGenerator.generate(corner,generator)) {
                generator.clearCaches();
                try (Chunk west = ChunkGenerator.generate(new ChunkPos(x-1,y,z),generator);
                     Chunk north = ChunkGenerator.generate(new ChunkPos(x,y,z-1),generator)) {
                    for (int along=15; along>=0; along--) for (int dy=15; dy>=0; dy--) {
                        int wy = y*16+dy;
                        int[] actual = {west.getBlock(15,dy,along), here.getBlock(0,dy,along),
                                north.getBlock(along,dy,15), here.getBlock(along,dy,0)};
                        int[] expected = {reference.block(x*16-1,wy,z*16+along), reference.block(x*16,wy,z*16+along),
                                reference.block(x*16+along,wy,z*16-1), reference.block(x*16+along,wy,z*16)};
                        assertArrayEquals(expected,actual,"seed "+seed+" at "+corner);
                        for (int type : actual) {
                            checked++;
                            if (type == 0) air++; else occupied++;
                        }
                    }
                }
            }
        }
        assertEquals(32768,checked);
        assertTrue(occupied > 5000 && air > 5000);
    }

    private int workload() throws Exception {
        int indices = 0;
        for (int i=0; i<3; i++) {
            var terrain = new Terrain(748291 + i,5);
            int x = -32 + 16*i, z = -784 + 32*i;
            int y = Math.floorDiv(terrain.surfaceHeight(x,z),16);
            try (var chunk = ChunkGenerator.generate(new ChunkPos(x/16,y,z/16),terrain)) {
                indices += MeshDataGenerator.generate(chunk).indices().length;
            }
            var mesher = new DistantTerrainMesher(terrain,List.of());
            indices += mesher.build(new DistantTerrainPlan.Tile(x,z,16)).indices().length;
            indices += mesher.build(new DistantTerrainPlan.Tile(x,z,64)).indices().length;
        }
        return indices;
    }

    @Test void coldTerrainAndMeshBudget() throws Exception {
        var cpu = ManagementFactory.getThreadMXBean();
        assertTrue(cpu.isCurrentThreadCpuTimeSupported());
        if (!cpu.isThreadCpuTimeEnabled()) cpu.setThreadCpuTimeEnabled(true);
        int baseline = workload();
        assertTrue(baseline > 6*16*16*6);
        long[] samples = new long[5];
        for (int i=0; i<samples.length; i++) {
            long start = cpu.getCurrentThreadCpuTime();
            assertEquals(baseline,workload());
            samples[i] = (cpu.getCurrentThreadCpuTime()-start)/1_000_000;
        }
        Arrays.sort(samples);
        System.out.println("V5 cold generation + mesh CPU milliseconds " + Arrays.toString(samples));
        int budget = 300;
        Path output = Files.createDirectories(Path.of("target","terrain-qa"));
        Files.writeString(output.resolve("cpu.json"), """
                {"seeds":[748291,748292,748293],"cpu_ms":%s,"median_ms":%d,"budget_ms":%d}
                """.formatted(Arrays.toString(samples), samples[2], budget));
        assertTrue(samples[2] < budget, "V5 median CPU regression " + Arrays.toString(samples));
    }
}
