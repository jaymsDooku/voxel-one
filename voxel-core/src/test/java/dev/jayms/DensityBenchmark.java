package dev.jayms;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;

/** Opt in with -Dtest=DensityBenchmark. Each duration covers one generation attempt. */
class DensityBenchmark {
    record Result(long ns, Long quads, Long bytes, Boolean fits, String outcome, Integer pages) {}

    static Result measure(Chunk chunk, Function<Chunk, MeshData> generate) {
        return measurePages(chunk, (c, sink) -> sink.accept(generate.apply(c)));
    }

    private static final class Totals {
        long bytes, quads;
        int pages;
        boolean fits = true;

        void add(MeshData mesh) {
            if (mesh.indices().length % 6 != 0) throw new AssertionError("Incomplete indexed quad");
            long size = (long) mesh.vertices().length * Float.BYTES
                    + (long) mesh.indices().length * Integer.BYTES
                    + (mesh.surface() == null ? 0 : (long) mesh.surface().length * Float.BYTES);
            if (size != DetailedMeshScheduler.bytes(mesh)) throw new AssertionError("Payload mismatch");
            fits &= size <= DetailedMeshScheduler.MAX_RESULT_BYTES;
            quads += mesh.indices().length / 6L;
            bytes += size;
            pages++;
        }
    }

    static Result measurePages(Chunk chunk, BiConsumer<Chunk, Consumer<MeshData>> generate) {
        var totals = new Totals();
        Consumer<MeshData> sink = totals::add;
        long start = System.nanoTime();
        try {
            generate.accept(chunk, sink);
        } catch (MeshDataGenerator.BudgetExceeded e) {
            return new Result(System.nanoTime() - start, null, null, null, e.limit + "_LIMIT", null);
        }
        return new Result(System.nanoTime() - start, totals.quads, totals.bytes, totals.fits,
                totals.fits ? "OK" : "SCHEDULER_LIMIT", totals.pages);
    }

    @Test void mesh() throws Exception {
        StringBuilder csv = new StringBuilder("revision,jvm,max_heap_bytes,seed,version,case,"
                + "occupied_fine_cells,generate_ns,quads,mesh_bytes,fits_scheduler,outcome,pages\n");
        String metadata = metadata();
        for (int version : new int[]{3, 6}) {
            append(csv, metadata, DensityFixtures.solid(version));
            for (int blocks : new int[]{1, 8, 13, 14, 20})
                append(csv, metadata, DensityFixtures.checker(version, blocks));
            append(csv, metadata, DensityFixtures.rich(version));
        }
        Files.writeString(Path.of("voxel-core/target/density-mesh.csv"), csv);
    }

    private static void append(StringBuilder csv, String metadata, DensityFixtures.Scene scene) {
        Result r = measurePages(scene.chunk(), MeshDataGenerator::pages);
        csv.append(metadata).append(DensityFixtures.SEED).append(",V").append(scene.chunk().terrainVersion)
                .append(',').append(scene.name()).append(',').append(scene.occupied()).append(',')
                .append(r.ns()).append(',').append(r.quads()).append(',').append(r.bytes()).append(',')
                .append(r.fits()).append(',').append(r.outcome()).append(',').append(r.pages()).append('\n');
    }

    @Test void packed() throws Exception {
        StringBuilder csv = new StringBuilder("revision,jvm,max_heap_bytes,seed,slabs,bricks,"
                + "payload_bytes,slots_verified,occupied,air,fill_ns,verify_ns,histogram\n");
        String metadata = metadata();
        for (int count : new int[]{1, 7, 64, 128})
            csv.append(metadata).append(PackedDensityVolume.sample(count));
        Files.writeString(Path.of("voxel-core/target/density-packed.csv"), csv);
    }

    private static String metadata() throws Exception {
        var git = new ProcessBuilder("git", "rev-parse", "HEAD").start();
        String revision = new String(git.getInputStream().readAllBytes()).strip();
        if (git.waitFor() != 0 || !revision.matches("[0-9a-f]{40,64}"))
            throw new IOException("Cannot resolve benchmark Git revision");
        String jvm = System.getProperty("java.vm.name") + " " + Runtime.version();
        return revision + ",\"" + jvm.replace("\"", "\"\"") + "\"," + Runtime.getRuntime().maxMemory() + ",";
    }
}
