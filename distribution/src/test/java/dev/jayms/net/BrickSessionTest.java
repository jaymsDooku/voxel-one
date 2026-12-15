package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.DenseDistrict;
import dev.jayms.net.city.*;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class BrickSessionTest {
    @TempDir Path root;
    private SecureTransport.ServerIdentity identity;
    private AccountStore accounts;

    private MultiplayerServer start(Path save) throws Exception {
        var server = new MultiplayerServer("127.0.0.1",0,save,accounts,identity.context(),
                Terrain.DEFAULT_SEED,GameConfig.sandbox(),ProductionCatalog.cityGame(),3,SessionProfile.BRICKS);
        var listener = new FutureTask<Void>(() -> { server.run(); return null; });
        new Thread(listener).start();
        return server;
    }

    private MultiplayerClient client(MultiplayerServer server, boolean register) throws IOException {
        return new MultiplayerClient("127.0.0.1",server.port(),"visitor","test-password".toCharArray(),
                register,identity.fingerprint());
    }

    @Test void denseDistrictReplaysEveryOverrideAndModelAcrossReconnect() throws Exception {
        identity=SecureTransport.server(root.resolve("tls"));
        accounts=new AccountStore(null);
        var file=root.resolve("server.dat");
        var district=DenseDistrict.create(root.resolve("offline.dat"));
        try(var out=new DataOutputStream(Files.newOutputStream(file))) {
            out.writeInt(Protocol.MAGIC);
            out.writeInt(-9);
            out.writeLong(district.seed);
            out.writeInt(district.generatorVersion);
            district.models.write(out);
            BrickEdits.write(out,BrickEdits.Frame.snapshot(district.generatorVersion,district.edits),district.models);
            out.writeInt(0);
            out.writeInt(0);
        }
        var changes=List.of(DenseDistrict.BLUE,DenseDistrict.PANEL,DenseDistrict.BLUE);
        try (var server=start(file)) {
            try (var c=client(server,true)) {
                assertEquals(SessionProfile.BRICKS.version,c.serverProtocol);
                assertEquals(List.copyOf(district.edits.values()),c.initialEdits);
                AdmissionStage.await(server,1);
                for(var e:changes) {
                    server.applyCityEdits(List.of(e));
                    WorldVoxels.remember(district.edits,e);
                }
                var seen=new ArrayList<Protocol.Edit>();
                long deadline=System.nanoTime()+5_000_000_000L;
                while(seen.size()<changes.size() && System.nanoTime()<deadline) {
                    seen.addAll(c.poll());
                    Thread.sleep(5);
                }
                assertEquals(changes,seen);
            }
            AdmissionStage.await(server,0);
            try(var c=client(server,false)) {
                assertEquals(district.models.get(9).definition().fingerprint(),c.models.get(9).definition().fingerprint());
                assertEquals(List.copyOf(district.edits.values()),c.initialEdits);
            }
            server.persist();
        }
        try(var server=start(file);var c=client(server,false)) {
            assertEquals(district.models.get(9).definition().fingerprint(),c.models.get(9).definition().fingerprint());
            assertEquals(List.copyOf(district.edits.values()),c.initialEdits);
        }
    }

    @Test void exhaustedRevisionDeniesTrustedAndPlayerEditsBeforeMutation() throws Exception {
        identity = SecureTransport.server(root.resolve("tls"));
        accounts = new AccountStore(null);
        var file = root.resolve("server.dat");
        var models = new ModelLibrary();
        try (var out = new DataOutputStream(Files.newOutputStream(file))) {
            out.writeInt(Protocol.MAGIC);
            out.writeInt(-9);
            out.writeLong(Terrain.DEFAULT_SEED);
            out.writeInt(3);
            models.write(out);
            BrickEdits.write(out,new BrickEdits.Frame(3,-1,BrickEdits.MAX_REVISION,List.of()),models);
            out.writeInt(0);
            out.writeInt(0);
        }
        var single = new Protocol.Edit(10,(int) Protocol.spawnY()-1,24,0);
        try (var server = start(file); var c = client(server,true)) {
            assertThrows(IllegalStateException.class, () -> server.applyCityEdits(List.of(single)));
            assertTrue(c.edit(single,new Protocol.Pose(c.id,9,Protocol.spawnY(),24,45,0)));
            long until = System.nanoTime()+5_000_000_000L;
            while (c.pending(single) && System.nanoTime()<until) {
                // The authoritative cell replay clears first, then restores its solid leaves.
                c.poll();
                Thread.sleep(5);
            }
            assertFalse(c.pending(single));
            assertTrue(c.notice().contains("rejected"));
            server.persist();
        }
        try (var server = start(file); var c = client(server,false)) {
            assertTrue(c.initialEdits.isEmpty());
        }
    }

    private BrickEdits.Frame initialSnapshot(DataInputStream in) throws IOException {
        assertEquals(SessionProfile.BRICKS.version,in.readInt());
        assertTrue(in.readBoolean());
        in.readUTF();
        in.readInt();
        Protocol.Pose.read(in);
        in.readUTF();
        in.readLong();
        int generator = in.readInt();
        var models = ModelLibrary.read(in);
        Inventory.read(in,true);
        in.readUnsignedByte();
        var baseline = BrickEdits.read(in,generator,models,true);
        assertEquals(0,in.readInt());
        assertEquals(0,in.readInt());
        CityFrame.read(in);
        return baseline;
    }

    @Test void orderedCatchupOverflowRefusesReadyThenReconnectsFromSnapshot() throws Exception {
        identity = SecureTransport.server(root.resolve("tls"));
        accounts = new AccountStore(null);
        var block = new Protocol.Edit(-2,72,-1,Blocks.STONE);
        try (var server = start(root.resolve("server.dat"))) {
            try (var socket = SecureTransport.connect("127.0.0.1",server.port(),identity.fingerprint())) {
                socket.setSoTimeout(10000);
                var in = AdmissionTest.request(socket,SessionProfile.BRICKS.version,"visitor");
                assertTrue(initialSnapshot(in).edits().isEmpty());
                for (int i=0;i<257;i++) server.applyCityEdits(List.of(block));
                socket.getOutputStream().write(Protocol.READY);
                socket.getOutputStream().flush();
                assertEquals(-1,in.read());
            }
            AdmissionStage.await(server,0);
            assertEquals(1,server.metricsSnapshot().rejected().get(ServerMetrics.Rejection.OUTPUT_QUEUE));
            try (var c = client(server,false)) {
                assertEquals(List.of(block),c.initialEdits);
            }
        }
    }

    @Test void readyGapCoversChildDeletionThenLiveBatchReconnectAndColdRestart() throws Exception {
        identity = SecureTransport.server(root.resolve("tls"));
        accounts = new AccountStore(null);
        var file = root.resolve("server.dat");
        var parent = new Protocol.Edit(-2,72,-1,Blocks.STONE);
        var child = BrickEdits.fine(-17,1152,-1,0,0);
        var batch = new ArrayList<Protocol.Edit>();
        for (int i=0;i<4096;i++) batch.add(BrickEdits.fine(-64+(i&15),1120+(i>>4&15),
                -16+(i>>8),Blocks.piece(Blocks.LED,4),i%16));
        var single = new Protocol.Edit(10,(int) Protocol.spawnY()-1,24,0);
        try (var server = start(file)) {
            server.applyCityEdits(List.of(parent,child));
            try (var socket = SecureTransport.connect("127.0.0.1",server.port(),identity.fingerprint())) {
                socket.setSoTimeout(10000);
                var in = AdmissionTest.request(socket,SessionProfile.BRICKS.version,"joining");
                var baseline = initialSnapshot(in);
                assertEquals(List.of(parent,child),baseline.edits());
                // Parent value stays unchanged, while the old child override disappears.
                server.applyCityEdits(List.of(parent));
                socket.getOutputStream().write(Protocol.READY);
                socket.getOutputStream().flush();
                assertEquals(Protocol.READY,in.readUnsignedByte());
                assertEquals(Protocol.CITY_WORLD,in.readUnsignedByte());
                var catchup = BrickEdits.read(in,baseline.generator(),new ModelLibrary(),false);
                assertTrue(new BrickEdits.Cursor(baseline).advance(catchup));
                assertEquals(List.of(parent),catchup.edits());
            }
            AdmissionStage.await(server,0);
            try (var c = client(server,true)) {
                assertEquals(SessionProfile.BRICKS.version,c.serverProtocol);
                assertEquals(List.of(parent),c.initialEdits);
                AdmissionStage.await(server,1);
                server.applyCityEdits(batch);
                var seen = new ArrayList<Protocol.Edit>();
                long until = System.nanoTime()+5_000_000_000L;
                while (seen.size() < batch.size() && System.nanoTime()<until) {
                    seen.addAll(c.poll());
                    Thread.sleep(5);
                }
                assertEquals(batch,seen);
                assertTrue(c.edit(single,new Protocol.Pose(c.id,9,Protocol.spawnY(),24,45,0)));
                until = System.nanoTime()+5_000_000_000L;
                while (c.pending(single) && System.nanoTime()<until) {
                    seen.addAll(c.poll());
                    Thread.sleep(5);
                }
                assertFalse(c.pending(single));
                assertTrue(seen.contains(single));
            }
            AdmissionStage.await(server,0);
            try (var c = client(server,false)) {
                assertEquals(batch.size()+2,c.initialEdits.size());
                assertTrue(c.initialEdits.contains(single));
                assertFalse(c.initialEdits.contains(child));
            }
        }
        try (var server = start(file); var c = client(server,false)) {
            assertEquals(parent,c.initialEdits.get(0));
            assertEquals(batch,c.initialEdits.subList(1,4097));
            assertEquals(single,c.initialEdits.get(4097));
        }
        var saved = Files.readAllBytes(file);
        Files.write(file,Arrays.copyOf(saved,saved.length-1));
        assertThrows(IOException.class,() -> start(file));
    }
}
