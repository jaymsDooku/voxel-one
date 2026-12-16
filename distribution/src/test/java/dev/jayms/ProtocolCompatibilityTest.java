package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.city.*;
import dev.jayms.net.model.ModelLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.net.*;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;

class ProtocolCompatibilityTest {
    @TempDir Path temp;

    private void request(DataInputStream in, int version, boolean register) throws IOException {
        assertEquals(Protocol.MAGIC, in.readInt());
        assertEquals(version, in.readInt());
        assertEquals(register ? Protocol.REGISTER : Protocol.LOGIN, in.readUnsignedByte());
        assertEquals("tester", in.readUTF());
        assertEquals("test-password", in.readUTF());
    }

    private void reply(DataOutputStream out, int version, boolean success, String message)
            throws IOException {
        out.writeInt(Protocol.MAGIC);
        out.writeInt(version);
        out.writeBoolean(success);
        out.writeUTF(message);
        out.flush();
    }

    @Test
    void loginAndRegistrationReconnectToLegacyVersionsAndKeepCommandsAligned() throws Exception {
        var identity = SecureTransport.server(temp.resolve("tls"));
        for (int legacyVersion : List.of(14, 15)) {
            for (boolean register : List.of(false, true)) {
                try (var listener = identity.context().getServerSocketFactory()
                        .createServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
                    listener.setSoTimeout(10000);
                    var task = new FutureTask<Void>(() -> {
                        try (var first = listener.accept()) {
                            first.setSoTimeout(10000);
                            request(new DataInputStream(first.getInputStream()), Protocol.VERSION, register);
                            reply(new DataOutputStream(first.getOutputStream()), legacyVersion, false,
                                    "Client version mismatch; download the latest client.");
                        }
                        try (var second = listener.accept()) {
                            second.setSoTimeout(10000);
                            var in = new DataInputStream(second.getInputStream());
                            var out = new DataOutputStream(second.getOutputStream());
                            request(in, legacyVersion, register);
                            reply(out, legacyVersion, true, "Welcome tester");
                            out.writeInt(1);
                            new Protocol.Pose(1, 8, 20, 24, 0, 0, 0, 0, false).write(out);
                            out.writeUTF("tester");
                            out.writeLong(Terrain.DEFAULT_SEED);
                            new ModelLibrary().write(out);
                            new Inventory().write(out);
                            out.writeByte(20);
                            out.writeInt(0); // World edits
                            out.writeInt(0); // Players
                            out.writeInt(0); // Drops
                            CityFrame.empty(GameConfig.cityGame()).write(out, 6);
                            out.flush();
                            assertEquals(Protocol.READY, in.readUnsignedByte());
                            if (legacyVersion == 15) {
                                assertEquals(Protocol.CITY_COMMAND, in.readUnsignedByte());
                                assertEquals(CityCommand.SPECIAL, CityCommand.read(in).kind());
                            }
                            assertEquals(Protocol.CITY_COMMAND, in.readUnsignedByte());
                            assertEquals(CityCommand.ROAD, CityCommand.read(in).kind());
                            out.writeByte(Protocol.CITY_STATE);
                            CityFrame.empty(GameConfig.cityGame()).write(out, 6);
                            out.writeByte(Protocol.CITY_RESULT);
                            out.writeUTF("Road received");
                            out.flush();
                            assertEquals(-1, in.read()); // Client closes; no SPECIAL bytes sent.
                        }
                        return null;
                    });
                    Thread thread = new Thread(task);
                    thread.setDaemon(true);
                    thread.start();
                    try (var client = new MultiplayerClient("127.0.0.1", listener.getLocalPort(),
                            "tester", "test-password".toCharArray(), register, identity.fingerprint())) {
                        assertEquals(legacyVersion, client.serverProtocol);
                        assertTrue(client.city.config().city());
                        assertEquals(Terrain.LEGACY_VERSION, client.generatorVersion);
                        assertFalse(client.cityCommand(new CityCommand(CityCommand.SPECIAL,
                                SpecialBuildings.PORT, List.of(), 0, 0)));
                        assertTrue(client.notice().contains("server update"));
                        assertFalse(client.cityCommand(new CityCommand(CityCommand.EXCHANGE, 0, List.of())));
                        assertFalse(client.cityCommand(new CityCommand(CityCommand.SPECIAL,
                                SpecialBuildings.EXCHANGE, List.of(), 0, 0)));
                        assertFalse(client.cityCommand(new CityCommand(new CityCommand.Capital(
                                0, 1, 0, 1, 1, 1, 0))));
                        assertEquals(legacyVersion == 15, client.cityCommand(new CityCommand(
                                CityCommand.SPECIAL, 1, List.of(), 0, 0)));
                        if (legacyVersion == 14) assertTrue(client.notice().contains("server update"));
                        assertFalse(client.cityCommand(new CityCommand(CityCommand.PARCEL,1,
                                List.of(new dev.jayms.net.city.Polygon.Point(2,0)))));
                        assertFalse(client.cityCommand(new CityCommand(CityCommand.ZONE,12,List.of())));
                        assertTrue(client.notice().contains("server update"));
                        assertTrue(client.cityCommand(new CityCommand(CityCommand.ROAD, 0, List.of())));
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                        while (!client.notice().equals("Road received") && System.nanoTime() < deadline) {
                            client.poll();
                            Thread.sleep(10);
                        }
                        assertEquals("Road received", client.notice());
                    }
                    task.get(10, TimeUnit.SECONDS);
                }
            }
        }
    }

    @Test
    void reviewedProtocol22KeepsAirportCommandsAndBlocksNewRoadActions() throws Exception {
        var identity=SecureTransport.server(temp.resolve("aviation-tls"));
        try(var listener=identity.context().getServerSocketFactory()
                .createServerSocket(0,2,InetAddress.getLoopbackAddress())) {
            listener.setSoTimeout(10000);
            var task=new FutureTask<Void>(() -> {
                try(var first=listener.accept()) {
                    first.setSoTimeout(10000);
                    request(new DataInputStream(first.getInputStream()),Protocol.VERSION,false);
                    reply(new DataOutputStream(first.getOutputStream()),22,false,"Client version mismatch");
                }
                try(var second=listener.accept()) {
                    second.setSoTimeout(10000);
                    var in=new DataInputStream(second.getInputStream());
                    var out=new DataOutputStream(second.getOutputStream());
                    request(in,22,false); reply(out,22,true,"Welcome tester");
                    out.writeInt(1);
                    new Protocol.Pose(1,8,20,24,0,0,0,0,false).write(out);
                    out.writeUTF("tester"); out.writeLong(Terrain.DEFAULT_SEED);
                    out.writeInt(Terrain.CURRENT_VERSION);
                    new ModelLibrary().write(out); new Inventory().write(out);
                    out.writeByte(20); out.writeInt(0); out.writeInt(0); out.writeInt(0);
                    CityFrame.empty(GameConfig.cityGame()).write(out,12); out.flush();
                    assertEquals(Protocol.READY,in.readUnsignedByte());
                    assertEquals(Protocol.CITY_COMMAND,in.readUnsignedByte());
                    assertEquals(10,in.readUnsignedByte()); assertEquals(7,in.readInt());
                    assertEquals(0,in.readUnsignedByte());
                    assertEquals(Protocol.CITY_COMMAND,in.readUnsignedByte());
                    assertEquals(11,in.readUnsignedByte()); assertEquals(8,in.readInt());
                    assertEquals(0,in.readUnsignedByte()); assertEquals(0,in.readUnsignedByte());
                    assertEquals(9,in.readInt());
                    out.writeByte(Protocol.CITY_RESULT); out.writeUTF("Airport packets received"); out.flush();
                    assertEquals(-1,in.read());
                }
                return null;
            });
            var thread=new Thread(task); thread.setDaemon(true); thread.start();
            try(var client=new MultiplayerClient("127.0.0.1",listener.getLocalPort(),
                    "tester","test-password".toCharArray(),false,identity.fingerprint())) {
                assertEquals(22,client.serverProtocol);
                assertFalse(client.cityCommand(new CityCommand(CityCommand.DELETE_ROAD,7,List.of())));
                assertFalse(client.cityCommand(new CityCommand(CityCommand.EDIT_ROAD,7,
                        List.of(new Polygon.Point(3,0)))));
                assertTrue(client.cityCommand(new CityCommand(CityCommand.RUNWAY,7,List.of())));
                assertTrue(client.cityCommand(new CityCommand(CityCommand.FLIGHT,8,List.of(),0,9)));
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while(!client.notice().equals("Airport packets received") && System.nanoTime()<deadline) {
                    client.poll(); Thread.sleep(10);
                }
                assertEquals("Airport packets received",client.notice());
            }
            task.get(10,TimeUnit.SECONDS);
        }
    }

    @Test
    void repairsNeedAnExplicitWelcomeEvenOnCurrentProfiles() throws Exception {
        var identity = SecureTransport.server(temp.resolve("repair-tls"));
        for (var profile : SessionProfile.values()) {
            for (String greeting : List.of("Welcome tester", "Welcome tester [road-repair-v10]",
                    "Welcome other [road-repair-v1]", "Welcome tester [road-repair-v1]")) {
                boolean supported = greeting.equals("Welcome tester [road-repair-v1]");
                try (var listener = identity.context().getServerSocketFactory()
                        .createServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
                    listener.setSoTimeout(10000);
                    var task = new FutureTask<Void>(() -> {
                        if (profile != SessionProfile.STANDARD && !profile.trial()) try (var retry = listener.accept()) {
                            retry.setSoTimeout(10000);
                            request(new DataInputStream(retry.getInputStream()), Protocol.VERSION, false);
                            reply(new DataOutputStream(retry.getOutputStream()), profile.version, false,
                                    "Client version mismatch");
                        }
                        try (var socket = listener.accept()) {
                            socket.setSoTimeout(10000);
                            var in = new DataInputStream(socket.getInputStream());
                            var out = new DataOutputStream(socket.getOutputStream());
                            request(in, profile.version, false);
                            reply(out, profile.version, true, greeting);
                            profile.writeCapabilities(out);
                            out.writeInt(1);
                            new Protocol.Pose(1,8,20,24,0,0,0,0,false).write(out);
                            out.writeUTF("tester");
                            out.writeLong(Terrain.DEFAULT_SEED);
                            out.writeInt(Terrain.CURRENT_VERSION);
                            var models = new ModelLibrary();
                            models.write(out);
                            new Inventory().write(out);
                            out.writeByte(20);
                            if (profile == SessionProfile.BRICKS)
                                BrickEdits.write(out, BrickEdits.Frame.snapshot(Terrain.CURRENT_VERSION,
                                        new WorldVoxels.History()), models);
                            else out.writeInt(0);
                            out.writeInt(0);
                            out.writeInt(0);
                            var city = CityFrame.empty(GameConfig.cityGame());
                            if (profile.cityStream())
                                CityStream.writeLogin(out,new java.util.UUID(0,1),city,new Protocol.Pose(1,8,20,24,0,0));
                            else city.write(out,17);
                            out.flush();
                            assertEquals(Protocol.READY, in.readUnsignedByte());
                            if (supported) {
                                assertEquals(Protocol.CITY_COMMAND, in.readUnsignedByte());
                                assertEquals(CityCommand.REPAIR_ROAD, CityCommand.read(in).kind());
                                out.writeByte(Protocol.CITY_RESULT);
                                out.writeUTF("Repair received");
                            }
                            assertEquals(Protocol.CITY_COMMAND, in.readUnsignedByte());
                            assertEquals(CityCommand.ROAD, CityCommand.read(in).kind());
                            out.writeByte(Protocol.CITY_RESULT);
                            out.writeUTF("Road received");
                            out.flush();
                            assertEquals(-1, in.read());
                        }
                        return null;
                    });
                    var thread = new Thread(task);
                    thread.setDaemon(true);
                    thread.start();
                    try (var client = new MultiplayerClient("127.0.0.1",listener.getLocalPort(),
                            "tester","test-password".toCharArray(),false,identity.fingerprint(),15000,profile.trial() ? profile : null)) {
                        assertFalse(client.subscribeBridges());
                        assertFalse(client.loadBridge(client.spawn,15,80,24));
                        var replies = new java.util.ArrayList<String>();
                        assertEquals(supported, client.cityCommand(
                                new CityCommand(CityCommand.REPAIR_ROAD,1,List.of()), replies::add));
                        if (!supported) assertTrue(client.notice().contains("server update"));
                        assertTrue(client.cityCommand(new CityCommand(CityCommand.ROAD,0,List.of()), replies::add));
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                        while (!client.notice().equals("Road received") && System.nanoTime()<deadline) {
                            client.poll();
                            Thread.sleep(10);
                        }
                        assertTrue(client.connected());
                        assertEquals(supported ? List.of("Repair received","Road received") : List.of("Road received"), replies);
                    }
                    task.get(10,TimeUnit.SECONDS);
                }
            }
        }
    }

    @Test
    void incompatibleVersionsAreRejectedWithActionableDiagnostics() throws Exception {
        var identity = SecureTransport.server(temp.resolve("tls"));
        // Protocol 22 is a supported reconnect target, covered by the aviation retry tests.
        for (int version : List.of(13, 21, 23, 24, 32)) {
            try (var listener = identity.context().getServerSocketFactory()
                    .createServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                listener.setSoTimeout(10000);
                var task = new FutureTask<Void>(() -> {
                    try (var socket = listener.accept()) {
                        socket.setSoTimeout(10000);
                        request(new DataInputStream(socket.getInputStream()), Protocol.VERSION, false);
                        reply(new DataOutputStream(socket.getOutputStream()), version, false, "Mismatch");
                    }
                    return null;
                });
                Thread thread = new Thread(task);
                thread.setDaemon(true);
                thread.start();
                IOException failure = assertThrows(IOException.class, () -> new MultiplayerClient(
                        "127.0.0.1", listener.getLocalPort(), "tester",
                        "test-password".toCharArray(), false, identity.fingerprint()));
                assertTrue(failure.getMessage().contains("server " + version));
                assertTrue(failure.getMessage().contains(version < Protocol.VERSION ? "server needs" : "launcher"));
                task.get(10, TimeUnit.SECONDS);
            }
        }
    }
    @Test
    void extendedRosterChecksSnapshotAndLiveWireOrder() throws Exception {
        var identity = SecureTransport.server(temp.resolve("tls"));
        for (int count : List.of(64, 63)) {
            try (var listener = identity.context().getServerSocketFactory()
                    .createServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
                listener.setSoTimeout(10000);
                var task = new FutureTask<Void>(() -> {
                    try (var first = listener.accept()) {
                        first.setSoTimeout(10000);
                        request(new DataInputStream(first.getInputStream()), 30, false);
                        reply(new DataOutputStream(first.getOutputStream()), 31, false, "Mismatch");
                    }
                    try (var socket = listener.accept()) {
                        socket.setSoTimeout(10000);
                        var in = new DataInputStream(socket.getInputStream());
                        var out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
                        request(in, 31, false);
                        reply(out, 31, true, "Welcome");
                        out.writeInt(1);
                        out.writeInt(64);
                        out.writeInt(1);
                        new Protocol.Pose(1, 8, 20, 24, 0, 0).write(out);
                        out.writeUTF("tester");
                        out.writeLong(Terrain.DEFAULT_SEED);
                        out.writeInt(Terrain.CURRENT_VERSION);
                        new ModelLibrary().write(out);
                        new Inventory().write(out);
                        out.writeByte(20);
                        out.writeInt(0);
                        out.writeInt(count);
                        if (count == 64) {
                            out.flush();
                            assertEquals(-1, in.read());
                            return null;
                        }
                        for (int id = 2; id <= 64; id++) {
                            new Protocol.Pose(id, 8, 20, 24, 0, 0).write(out);
                            out.writeUTF("p" + id);
                        }
                        out.writeInt(0);
                        CityFrame.empty(GameConfig.sandbox()).write(out);
                        out.flush();
                        assertEquals(Protocol.READY, in.readUnsignedByte());
                        out.writeByte(Protocol.READY);
                        for (int id = 1; id <= 66; id++) {
                            if (id == 65) {
                                out.writeByte(Protocol.LEAVE);
                                out.writeInt(2);
                                out.writeByte(Protocol.MOVE);
                                new Protocol.Pose(2, 8, 20, 24, 0, 0).write(out);
                            }
                            out.writeByte(Protocol.JOIN);
                            new Protocol.Pose(id, 8, 20, 24, 0, 0).write(out);
                            out.writeUTF("p" + id);
                        }
                        out.flush();
                        assertEquals(-1, in.read());
                    }
                    return null;
                });
                var thread = new Thread(task);
                thread.setDaemon(true);
                thread.start();
                Callable<MultiplayerClient> connect = () -> new MultiplayerClient("127.0.0.1",
                        listener.getLocalPort(), "tester", "test-password".toCharArray(), false, identity.fingerprint());
                if (count == 64) {
                    assertEquals("Invalid player snapshot", assertThrows(IOException.class, connect::call).getMessage());
                } else try (var client = connect.call()) {
                    task.get(10, TimeUnit.SECONDS);
                    client.poll();
                    assertTrue(client.status().contains("Invalid live player roster"));
                    assertEquals(63, client.players.size());
                    assertEquals(client.players.keySet(), client.names.keySet());
                    assertEquals(client.players.keySet(), client.remotePlayers.keySet());
                    assertFalse(client.players.containsKey(1));
                    assertFalse(client.players.containsKey(2));
                    assertTrue(client.players.containsKey(65));
                }
                task.get(10, TimeUnit.SECONDS);
            }
        }
    }
}
