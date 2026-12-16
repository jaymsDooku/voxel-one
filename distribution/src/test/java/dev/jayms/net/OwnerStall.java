package dev.jayms.net;

import java.io.IOException;
import java.util.concurrent.*;

/** Test-only substitute for a long simulation turn. No production sleep or pause API. */
public final class OwnerStall implements AutoCloseable {
    private final CountDownLatch resume = new CountDownLatch(1);
    private final FutureTask<Void> turn;

    public OwnerStall(MultiplayerServer server) throws Exception {
        var entered = new CountDownLatch(1);
        turn = new FutureTask<>(() -> server.inspect(() -> {
            entered.countDown();
            try {
                if (!resume.await(90, TimeUnit.SECONDS)) throw new IOException("Test turn timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            return null;
        }));
        new Thread(turn, "test-world-stall").start();
        if (!entered.await(5, TimeUnit.SECONDS)) {
            resume.countDown();
            throw new TimeoutException("Owner did not enter test turn");
        }
    }

    public void close() throws Exception {
        resume.countDown();
        turn.get(5, TimeUnit.SECONDS);
    }
}
