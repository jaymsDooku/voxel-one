package dev.jayms.net;

import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlazaFailureTest {
    @Test void diagnosticsNeverEchoUntrustedText(){
        assertEquals("OTHER",PlazaFailure.client("Disconnected: server closed private"));
        assertEquals("EOF",PlazaFailure.client("Disconnected: server closed"));
        assertEquals("INCOMING_QUEUE",PlazaFailure.client("Disconnected: Incoming queue full"));
        assertEquals("OUTGOING_QUEUE",PlazaFailure.client("Disconnected: outgoing queue full"));
        assertEquals("DESKTOP_LOST",PlazaFailure.reason(new ExecutionException(new AssertionError("lost private"))));
        assertEquals("OTHER",PlazaFailure.reason(new RuntimeException("private")));
        assertEquals("RELAY_OVERFLOW",PlazaFailure.reason(new IllegalStateException("Relay overflow")));
    }
}
