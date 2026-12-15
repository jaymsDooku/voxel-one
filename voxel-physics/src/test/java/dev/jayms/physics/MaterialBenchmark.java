package dev.jayms.physics;

import dev.jayms.net.Blocks;
import dev.jayms.net.model.ModelLibrary;
import java.io.StringReader;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Opt-in placement lookup comparison. No timing thresholds. */
class MaterialBenchmark {
    private static volatile float checksum;

    @Test void compareResolutionCost() throws Exception {
        var models = new ModelLibrary();
        var panel = PhysicalMaterialsTest.halfModel();
        int id = models.register(panel, "builder").id();
        var registry = PhysicalMaterials.withOverrides(new StringReader("model." + panel.fingerprint() + "=timber"));
        for (int type : new int[]{Blocks.WOOD, Blocks.STONE, id}) {
            long[] samples = new long[21];
            for (int round = -10; round < samples.length; round++) {
                float mass = 0;
                long start = System.nanoTime();
                for (int i = 0; i < 1000; i++) mass += registry.resolve(type, models).massKg();
                long elapsed = System.nanoTime() - start;
                checksum = mass;
                if (round >= 0) samples[round] = elapsed;
            }
            Arrays.sort(samples);
            System.out.printf("Material %s median ns/lookup %.1f, kg/lookup %.1f%n",
                    models.name(type), samples[10] / 1000d, checksum / 1000);
        }
    }
}
