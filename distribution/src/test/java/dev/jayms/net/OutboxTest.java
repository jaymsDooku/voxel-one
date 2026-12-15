package dev.jayms.net;

import static dev.jayms.net.Outbox.*;
import static dev.jayms.net.ServerMetrics.Family.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.ServerMetrics.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class OutboxTest {
    final ServerMetrics metrics = new ServerMetrics();
    final ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(1);
    final Outbox box = new Outbox(metrics, timers);
    @org.junit.jupiter.api.AfterEach void close() { timers.shutdownNow(); }
    Frame event(Family family) { return new Frame(family, 1, false, new byte[3]); }
    Frame move(int id) { return new Frame(MOVE, id, true, new byte[4]); }

    @Test void replacementsKeepOriginalAgeAndDeadline() {
        box.offer(move(1), 0);
        assertEquals(DELAY, box.delay(0));
        for (long t = 1; t <= DELAY; t *= 10) {
            box.offer(move(1), t);
            assertEquals(DELAY - t, box.delay(t));
        }
        var latest = move(1);
        box.offer(latest, MAX_AGE - 1);
        assertEquals(1, box.queued());
        assertEquals(4, box.bytes());
        assertFalse(box.expired(MAX_AGE - 1));
        assertSame(latest, box.drain(MAX_AGE - 1).get(0).frame());
        assertTrue(box.expired(MAX_AGE));
        box.complete();
        assertFalse(box.expired(MAX_AGE));
    }

    private FutureTask<List<Pending>> waitingWriter() throws InterruptedException {
        var task = new FutureTask<>(box::take);
        var thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (thread.getState() != Thread.State.TIMED_WAITING) {
            assertTrue(System.nanoTime() < deadline);
            Thread.sleep(1);
        }
        return task;
    }

    @Test void idlePoseBatchArmsOnlyOneTimerAndFullBatchBypassesIt() throws Exception {
        var writer = waitingWriter();
        long future = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
        for (int i=0;i<100;i++) assertTrue(box.offer(move(1),future));
        assertEquals(1,timers.getQueue().size());
        for (int i=2;i<=BATCH_COUNT;i++) assertTrue(box.offer(move(i),future));
        assertEquals(BATCH_COUNT,writer.get(3,TimeUnit.SECONDS).size());
        box.complete();
        var stopped = waitingWriter();
        assertTrue(box.offer(move(2),future));
        assertEquals(1,timers.getQueue().size());
        box.stop();
        assertTrue(stopped.get(3,TimeUnit.SECONDS).isEmpty());
    }

    @Test void lonePoseWakesIdleWriterEvenDuringTimerShutdown() throws Exception {
        for (boolean closing : List.of(false,true)) {
            var task = waitingWriter();
            if (closing) timers.shutdownNow();
            var pose = move(1);
            assertTrue(box.offer(pose,System.nanoTime()));
            assertSame(pose,task.get(3,TimeUnit.SECONDS).get(0).frame());
            box.complete();
        }
    }

    @Test void waitingWriterWakesOnBothBatchThresholds() throws Exception {
        // Synthetic enqueue times hold the delay timer open so a missing signal cannot pass.
        for (boolean byCount : List.of(false, true)) {
            long future = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
            assertTrue(box.offer(move(1), future));
            var first = waitingWriter();
            if (byCount) {
                for (int id = 2; id <= BATCH_COUNT; id++) assertTrue(box.offer(move(id), future));
            } else assertTrue(box.offer(new Frame(BLOCK, 0, false, new byte[BATCH_BYTES - 4]), future));
            assertEquals(byCount ? BATCH_COUNT : 2, first.get(3, TimeUnit.SECONDS).size());
            box.complete();
        }
    }

    @Test void readyWakesIdleWriterWithoutATimer() throws Exception {
        var writer = waitingWriter();
        var ready = event(READY);
        assertTrue(box.offer(ready, System.nanoTime() + TimeUnit.MINUTES.toNanos(1)));
        assertSame(ready, writer.get(3, TimeUnit.SECONDS).get(0).frame());
        assertTrue(timers.getQueue().isEmpty());
        box.complete();
    }

    @Test void denseDropsStayBoundedOrderedAndChargedUntilFlush() throws Exception {
        var packed = new Outbox(metrics, timers, true);
        var drop = new Frame(DROP, 0, false, new byte[19]);
        for (int i=0; i<100000; i++) assertTrue(packed.offer(drop, i));
        assertTrue(packed.queued() < MAX_COUNT);
        assertEquals(1900000, packed.bytes());
        assertEquals(0, packed.oldest().queuedAt());
        assertTrue(packed.offer(new Frame(MODEL_DEFINE, 0, false, new byte[10]), 100000));
        assertTrue(packed.offer(drop, 100001));
        int seen = 0;
        while (packed.queued() > 0) {
            var batch = packed.drain(100002);
            int size = 0;
            for (var pending : batch) {
                var frame = pending.frame();
                size += frame.bytes().length;
                if (frame.family()==MODEL_DEFINE) assertEquals(100000,seen);
                else seen += frame.messages();
            }
            assertTrue(size <= BATCH_BYTES);
            packed.complete();
        }
        assertEquals(100001, seen);
        assertEquals(0, packed.bytes());

        for (int i=0; i<2000; i++) assertTrue(packed.offer(drop, i));
        var writing = packed.drain(2000);
        assertEquals(38000,packed.bytes());
        assertFalse(packed.offer(new Frame(BLOCK,0,false,new byte[MAX_BYTES-38000+1]),2001));
        assertEquals(writing.get(0).frame().bytes().length,packed.bytes());
        packed.complete();
        assertEquals(0,packed.bytes());
    }

    @Test void delayedBatchCannotResurrectAPreviousMembership() {
        box.offer(move(1), 0);
        var writing = box.drain(1);
        box.offer(move(1), 2);
        box.offer(event(LEAVE), 3);
        box.offer(event(JOIN), 4);
        box.offer(move(1), 5);
        box.offer(new Frame(DROP, 0, false, new byte[3]), 6);
        box.offer(new Frame(MODEL_DEFINE, 0, false, new byte[3]), 7);
        var latest = move(1);
        box.offer(latest, 8);
        assertEquals(1, metrics.coalesced.sum());
        assertEquals(MOVE, writing.get(0).frame().family());
        box.complete();
        var trace = box.drain(9).stream().map(Pending::frame).toList();
        assertEquals(List.of(LEAVE, JOIN, DROP, MODEL_DEFINE, MOVE),
                trace.stream().map(Frame::family).toList());
        assertSame(latest, trace.get(4));
    }

    @Test void dependenciesAndFairness() {
        box.offer(event(READY), 0);
        box.offer(event(JOIN), 1);
        box.offer(move(2), 2);
        box.offer(move(1), 3);
        box.offer(event(BLOCK), 4);
        box.offer(event(MOVE), 5);
        box.offer(event(EDIT_RESULT), 6);
        box.offer(move(1), 7);
        box.offer(event(RESPAWN), 8);
        box.offer(move(1), 9);
        box.offer(event(LEAVE), 10);
        box.offer(event(MODEL_DEFINE), 11);
        var latest = move(2);
        box.offer(latest, 12);
        for (int i = 0; i < 32; i++) box.offer(event(INVENTORY), 13 + i);
        assertEquals(0, box.delay(0));
        assertEquals(1, box.drain(0).size());
        box.complete();
        var frames = box.drain(50).stream().map(Pending::frame).toList();
        assertEquals(List.of(JOIN, BLOCK, MOVE, EDIT_RESULT, RESPAWN, LEAVE, MODEL_DEFINE, MOVE),
                frames.stream().limit(8).map(Frame::family).toList());
        assertSame(latest, frames.get(7));
        assertEquals(40, frames.size());
    }

    @Test void inFlightRemainsChargedAndLargeFramesStandAlone() {
        assertTrue(box.offer(new Frame(CITY_WORLD, 0, false, new byte[MAX_BYTES - 3]), 0));
        assertEquals(0, box.delay(0));
        assertTrue(box.offer(event(HISTORY_REPLY), 0));
        assertEquals(1, box.drain(0).size());
        assertEquals(MAX_BYTES, box.bytes());
        assertFalse(box.offer(event(EDIT_RESULT), 0));
        assertTrue(box.stopped());
        box.complete();
        assertEquals(0, box.bytes());
    }

    @Test void countIncludesWritingBatch() {
        for (int i = 0; i < MAX_COUNT; i++) assertTrue(box.offer(event(BLOCK), i));
        assertEquals(0, box.delay(MAX_COUNT));
        assertEquals(BATCH_COUNT, box.drain(MAX_COUNT).size());
        assertFalse(box.offer(event(BLOCK), MAX_COUNT));
    }

    @Test void mixedFlushCommitsOnceOrFailsTogether() throws Exception {
        box.offer(event(BLOCK), 0);
        box.offer(event(BLOCK), 1);
        box.offer(event(EDIT_RESULT), 2);
        var batch = box.drain(3);
        var out = metrics.new Output(new ByteArrayOutputStream() {
            int attempts;
            @Override public void flush() throws IOException {
                if (++attempts == 1) throw new IOException();
            }
        });
        assertThrows(IOException.class, () -> out.batch(batch));
        assertEquals(0, metrics.snapshot().backlog().writerFlushes());
        out.batch(batch);
        var m = metrics.snapshot();
        assertEquals(1, m.backlog().writerFlushes());
        assertEquals(new Traffic(2, 6, 2, 6), m.sent().get(BLOCK));
        assertEquals(new Traffic(1, 3, 1, 3), m.sent().get(EDIT_RESULT));
    }
}
