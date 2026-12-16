package dev.jayms.net;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** One mutation thread. Readers retain one receipt each, including while deferred. */
final class WorldOwner implements AutoCloseable {
    interface Call<T> { T run() throws IOException; }

    // Only before command mutation. Retry from the beginning after storage completion.
    static final class Deferred extends RuntimeException {
        Deferred() { super(null, null, false, false); }
    }

    record Window(long busy, long late, long skipped, int depth, long age, int deferred) {}

    private final class Request<T> {
        final Call<T> action;
        final CompletableFuture<T> result = new CompletableFuture<>();
        final long arrived = System.nanoTime();

        final boolean control;
        Request(Call<T> action, boolean control) { this.action = action; this.control = control; }

        void execute() {
            T value;
            try {
                value = action.run();
            } catch (Deferred retry) {
                deferred.add(this);
                return;
            } catch (Throwable error) {
                if (!control) slots.release();
                result.completeExceptionally(error);
                return;
            }
            if (!control) slots.release();
            result.complete(value);
        }
    }

    private final Semaphore slots;
    private final ArrayBlockingQueue<Request<?>> commands, controls;
    private final Deque<Request<?>> deferred = new ArrayDeque<>();
    private final Semaphore wake = new Semaphore(0);
    private final Thread thread;
    private final LongSupplier clock;
    private final Consumer<Window> report;
    private final Runnable detail, tick, save;
    private final int groups;
    private final long period;
    private volatile boolean stopped;
    private long busy, late, skipped, age;
    private int depth;

    WorldOwner(int capacity, boolean mixed, LongSupplier clock, Consumer<Window> report,
               Runnable detail, Runnable tick, Runnable save) {
        this.clock = clock;
        this.report = report;
        this.detail = detail;
        this.tick = tick;
        this.save = save;
        groups = mixed ? 4 : 1;
        period = 50_000_000 / groups;
        commands = new ArrayBlockingQueue<>(capacity);
        // One disconnect per session plus shutdown and checkpoint completions.
        controls = new ArrayBlockingQueue<>(capacity + 8);
        slots = new Semaphore(capacity);
        thread = new Thread(this::loop, "world-owner");
        thread.start();
    }

    boolean current() { return Thread.currentThread() == thread; }

    <T> T call(Call<T> action) throws IOException { return submit(action, false); }

    <T> T control(Call<T> action) throws IOException { return submit(action, true); }

    private <T> T submit(Call<T> action, boolean control) throws IOException {
        if (current()) return action.run();
        var request = new Request<>(action, control);
        synchronized (this) {
            if (stopped) throw new IOException("World stopped");
            if (!control && !slots.tryAcquire()) throw new IOException("World command queue full");
            if (control) {
                if (!controls.offer(request)) throw new IOException("World control queue full");
            } else commands.add(request);
            wake.release();
        }
        try { return request.result.join(); }
        catch (CompletionException failure) {
            if (failure.getCause() instanceof IOException io) throw io;
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            throw failure;
        }
    }

    void retry() {
        while (!deferred.isEmpty()) {
            commands.add(deferred.remove());
            wake.release();
        }
    }

    private void loop() {
        long now = clock.getAsLong(), next = now + period;
        long items = now + 100_000_000, autosave = now + 60_000_000_000L;
        int group = 0;
        boolean preferControl = true;
        try {
            while (!stopped) {
                now = clock.getAsLong();
                if (now - next >= 0) {
                    long start = System.nanoTime();
                    long missed = (now - next) / period;
                    skipped += missed;
                    late = Math.max(late, now - next);
                    next += (missed + 1) * period;
                    detail.run();
                    if (now - items >= 0) {
                        items += ((now - items) / 100_000_000 + 1) * 100_000_000;
                        tick.run();
                    }
                    if (now - autosave >= 0) {
                        autosave = now + 60_000_000_000L;
                        save.run();
                    }
                    busy += System.nanoTime() - start;
                    if (++group == groups) {
                        report.accept(new Window(busy, late, skipped, depth, age, deferred.size()));
                        busy = late = skipped = age = depth = group = 0;
                    }
                    // Give queued work a turn even if the callback exhausted another period.
                    now = clock.getAsLong();
                }
                if (!wake.tryAcquire(Math.max(0, next - now), TimeUnit.NANOSECONDS)) continue;
                long start = System.nanoTime();
                depth = Math.max(depth, commands.size() + controls.size());
                Request<?> request = (preferControl ? controls : commands).poll();
                if (request == null) request = (preferControl ? commands : controls).poll();
                if (request == null) continue;
                preferControl = !request.control;
                age = Math.max(age, start - request.arrived);
                request.execute();
                busy += System.nanoTime() - start;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) { stopped = true; }
            for (var queue : List.of(commands, controls, deferred))
                for (var request : queue)
                    request.result.completeExceptionally(new IOException("World stopped"));
        }
    }

    public void close() {
        synchronized (this) { stopped = true; }
        wake.release();
        boolean interrupted = false;
        while (thread.isAlive()) {
            try { thread.join(); }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
