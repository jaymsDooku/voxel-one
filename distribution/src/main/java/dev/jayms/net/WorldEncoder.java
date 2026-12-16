package dev.jayms.net;

import java.io.IOException;
import java.util.ArrayDeque;

/** Single FIFO for ordered publication. The head remains charged until delivery finishes. */
final class WorldEncoder implements AutoCloseable {
    interface Encode { void run() throws IOException; }
    static final class Shared {
        final long bytes;
        private int references;
        Shared(long bytes) { this.bytes = bytes; }
    }

    private record Job(long start, long bytes, Shared shared, Encode encode, Runnable reject) {}
    private static final long LIMIT = 128L << 20;
    private static final int COUNT = 32768;
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    private final Thread thread = new Thread(this::loop, "world-encoder");
    private boolean stopped;
    private long retained;

    WorldEncoder() { thread.start(); }

    boolean offer(long bytes, Encode encode, Runnable reject) {
        return offer(bytes, null, encode, reject);
    }

    synchronized boolean offer(long bytes, Shared shared, Encode encode, Runnable reject) {
        long charge = bytes + (shared == null || shared.references > 0 ? 0 : shared.bytes);
        long now = System.nanoTime();
        if (stopped || queue.size() >= COUNT || charge > LIMIT - retained ||
                !queue.isEmpty() && now - queue.getFirst().start >= Outbox.MAX_AGE) return false;
        queue.add(new Job(now, bytes, shared, encode, reject));
        if (shared != null) shared.references++;
        retained += charge;
        notifyAll();
        return true;
    }

    // A stalled encoder cannot police its own deadline. Never reject under the queue lock.
    void checkAge(long now) {
        Job head;
        synchronized (this) { head = queue.peek(); }
        if (head != null && now - head.start >= Outbox.MAX_AGE) head.reject.run();
    }

    private void loop() {
        while (true) {
            Job job;
            synchronized (this) {
                while (!stopped && queue.isEmpty()) {
                    try { wait(); }
                    catch (InterruptedException e) { return; }
                }
                if (stopped) return;
                job = queue.getFirst();
            }
            try {
                if (System.nanoTime() - job.start >= Outbox.MAX_AGE) job.reject.run();
                else job.encode.run();
            } catch (IOException | RuntimeException failure) {
                job.reject.run();
            } finally {
                synchronized (this) {
                    retained -= queue.remove().bytes;
                    if (job.shared != null && --job.shared.references == 0)
                        retained -= job.shared.bytes;
                }
            }
        }
    }

    public void close() {
        synchronized (this) {
            stopped = true;
            notifyAll();
        }
        thread.interrupt();
        boolean interrupted = false;
        while (thread.isAlive()) {
            try { thread.join(); }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
