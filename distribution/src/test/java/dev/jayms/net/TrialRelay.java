package dev.jayms.net;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.util.*;
import static java.lang.System.nanoTime;

/** Delay ordered, opaque TLS chunks in both directions, without adding a sleep per packet. */
final class TrialRelay implements AutoCloseable {
    private final long delayNanos;
    final Selector selector = Selector.open();
    final int[] ports;
    final int groups;
    final int target;
    final Thread worker;
    volatile boolean prepareFault, stall, sawStall, done;
    volatile Throwable failure;
    volatile long maxLag, forwarded;
    volatile TrialStats.Histogram delay=new TrialStats.Histogram();
    private final PriorityQueue<Chunk> queue = new PriorityQueue<>(Comparator.comparingLong(Chunk::due));
    private final Deque<ByteBuffer> pool = new ArrayDeque<>();
    private record Chunk(End from, ByteBuffer data, long due) {}
    private static class End {
        SelectionKey key;
        End other;
        boolean blocked, eof;
        int pending;
        SocketChannel socket() { return (SocketChannel) key.channel(); }
    }

    TrialRelay(int target) throws IOException {
        this(target,65,4);
    }

    TrialRelay(int target, int count, int groups) throws IOException {
        this(target,count,groups,25_000_000);
    }

    TrialRelay(int target, int count, int groups, long delayNanos) throws IOException {
        this.delayNanos = delayNanos;
        ports = new int[count];
        this.groups = groups;
        this.target = target;
        for (int i = 0; i < ports.length; i++) {
            var listener = ServerSocketChannel.open();
            listener.bind(new InetSocketAddress("127.0.0.1", 0));
            ports[i] = listener.socket().getLocalPort();
            listener.configureBlocking(false).register(selector, SelectionKey.OP_ACCEPT, i);
        }
        worker = new Thread(this::run, "ciphertext relay");
        worker.setDaemon(true);
        worker.start();
    }

    End register(SocketChannel socket) throws IOException {
        var end = new End();
        socket.setOption(StandardSocketOptions.TCP_NODELAY, true);
        end.key = socket.configureBlocking(false).register(selector, SelectionKey.OP_READ, end);
        return end;
    }

    // The mixed trial's last listener multiplexes several gateway TLS clients.
    volatile boolean rotateLast;
    private int source;
    void connect(SelectionKey key) throws IOException {
        int index = (Integer)key.attachment();
        var client = register(((ServerSocketChannel)key.channel()).accept());
        var socket = SocketChannel.open();
        if (index==63 && prepareFault) socket.setOption(StandardSocketOptions.SO_RCVBUF,8192);
        socket.bind(new InetSocketAddress("127.0.0." + (rotateLast && index==ports.length-1 ? 80 + source++%32 : 2 + index % groups), 0));
        socket.connect(new InetSocketAddress("127.0.0.1", target));
        var server = register(socket);
        server.blocked = index == 63;
        client.other = server;
        server.other = client;
    }

    static void disconnect(End end) throws IOException {
        end.socket().close();
        end.other.socket().close();
    }

    void read(End end) throws IOException {
        if (stall && end.blocked) {
            sawStall = true;
            end.key.interestOps(0);
            return;
        }
        if (end.pending >= 128) throw new IllegalStateException("Relay overflow");
        var data = pool.isEmpty() ? ByteBuffer.allocateDirect(16384) : pool.pop().clear();
        int n;
        try { n = end.socket().read(data); }
        catch (IOException e) { n = -1; }
        if (n < 0) {
            end.eof = true;
            end.key.interestOps(0);
            if (end.pending == 0) disconnect(end);
            pool.push(data);
        } else if (n == 0) pool.push(data);
        else {
            end.pending++;
            queue.add(new Chunk(end, data.flip(), nanoTime() + delayNanos));
        }
    }

    void flush() throws IOException {
        while (!queue.isEmpty() && queue.peek().due <= nanoTime()) {
            var chunk = queue.remove();
            var end = chunk.from;
            end.pending--;
            if (end.key.isValid()) {
                long lag = nanoTime() - chunk.due;
                maxLag = Math.max(maxLag, lag);
                var current = delay;
                synchronized (current) { current.add(lag); }
                try {
                    end.other.socket().write(chunk.data);
                    if (chunk.data.hasRemaining()) throw new IllegalStateException("Relay backpressure");
                    forwarded++;
                    if (end.eof && end.pending == 0) disconnect(end);
                } catch (IOException e) { disconnect(end); }
            }
            pool.push(chunk.data);
        }
    }

    void run() {
        try (selector) {
            try {
                while (!done) {
                    selector.select(2);
                    for (var key : selector.selectedKeys()) {
                        if (key.isValid()) {
                            if (key.isAcceptable()) connect(key);
                            else read((End)key.attachment());
                        }
                    }
                    selector.selectedKeys().clear();
                    flush();
                }
            } finally {
                for (var key : selector.keys()) key.channel().close();
            }
        } catch (Throwable e) { failure = e; }
    }

    public void close() throws InterruptedException {
        done = true;
        selector.wakeup();
        worker.join(5000);
        if (worker.isAlive() || failure != null) throw new AssertionError("relay", failure);
    }
}
