package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import static dev.jayms.net.ServerMetrics.Family.*;

import dev.jayms.*;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.city.*;
import dev.jayms.net.model.*;
import java.io.*;
import java.net.Socket;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class ChunkStreamTest {
    @TempDir Path root;
    private SecureTransport.ServerIdentity tls;
    private static final Edit PARENT = new Edit(-1,80,24,Blocks.STONE);
    private static final Edit CHILD = new Edit(-1,80,24,Blocks.piece(Blocks.LED,4),4,1,2,3,0x2385fe);
    private static final Edit LAMP = new Edit(-2,80,24,Blocks.LED).withColor(0x113355);

    private MultiplayerServer start(MultiplayerServer.Streams streams) throws Exception {
        return start(3,streams);
    }

    private MultiplayerServer start(int generator, MultiplayerServer.Streams streams) throws Exception {
        if (tls == null) tls = SecureTransport.server(root.resolve("tls"));
        var server = new MultiplayerServer("127.0.0.1",0,null,new AccountStore(null),tls.context(),
                Terrain.DEFAULT_SEED,GameConfig.sandbox(),ProductionCatalog.cityGame(),generator,streams,SessionProfile.CHUNKS);
        new Thread(new FutureTask<Void>(() -> { server.run(); return null; })).start();
        return server;
    }

    private MultiplayerClient join(MultiplayerServer server) throws IOException {
        return new MultiplayerClient("127.0.0.1",server.port(),"visitor","test-password".toCharArray(),
                true,tls.fingerprint());
    }

    private static void until(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!done.getAsBoolean()) {
            if (System.nanoTime() >= deadline) fail("Timed out waiting for chunk stream");
            Thread.sleep(5);
        }
    }

    private static void await(MultiplayerClient c, World world, BooleanSupplier done) throws Exception {
        until(() -> {
            c.poll(world::clearChunk,world::apply);
            assertTrue(c.connected(),c.status());
            return done.getAsBoolean();
        });
    }

    @Test void queuedCentersRetainCoordinatesAndCoverageOrder() throws IOException {
        var chunks = new ChunkStream(3, new ModelLibrary(), List.of());
        var pending = new ArrayDeque<Runnable>();
        var delivered = new ArrayList<Outbox.Frame>();
        var view = chunks.new View(delivered::add, ignored -> true, true,
                (charge, task) -> pending.add(task));
        view.ready(new Protocol.Pose(1, -1, 80, 24, 0, 0));
        view.move(new Protocol.Pose(1, 32, 80, -33, 0, 0));
        assertTrue(delivered.isEmpty());
        pending.forEach(Runnable::run);
        assertEquals(3, delivered.size());
        int[][] centers = {{-1, 1}, {Integer.MAX_VALUE, Integer.MAX_VALUE}, {2, -3}};
        for (int i = 0; i < centers.length; i++) {
            var frame = delivered.get(i);
            assertEquals(CHUNK_PAGE, frame.family());
            var data = new DataInputStream(new ByteArrayInputStream(frame.bytes()));
            assertEquals(Protocol.CHUNK_CENTER, data.readUnsignedByte());
            assertEquals(centers[i][0], data.readInt());
            assertEquals(centers[i][1], data.readInt());
            assertEquals(-1, data.read());
        }
    }

    @Test void spawnDoesNotScaleWithRemoteOverrides() throws Exception {
        long small = measure(100), large = measure(10_000);
        assertTrue(small > 0 && large * 10 < small * 11);
    }

    private long measure(int remote) throws Exception {
        try (var server = start(new MultiplayerServer.Streams() {})) {
            server.applyCityEdits(List.of(PARENT,CHILD));
            var batch = new ArrayList<Edit>();
            for (int i = 0; i < remote; i++) batch.add(new Edit(1000+i,80,24,Blocks.STONE));
            server.applyCityEdits(batch);
            try (var c = join(server)) {
                assertTrue(c.chunkStream());
                assertEquals(List.of(PARENT,CHILD),c.initialEdits);
                // Round trip an edit after READY, fencing every catch-up page.
                AdmissionStage.await(server,1);
                server.applyCityEdits(List.of(LAMP));
                var observed = new ArrayList<Edit>();
                until(() -> { observed.addAll(c.poll()); return observed.contains(LAMP); });
                assertEquals(List.of(LAMP),observed);
                until(() -> server.metricsSnapshot().received().get(CHUNK_ACK).messages() == 1);
                var sent = server.metricsSnapshot().sent();
                assertEquals(1,sent.get(CHUNK_PAGE).messages());
                long snapshot = sent.get(SNAPSHOT).bytes();
                long total = snapshot + sent.get(READY).bytes() + sent.get(CHUNK_PAGE).bytes();
                System.out.printf("CHUNKS remote=%d snapshot=%d snapshot+READY+probe=%d%n", remote,snapshot,total);
                return total;
            }
        }
    }

    @Test void skippedDeltaRepairsOneChunkDuringLiveChanges() throws Exception {
        var fault = new MultiplayerServer.Streams() {
            boolean dropped;
            @Override public boolean deliverChunkDelta(BrickEdits.Frame frame) {
                if (!dropped && frame.edits().equals(List.of(PARENT))) {
                    dropped = true;
                    return false;
                }
                return true;
            }
        };
        try (var server = start(fault)) {
            server.applyCityEdits(List.of(PARENT,CHILD));
            try (var c = join(server); var world = new World(c.seed,c.models,c.generatorVersion)) {
                AdmissionStage.await(server,1);
                c.initialEdits.forEach(world::apply);
                var p = ChunkStream.key(CHILD);
                world.addChunk(p,ChunkGenerator.generate(p,world.terrain()));
                assertEquals(WorldVoxels.encode(CHILD),world.regionValue(CHILD));
                assertTrue(c.createModel(ModelGenerators.arcadeWindow()));
                await(c,world,() -> c.models.has(9));
                var model = new Edit(-3,80,24,9);
                server.applyCityEdits(List.of(PARENT)); // The identical parent erased its child.
                server.applyCityEdits(List.of(LAMP));
                server.applyCityEdits(List.of(model));
                await(c,world,() -> world.sample(-3,80,24) == 9);
                assertTrue(fault.dropped);
                assertEquals(1,server.metricsSnapshot().received().get(CHUNK_REQUEST).messages());
                assertEquals(List.of(PARENT,LAMP,model),List.copyOf(world.editsInChunk(p)));
                assertEquals(WorldVoxels.encode(PARENT),world.regionValue(CHILD));
                var next = CHILD.withColor(0x987654);
                server.applyCityEdits(List.of(next));
                await(c,world,() -> world.regionValue(next) == WorldVoxels.encode(next));
                world.addChunk(p,ChunkGenerator.generate(p,world.terrain()));
                assertEquals(WorldVoxels.encode(next),world.regionValue(next));
                assertEquals(WorldVoxels.encode(LAMP),world.regionValue(LAMP));
                assertEquals(9,world.sample(-3,80,24));
                assertEquals(1,server.metricsSnapshot().received().get(CHUNK_REQUEST).messages());
            }
        }
    }

    @Test void readyRaceAndMovementReinstallFreshBaselines() throws Exception {
        var race = new MultiplayerServer.Streams() {
            MultiplayerServer owner;
            @Override public OutputStream socket(Socket socket) throws IOException {
                return new FilterOutputStream(socket.getOutputStream()) {
                    int flushes;
                    @Override public void flush() throws IOException {
                        if (++flushes == 2) owner.applyCityEdits(List.of(PARENT));
                        super.flush();
                    }
                };
            }
        };
        try (var server = start(race)) {
            race.owner = server;
            var distant = new Edit(512,80,24,Blocks.WOOD);
            server.applyCityEdits(List.of(PARENT,CHILD,distant));
            try (var c = join(server); var world = new World(c.seed,c.models,c.generatorVersion)) {
                assertEquals(List.of(PARENT,CHILD),c.initialEdits);
                c.initialEdits.forEach(world::apply);
                await(c,world,() -> world.regionValue(CHILD) == WorldVoxels.encode(PARENT));
                c.move(new Protocol.Pose(c.id,512,85,24,-90,0,0,0,true));
                await(c,world,() -> world.sample(512,80,24) == Blocks.WOOD);
                assertTrue(world.editsInChunk(ChunkStream.key(PARENT)).isEmpty());
                server.applyCityEdits(List.of(CHILD));
                c.move(c.spawn);
                await(c,world,() -> world.regionValue(CHILD) == WorldVoxels.encode(CHILD));
                assertTrue(world.editsInChunk(ChunkStream.key(distant)).isEmpty());
            }
        }
    }

    @Test void receiptBatchStopsAtBufferedBoundariesAndInterveningCommands() throws Exception {
        var bytes=new ByteArrayOutputStream();
        var out=new DataOutputStream(bytes);
        for(int i=1;i<=10;i++){out.writeByte(Protocol.CHUNK_ACK);out.writeLong(i);}
        out.writeByte(Protocol.CHUNK_REQUEST);out.writeLong(11);
        out.writeByte(Protocol.CHUNK_ACK);out.writeLong(12);
        out.writeByte(Protocol.CHUNK_ACK);out.writeLong(14);
        var source=new ChunkStream.Input(new ByteArrayInputStream(bytes.toByteArray()));
        var in=new DataInputStream(source);
        assertEquals(Protocol.CHUNK_ACK,in.readUnsignedByte());
        assertEquals(8,source.receipts(in,in.readLong()));
        assertEquals(Protocol.CHUNK_ACK,in.readUnsignedByte());
        assertEquals(2,source.receipts(in,in.readLong()));
        assertEquals(Protocol.CHUNK_REQUEST,in.readUnsignedByte());
        assertEquals(11,in.readLong());
        assertEquals(Protocol.CHUNK_ACK,in.readUnsignedByte());
        assertThrows(IOException.class,()->source.receipts(in,in.readLong()));

        var fragment=new ChunkStream.Input(new ByteArrayInputStream(bytes.toByteArray(),0,12){
            @Override public synchronized int read(byte[] b,int off,int len){
                if(available()==0)fail("blocking lookahead");
                return super.read(b,off,len);
            }
        });
        var partial=new DataInputStream(fragment);
        assertEquals(Protocol.CHUNK_ACK,partial.readUnsignedByte());
        assertEquals(1,fragment.receipts(partial,partial.readLong()));
        assertEquals(Protocol.CHUNK_ACK,partial.readUnsignedByte());
    }

    @Test void creditStallPreservesModelOrderAndRepairFallsBackToSnapshot() throws Exception {
        var models=new ModelLibrary();
        var floor=new ArrayList<Edit>();
        for(int x=-16;x<0;x++)floor.add(new Edit(x,81,24,Blocks.STONE));
        var chunks=new ChunkStream(3,models,floor);
        var pages=new ArrayDeque<Outbox.Frame>();
        var view=chunks.new View(frame->{
            if(frame.bytes()[0]==Protocol.CHUNK_PAGE)pages.add(frame);
        },delta->true,true);
        var receiver=new ChunkStream.Receiver(3);
        var pose=new Protocol.Pose(1,-1,80,24,0,0);
        view.ready(pose);
        assertEquals(floor,decode(receiver,pages.remove()).edits());
        view.acknowledge(1,1);
        for(int i=1;i<=8;i++)chunks.publish(List.of(LAMP.withColor(i)),List.of(view));
        models.register(ModelGenerators.arcadeWindow(),"fixture");
        var custom=new Edit(-3,80,24,9);
        chunks.publish(List.of(PARENT,CHILD,custom),List.of(view));
        assertEquals(8,pages.size());
        for(int i=1;i<=8;i++)assertEquals(List.of(LAMP.withColor(i)),decode(receiver,pages.remove()).edits());
        assertThrows(IOException.class,()->view.acknowledge(2,9));
        assertThrows(IOException.class,()->view.acknowledge(3,1));
        view.acknowledge(2,8);
        var tail=pages.remove();
        var in=new DataInputStream(new ByteArrayInputStream(tail.bytes()));
        assertEquals(Protocol.CHUNK_PAGE,in.readUnsignedByte());
        var delta=receiver.receive(in,models);
        assertNull(delta.reset());
        assertEquals(List.of(PARENT,CHILD,custom),delta.edits());
        view.ack(delta.id(),true);
        var repair=new DataInputStream(new ByteArrayInputStream(pages.remove().bytes()));
        assertEquals(Protocol.CHUNK_PAGE,repair.readUnsignedByte());
        var baseline=receiver.receive(repair,models);
        assertEquals(ChunkStream.key(custom),baseline.reset());
        assertTrue(baseline.edits().containsAll(List.of(PARENT,CHILD,custom)));
        assertThrows(IOException.class,()->view.acknowledge(delta.id(),1));
        view.acknowledge(baseline.id(),1);
        assertTrue(pages.isEmpty());
    }

    @Test void leavingWithQueuedDeltasRequiresFreshCutOnReturn() throws Exception {
        var chunks=new ChunkStream(3,new ModelLibrary(),List.of(PARENT,CHILD));
        var pages=new ArrayDeque<Outbox.Frame>();
        var view=chunks.new View(frame->{
            if(frame.bytes()[0]==Protocol.CHUNK_PAGE)pages.add(frame);
        },delta->true,true);
        var receiver=new ChunkStream.Receiver(3);
        var pose=new Protocol.Pose(1,-1,80,24,0,0);
        view.ready(pose);
        decode(receiver,pages.remove());
        view.acknowledge(1,1);
        for(int i=1;i<=9;i++)chunks.publish(List.of(LAMP.withColor(i)),List.of(view));
        view.move(new Protocol.Pose(1,512,80,24,0,0));
        for(int i=1;i<=8;i++)decode(receiver,pages.remove());
        view.acknowledge(2,8);
        var forgotten=decode(receiver,pages.remove());
        assertEquals(ChunkStream.key(PARENT),forgotten.reset());
        assertTrue(forgotten.edits().isEmpty());
        view.acknowledge(forgotten.id(),1);
        view.move(pose);
        var fresh=decode(receiver,pages.remove());
        assertNotNull(fresh.reset());
        assertEquals(List.of(PARENT,CHILD,LAMP.withColor(9)),fresh.edits());
    }

    @Test void slowGameThreadCapsQueuedAndOutstandingChanges() throws Exception {
        try (var server = start(new MultiplayerServer.Streams() {}); var c = join(server);
                var world = new World(c.seed,c.models,c.generatorVersion)) {
            AdmissionStage.await(server,1);
            for (int i = 1; i <= 100; i++) server.applyCityEdits(List.of(LAMP.withColor(i)));
            until(() -> server.metricsSnapshot().sent().get(CHUNK_PAGE).messages() >= ChunkStream.WINDOW);
            assertEquals(ChunkStream.WINDOW,server.metricsSnapshot().sent().get(CHUNK_PAGE).messages());
            assertEquals(0,server.metricsSnapshot().received().get(CHUNK_ACK).messages());
            await(c,world,() -> world.regionValue(LAMP) == WorldVoxels.encode(LAMP.withColor(100)));
            assertEquals(ChunkStream.WINDOW+1,server.metricsSnapshot().sent().get(CHUNK_PAGE).messages());
        }
    }

    private static ChunkStream.Update decode(ChunkStream.Receiver receiver, Outbox.Frame frame) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(frame.bytes()));
        assertEquals(Protocol.CHUNK_PAGE,in.readUnsignedByte());
        var update = receiver.receive(in,new ModelLibrary());
        assertEquals(-1,in.read());
        return update;
    }

    @Test void denseBaselineIsAtomicAndUsesOneCut() throws Exception {
        var dense = new ArrayList<Edit>();
        for (int i = 0; i <= ChunkStream.PAGE; i++)
            dense.add(BrickEdits.fine(i%256,80*16,16*16+i/256,Blocks.piece(Blocks.LED,4),i));
        var chunks = new ChunkStream(3,new ModelLibrary(),dense);
        var frames = new ArrayList<Outbox.Frame>();
        var view = chunks.new View(frames::add, delta -> true);
        var pose = new Protocol.Pose(1,8,81,24,-90,0);
        assertTrue(view.spawn(pose).isEmpty());
        view.ready(pose);
        assertEquals(2,frames.size());
        var receiver = new ChunkStream.Receiver(3);
        var first = decode(receiver,frames.get(0));
        assertTrue(first.edits().isEmpty());
        assertNull(first.reset());
        var change = dense.get(0).withColor(0xfeabcd);
        chunks.publish(List.of(change), List.of(view));
        var last = decode(receiver,frames.get(1));
        assertEquals(ChunkStream.key(change),last.reset());
        assertEquals(dense,last.edits());
        assertEquals(List.of(change),decode(receiver,frames.get(2)).edits());
        assertThrows(IOException.class, () -> view.ack(1,true)); // Only deltas may be retried.
    }

    private static DataInputStream baseline(List<Edit> edits, int total) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeLong(1);
        out.writeInt(-1);
        out.writeInt(5);
        out.writeInt(1);
        out.writeByte(1);
        out.writeInt(0);
        out.writeInt(total);
        BrickEdits.write(out,new BrickEdits.Frame(3,-1,edits.size(),edits),new ModelLibrary());
        return new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
    }

    @Test void wrongChunkDuplicateAndOversizeRejectedAndEmptyReplacementRestoresTerrain() throws Exception {
        var models = new ModelLibrary();
        for (var bad : List.of(baseline(List.of(new Edit(0,80,24,Blocks.WOOD)),1),
                baseline(List.of(CHILD,PARENT),2),baseline(List.of(CHILD,CHILD),2),
                baseline(List.of(CHILD),0),baseline(List.of(),BrickEdits.MAX_EDITS+1)))
            assertThrows(IOException.class,() -> new ChunkStream.Receiver(3).receive(bad,models));
        var empty = new ChunkStream.Receiver(3).receive(baseline(List.of(),0),models);
        assertEquals(ChunkStream.key(PARENT),empty.reset());
        assertTrue(empty.edits().isEmpty());
        try (var world = new World(Terrain.DEFAULT_SEED,models,3)) {
            int original = world.regionValue(CHILD);
            world.apply(CHILD);
            world.clearChunk(empty.reset());
            assertEquals(original,world.regionValue(CHILD));
            assertTrue(world.editedCellsInChunk(empty.reset()).isEmpty());
            assertFalse(world.skyEdits(new ChunkPos(-1,0,1)).hasNext());
        }
    }

    @Test void plazaKeepaliveObservesDelayedDecisionExactlyOnceWithoutDispatch() throws Exception {
        var trial = new Plaza("64");
        try (var server = start(new MultiplayerServer.Streams() {}); var c = join(server)) {
            trial.desktop[0] = c;
            // With no item to spend this placement must be rejected.
            trial.pending[0] = 3;
            trial.issued[0] = System.nanoTime();
            assertTrue(c.edit(PARENT,c.spawn));
            until(() -> {
                trial.keepAlive(0,false);
                return trial.pending[0] == 0;
            });
            trial.keepAlive(0,true);
            trial.keepAlive(0,false);
            assertEquals(1,trial.blocked);
            assertEquals(0,trial.nextAction[0]);
            assertFalse(c.editPending());
            assertEquals(1,server.metricsSnapshot().received().get(BLOCK).messages());
        } finally {
            trial.pool.shutdownNow();
            java.nio.file.Files.delete(trial.root);
        }
    }

    @Test void playerResultsResolveRequestsWithoutReplayingUnversionedCells() throws Exception {
        try (var server = start(new MultiplayerServer.Streams() {}); var c = join(server);
                var world = new World(c.seed,c.models,c.generatorVersion)) {
            var spawn = c.spawn;
            var dig = new Edit((int)spawn.x(),(int)spawn.y()-1,(int)spawn.z(),0);
            assertTrue(c.edit(dig,spawn));
            await(c,world,() -> !c.pending(dig));
            assertEquals(List.of(dig),List.copyOf(world.editsInChunk(ChunkStream.key(dig))));
            long revision = world.editsVersion();
            assertEquals(1,revision);
            assertTrue(c.edit(dig,spawn)); // Already empty.
            await(c,world,() -> !c.pending(dig));
            assertTrue(c.notice().contains("rejected"));
            assertEquals(revision,world.editsVersion());
            assertEquals(1,server.metricsSnapshot().sent().get(CHUNK_PAGE).messages());
        }
    }

    @Test void fullHeightTransfersDoNotSpendCommandBudget() throws Exception {
        try (var server = start(4,new MultiplayerServer.Streams() {})) {
            var edits = new ArrayList<Edit>();
            for (int offset : new int[]{0,512})
                for (int x = -4; x <= 4; x++)
                    for (int z = -3; z <= 5; z++)
                        for (int y = -2; y <= 15; y++)
                            edits.add(new Edit(offset+x*16+13,y*16,z*16+13,Blocks.WOOD));
            server.applyCityEdits(edits);
            int area = 9*9*18;
            try (var c = join(server)) {
                assertEquals(area,c.initialEdits.size());
                var far = new Protocol.Pose(c.id,512,85,24,-90,0,0,0,true);
                for (int trip = 1; trip <= 3; trip++) {
                    c.move(trip % 2 == 1 ? far : c.spawn);
                    long target = 2L*area*trip;
                    var installed = new ArrayList<Edit>();
                    long end = System.nanoTime() + 10_000_000_000L;
                    while (server.metricsSnapshot().received().get(CHUNK_ACK).messages() < target) {
                        installed.addAll(c.poll());
                        assertTrue(c.connected(),c.status());
                        assertTrue(System.nanoTime() < end,"Transfer stalled");
                        Thread.sleep(1);
                    }
                    int start = trip % 2 == 1 ? area : 0;
                    assertEquals(area,installed.size());
                    assertEquals(new HashSet<>(edits.subList(start,start+area)),new HashSet<>(installed));
                }
                assertEquals(0,server.metricsSnapshot().rejected().get(ServerMetrics.Rejection.MESSAGE_RATE));
                var live = new Edit(512,80,24,Blocks.LED).withColor(0xabcdef);
                server.applyCityEdits(List.of(live));
                until(() -> c.poll().contains(live));
            }
        }
    }

    @Test void forgettingTheFinalVerticalSiblingReclaimsColumnMarkers() throws Exception {
        try (var world = new World(Terrain.DEFAULT_SEED,new ModelLibrary(),3)) {
            for (int x = -128; x < 128; x++) {
                var column = new ChunkPos(x,0,1);
                var lower = new Edit(x*16,64,24,Blocks.WOOD);
                var upper = new Edit(x*16,80,24,Blocks.WOOD);
                world.apply(lower);
                world.apply(upper);
                long version = world.skyEditRevision(column);
                world.clearChunk(ChunkStream.key(lower));
                assertTrue(world.skyEditRevision(column) > version);
                assertEquals(upper,world.skyEdits(column).next());
                long stamp = world.skyStamp();
                world.clearChunk(ChunkStream.key(upper));
                assertEquals(0,world.skyEditRevision(column));
                assertFalse(world.skyColumns().contains(column));
                assertTrue(world.skyStamp() > stamp);
                assertEquals(column,world.skyChange(world.skyStamp()));
            }
            assertEquals(4*256,world.editsVersion());
            assertTrue(world.skyColumns().isEmpty());
        }
    }
}
