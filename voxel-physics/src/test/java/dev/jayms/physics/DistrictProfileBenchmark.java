package dev.jayms.physics;

import java.util.EnumMap;
import org.junit.jupiter.api.Test;

/** Opt-in phase timings on the unchanged mixed workload, separate from budget tests. */
class DistrictProfileBenchmark {
    @Test void profile() throws Exception {
        for (int round = 0; round < 2; round++) for (int count : new int[]{1, 2, 4}) {
            for (boolean bands : new boolean[]{false, true}) {
                var diagnostics = new PhysicsDiagnostics();
                var totals = new EnumMap<PhysicsDiagnostics.Phase, Long>(PhysicsDiagnostics.Phase.class);
                try (var scene = new DistrictWorkload(count, bands)) {
                    for (int tick = 0; tick < ScalingReport.WARMUP + ScalingReport.SAMPLES; tick++) {
                        scene.step(tick, diagnostics);
                        if (tick >= ScalingReport.WARMUP)
                            diagnostics.latest().nanos().forEach((k, v) -> totals.merge(k, v, Long::sum));
                    }
                }
                if (round == 1) System.out.println("districts=" + count + " bands=" + bands + " total_ns=" + totals);
            }
        }
    }
}
