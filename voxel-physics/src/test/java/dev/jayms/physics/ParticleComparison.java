package dev.jayms.physics;

import java.util.*;

import static dev.jayms.physics.PhysicsFixtures.DT;
import static org.junit.jupiter.api.Assertions.*;

final class ParticleComparison {
    static final int[] SIZES = {63, 64, 65, 1024, 16384, 65536};

    static float[] initial(int n) {
        var random = new Random(ScalingReport.SEED);
        var data = new float[8 * n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < 8; j++) data[8*i+j] = random.nextFloat()*2-1;
            data[8*i+3] = i % 7 == 0 ? 0 : 1;
        }
        return data;
    }

    static String compare(ComputeParticles compute, int count, boolean nativeGl) {
        var initial = initial(count);
        var cpu = initial.clone();
        var actual = initial.clone();
        float error = 0;
        for (int step = 0; step < ScalingReport.SAMPLES; step++) {
            ComputeParticles.cpu(cpu, DT, -24);
            compute.integrate(actual, DT, -24);
            for (int i = 0; i < actual.length; i++) {
                error = Math.max(error, Math.abs(cpu[i] - actual[i]));
                if ((i/8)%7 == 0 && actual[i] != initial[i]) fail("Pinned particle moved");
            }
        }
        assertTrue(error <= (nativeGl ? .001f : 0), "peak float error " + error);
        assertNotEquals(initial[13], actual[13]);
        return """
                {"particles":%d,"gl43":%b,"steps":%d,"pins":%d,"maxAbsError":%s}"""
                .formatted(count, compute.available(), ScalingReport.SAMPLES, (count+6)/7, error);
    }

    static List<String> profile(ScalingReport report, boolean nativeGl) {
        var checks = new ArrayList<String>();
        try (var compute = new ComputeParticles()) {
            assertEquals(nativeGl, compute.available());
            for (int n : SIZES) {
                checks.add(compare(compute, n, nativeGl));
                var cpu = initial(n);
                var actual = cpu.clone();
                report.measure("cpu", n, tick -> ComputeParticles.cpu(cpu, DT, -24));
                report.measure(nativeGl ? "gl43" : "fallback", n, tick -> compute.integrate(actual, DT, -24));
                assertArrayEquals(cpu, actual, nativeGl ? .002f : 0);
            }
        }
        return checks;
    }
}
