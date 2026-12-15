package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.city.*;
import java.io.*;
import java.net.Socket;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class AdmissionTest {
    @TempDir Path root;

    @Test void capabilitiesAreVersionedAndFailClosed() throws Exception {
        assertEquals(30, Protocol.VERSION);
        assertEquals(SessionProfile.STANDARD, SessionProfile.parse("32"));
        assertEquals(SessionProfile.STAGING, SessionProfile.parse("64"));
        assertThrows(IllegalArgumentException.class, () -> SessionProfile.parse("65"));
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        SessionProfile.STANDARD.writeCapabilities(out);
        assertEquals(0, bytes.size());
        SessionProfile.STAGING.writeCapabilities(out);
        assertArrayEquals(new byte[]{0,0,0,1,0,0,0,64}, bytes.toByteArray());
        for (int flag : List.of(0, 1, 3)) {
            for (int capacity : List.of(-1, 0, 32, 63, 64, 65, Integer.MAX_VALUE)) {
                bytes.reset();
                out.writeInt(flag);
                out.writeInt(capacity);
                var in = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
                if (flag == 1 && capacity == 64) assertEquals(64, SessionProfile.readCapacity(in, 31));
                else assertThrows(IOException.class, () -> SessionProfile.readCapacity(in, 31));
            }
        }
    }

    static DataInputStream request(Socket socket, int version, String name) throws IOException {
        var out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        out.writeInt(Protocol.MAGIC);
        out.writeInt(version);
        out.writeByte(Protocol.REGISTER);
        out.writeUTF(name);
        out.writeUTF("test-password");
        out.flush();
        var in = new DataInputStream(socket.getInputStream());
        assertEquals(Protocol.MAGIC, in.readInt());
        return in;
    }

    @Test void oldClientRejectedBeforeRegistrationAndUpdatedClientReconnects() throws Exception {
        var identity = SecureTransport.server(root);
        var accounts = new AccountStore(null);
        try (var server = new MultiplayerServer("127.0.0.1", 0, null, accounts, identity.context(),
                Terrain.DEFAULT_SEED, GameConfig.sandbox(), ProductionCatalog.cityGame(),
                Terrain.CURRENT_VERSION, SessionProfile.STAGING)) {
            var listener = new FutureTask<Void>(() -> { server.run(); return null; });
            new Thread(listener).start();
            try (var socket = SecureTransport.connect("127.0.0.1", server.port(), identity.fingerprint())) {
                var in = request(socket, 30, "tester");
                assertEquals(31, in.readInt());
                assertFalse(in.readBoolean());
                assertTrue(in.readUTF().contains("latest client"));
            }
            try (var client = new MultiplayerClient("127.0.0.1", server.port(), "tester",
                    "test-password".toCharArray(), true, identity.fingerprint())) {
                assertEquals(31, client.serverProtocol);
                assertEquals(64, client.sessionLimit);
                AdmissionStage.await(server, 1);
                var denied = assertThrows(MultiplayerClient.AuthenticationException.class,
                        () -> new MultiplayerClient("127.0.0.1", server.port(), "TESTER",
                                "test-password".toCharArray(), false, identity.fingerprint()));
                assertEquals("This account is already playing.", denied.getMessage());
            }
            AdmissionStage.await(server, 0);
        }
    }

    @Test void incompleteSnapshotsHaveIndependentBudgetAndReleaseReservations() throws Exception {
        var identity = SecureTransport.server(root);
        var sockets = new ArrayList<Socket>();
        try (var server = new MultiplayerServer("127.0.0.1", 0, null, new AccountStore(null),
                identity.context(), Terrain.DEFAULT_SEED, GameConfig.sandbox(), ProductionCatalog.cityGame(),
                Terrain.CURRENT_VERSION)) {
            var listener = new FutureTask<Void>(() -> { server.run(); return null; });
            new Thread(listener).start();
            for (int i = 0; i < 4; i++) {
                var socket = SecureTransport.connect("127.0.0.1", server.port(), identity.fingerprint());
                sockets.add(socket);
                var in = request(socket, 30, "user" + i);
                assertEquals(30, in.readInt());
                assertTrue(in.readBoolean());
                in.readUTF();
                assertEquals(i + 1, in.readInt()); // First snapshot field remains the player ID.
                var pending = Protocol.Pose.read(in);
                assertFalse(server.playerOccupied(atFeet(pending)));
                in.readUTF();
                in.readLong();
                in.readInt();
                dev.jayms.net.model.ModelLibrary.read(in);
                Inventory.read(in, true);
                in.readUnsignedByte();
                for (int j = 0; j < 3; j++) assertEquals(0, in.readInt());
                CityFrame.read(in);
            }
            var busy = assertThrows(MultiplayerClient.AuthenticationException.class,
                    () -> new MultiplayerClient("127.0.0.1", server.port(), "extra",
                            "test-password".toCharArray(), true, identity.fingerprint()));
            assertEquals("Snapshot busy. Try again later.", busy.getMessage());
            for (int i = 0; i < 3; i++) {
                sockets.get(i).getOutputStream().write(255);
                sockets.get(i).getOutputStream().flush();
                assertEquals(-1, sockets.get(i).getInputStream().read());
                sockets.get(i).close();
            }
            ServerMetricsTest.until(() -> server.metricsSnapshot().reservedSessions() == 1);
            assertEquals(3, server.metricsSnapshot().rejected().get(ServerMetrics.Rejection.INVALID_READY));
            // Last connection gets the full production READY deadline. Give its TLS
            // close notification extra time so the two read deadlines never compete.
            sockets.get(3).setSoTimeout(25000);
            assertEquals(-1, sockets.get(3).getInputStream().read());
            sockets.get(3).close();
            AdmissionStage.await(server, 0);
            Protocol.Edit spawn;
            try (var client = new MultiplayerClient("127.0.0.1", server.port(), "user3",
                    "test-password".toCharArray(), false, identity.fingerprint())) {
                assertEquals(32, client.sessionLimit);
                AdmissionStage.await(server, 1);
                spawn = atFeet(client.spawn);
                ServerMetricsTest.until(() -> server.playerOccupied(spawn));
                var high = new Protocol.Pose(client.id, -64, 90, -64, 0, 0, 0, 0, true);
                client.move(high);
                ServerMetricsTest.until(() -> server.playerOccupied(atFeet(high)));
                assertFalse(server.playerOccupied(spawn));
                client.move(new Protocol.Pose(client.id, -64, Terrain.MIN_Y + 1, -64, 0, 0));
                ServerMetricsTest.until(() -> server.playerOccupied(spawn));
                assertFalse(server.playerOccupied(atFeet(high)));
            }
            ServerMetricsTest.until(() -> !server.playerOccupied(spawn));
        } finally {
            for (var socket : sockets) socket.close();
        }
    }

    private static Protocol.Edit atFeet(Protocol.Pose p) {
        return new Protocol.Edit((int) Math.floor(p.x()), (int) Math.floor(p.y()),
                (int) Math.floor(p.z()), Blocks.WOOD);
    }
}
