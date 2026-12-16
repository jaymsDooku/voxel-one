package dev.jayms.net;

import java.io.ByteArrayOutputStream;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.WritableByteChannel;
import java.util.Random;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class TrialRelayTest {
    private static final long DELAY = 75_000_000L;

    private static final class Sink implements WritableByteChannel {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int capacity;
        public int write(ByteBuffer source) {
            int size = Math.min(capacity,source.remaining());
            for (int i=0;i<size;i++) bytes.write(source.get());
            return size;
        }
        public boolean isOpen() { return true; }
        public void close() {}
    }

    @Test void equalDeadlinesAndShortWritesKeepTheOriginalByteOrder() throws Exception {
        var sink = new Sink();
        var writes = new TrialRelay.Writes();
        var first = ByteBuffer.wrap(new byte[]{1,2,3});
        var second = ByteBuffer.wrap(new byte[]{4,5});
        writes.add(DELAY,first);
        writes.add(DELAY,second);
        sink.capacity = 2;
        assertNull(writes.write(DELAY-1,sink));
        assertEquals(0,first.position());
        assertNull(writes.write(DELAY,sink));
        assertEquals(2,first.position());
        sink.capacity = 0;
        assertNull(writes.write(DELAY+1,sink));
        assertEquals(0,second.position());
        assertFalse(writes.empty());
        sink.capacity = 2;
        assertSame(first,writes.write(DELAY+2,sink));
        assertSame(second,writes.write(DELAY+2,sink));
        assertTrue(writes.empty());
        assertArrayEquals(new byte[]{1,2,3,4,5},sink.bytes.toByteArray());
    }

    @Test void overflowAndPermanentStallFailExplicitly() throws Exception {
        var writes = new TrialRelay.Writes();
        for (int i=0;i<128;i++) writes.add(DELAY,ByteBuffer.allocate(1));
        assertThrows(IllegalStateException.class,() -> writes.add(DELAY,ByteBuffer.allocate(1)));
        var sink = new Sink();
        assertNull(writes.write(DELAY,sink));
        assertThrows(IllegalStateException.class,() -> writes.write(DELAY+2_000_000_000L,sink));
    }

    @Test @Timeout(15) void halfCloseDrainsDataAndPreservesReverseStream() throws Exception {
        try (var listener = new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
             var relay = new TrialRelay(listener.getLocalPort(),1,1,DELAY);
             var client = new Socket("127.0.0.1",relay.ports[0])) {
            listener.setSoTimeout(5000);
            try (var server = listener.accept()) {
                server.setSoTimeout(5000);
                client.setSoTimeout(5000);
                byte[] payload = new byte[100_003];
                new Random(15).nextBytes(payload);
                client.getOutputStream().write(payload);
                client.shutdownOutput();
                assertArrayEquals(payload,server.getInputStream().readAllBytes());
                server.getOutputStream().write(payload);
                server.shutdownOutput();
                assertArrayEquals(payload,client.getInputStream().readAllBytes());
            }
        }
    }
}
