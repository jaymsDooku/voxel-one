package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.city.GameConfig;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BaselineTest {
    @Test
    void nearestRankWithoutInventingSoloLatency() {
        var out = new HashMap<String,Object>();
        Baseline.stats(out, "solo", new ArrayList<>());
        assertEquals(Map.of("soloN", 0), out);
        var samples = new ArrayList<Long>();
        for (long i = 100; i > 0; i--) samples.add(i * 1_000_000);
        Baseline.stats(out, "test", samples);
        assertEquals(50., out.get("test50"));
        assertEquals(95., out.get("test95"));
        assertEquals(99., out.get("test99"));
    }

    @Test
    void marketTargetsAreUniqueAndPairedAndSpreadGroupsAreDistant() {
        var spread = new Baseline("spread", 32);
        var market = new Baseline("market", 32);
        var targets = new HashSet<Protocol.Edit>();
        for (int tick = 0; tick < Baseline.HZ * Baseline.SECONDS; tick++) {
            for (int i = 0; i < 32; i++) {
                var p = market.position(i, tick);
                assertTrue(Math.abs(p.x() - 20) < 32 && Math.abs(p.z() - 10) < 32);
                assertEquals(i < 16 ? 0 : 2048, spread.position(i, tick).x() - p.x(), .001);
                var target = Baseline.cell(i, tick / Baseline.HZ);
                if (i % 4 == 0 && tick % Baseline.HZ == 0) assertTrue(targets.add(target));
                if (i % 4 < 2) {
                    double distance = Math.hypot(p.x() - target.x() - .5, p.z() - target.z() - .5);
                    assertEquals(tick % Baseline.HZ >= 4, distance < 1);
                }
            }
        }
        assertEquals(80, targets.size());
    }

    @Test
    void migratesOldWorldWithoutLosingCells(@TempDir Path root) throws Exception {
        var path = root.resolve("world.dat");
        BaselineHost.seed(path, true);
        assertThrows(IOException.class, () -> BaselineHost.verify(path, true));
        var tls = SecureTransport.server(root.resolve("tls"));
        try (var server = new MultiplayerServer(BaselineHost.HOST, 0, path, new AccountStore(null),
                tls.context(), BaselineHost.SEED, GameConfig.sandbox())) {
            server.persist();
            BaselineHost.verify(path, true);
        }
    }
}
