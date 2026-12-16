package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;

@Timeout(10)
class WorldOwnerTest {
    @Test void controlsBypassFullQueueAndShutdownSettlesDeferredReaders() throws Exception {
        var parked = new CountDownLatch(1);
        var owner = new WorldOwner(1,false,System::nanoTime,w -> {},() -> {},() -> {},() -> {});
        var waiter = new FutureTask<>(() -> owner.call(() -> {
            parked.countDown();
            throw new WorldOwner.Deferred();
        }));
        try (owner) {
            new Thread(waiter).start();
            assertTrue(parked.await(1,TimeUnit.SECONDS));
            assertThrows(IOException.class,() -> owner.call(() -> false));
            assertTrue(owner.control(owner::current));
        }
        assertInstanceOf(IOException.class,assertThrows(ExecutionException.class,waiter::get).getCause());
        assertThrows(IOException.class,() -> owner.call(() -> true));
    }

    @Test void overdueCallbacksStillYieldToCommandsAndControl() throws Exception {
        var time = new AtomicLong();
        var missed = new CountDownLatch(1);
        try (var owner = new WorldOwner(4,false,time::get,w -> {
            if (w.skipped()>0) missed.countDown();
        },() -> time.addAndGet(120_000_000),() -> {},() -> {})) {
            owner.call(() -> time.addAndGet(50_000_000));
            assertTrue(missed.await(2,TimeUnit.SECONDS));
            assertTrue(owner.call(owner::current));
            assertTrue(owner.control(owner::current));
        }
    }

    @Test void blockedEncoderChargesHeadAndSurvivesBadFrame() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var rejected = new CountDownLatch(1);
        var delivered = new CountDownLatch(1);
        try (var encoder = new WorldEncoder()) {
            assertTrue(encoder.offer(128L<<20,() -> {
                entered.countDown();
                try { release.await(); }
                catch (InterruptedException e) { throw new IOException(e); }
                throw new IOException("Invalid frame");
            },rejected::countDown));
            assertTrue(entered.await(1,TimeUnit.SECONDS));
            assertFalse(encoder.offer(1,delivered::countDown,() -> {}));
            release.countDown();
            assertTrue(rejected.await(1,TimeUnit.SECONDS));
            long deadline = System.nanoTime()+1_000_000_000;
            while (!encoder.offer(1,delivered::countDown,() -> {})) {
                assertTrue(System.nanoTime()<deadline);
                Thread.yield();
            }
            assertTrue(delivered.await(1,TimeUnit.SECONDS));
        }
    }
}
