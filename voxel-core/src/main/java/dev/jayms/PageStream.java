package dev.jayms;

import java.util.ArrayDeque;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;

/** One CPU producer and one GL consumer. Slots span all jobs, including the page being uploaded. */
final class PageStream {
    record Page(MeshData data, boolean coarse, BrickData bricks) {}
    private final Semaphore slots;
    private final ArrayDeque<Page> queue = new ArrayDeque<>();
    private boolean closed;

    PageStream(Semaphore slots) { this.slots = slots; }

    void send(MeshData data, boolean coarse) {
        send(data, coarse, null);
    }

    void send(MeshData data, boolean coarse, BrickData bricks) {
        try {
            slots.acquire();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        }
        synchronized (this) {
            if (closed) {
                slots.release();
                throw new CancellationException();
            }
            queue.addLast(new Page(data, coarse, bricks));
        }
    }

    synchronized boolean multiple() { return queue.size() > 1; }

    synchronized Page peek() { return queue.peekFirst(); }

    synchronized void release() {
        queue.removeFirst();
        slots.release();
    }

    synchronized void discard() {
        closed = true;
        int count = queue.size();
        queue.clear();
        slots.release(count);
    }
}
