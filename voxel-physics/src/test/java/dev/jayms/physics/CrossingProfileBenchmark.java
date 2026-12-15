package dev.jayms.physics;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.EnumMap;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/** Opt-in phase totals and digest of all 2,520 scene 6 replay states. */
class CrossingProfileBenchmark {
    @Test void profile() throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        for (int run = 0; run < 2; run++) for (var mode : Crossing.Mode.values()) {
            var diagnostics = new PhysicsDiagnostics();
            var totals = new EnumMap<PhysicsDiagnostics.Phase, Long>(PhysicsDiagnostics.Phase.class);
            try (var c = new Crossing(mode, false, true)) {
                while (!c.done()) {
                    c.step(0, 0, diagnostics);
                    if (run == 0) continue;
                    diagnostics.latest().nanos().forEach((k, v) -> totals.merge(k, v, Long::sum));
                    hash.update(CrossingReplay.hash(c).getBytes(StandardCharsets.US_ASCII));
                }
                if (run == 1) System.out.println(mode + " total_ns=" + totals);
            }
        }
        System.out.println("all_states_sha256=" + HexFormat.of().formatHex(hash.digest()));
    }
}
