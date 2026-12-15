package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.io.*;
import java.net.Socket;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import dev.jayms.net.city.*;
import dev.jayms.net.model.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import org.junit.jupiter.api.*;

class SubscriptionTest {
    @Test void shadow() {
        for (int spread : new int[]{512,24,4}) {
            int enter = spread == 4 ? 1 : 32, exit = spread == 4 ? 2 : 40;
            var random = new Random(228);
            Map<Integer,Protocol.Pose> poses = new HashMap<>();
            Map<Integer,ItemDrop> drops = new HashMap<>();
            var index = new SpatialIndex(poses::get);
            var graph = new Subscriptions(index,poses::get,drops::get,enter,exit);
            boolean[][] players = new boolean[65][65], items = new boolean[65][65];
            int global=0, proposed=0, churn=0, misses=0, extras=0;
            for (int step=0;step<2000;step++) {
                int id = step%64+1;
                var p = new Protocol.Pose(id,random.nextInt(-spread,spread),random.nextInt(-8,8),
                        random.nextInt(-spread,spread),0,0);
                poses.put(id,p);
                index.track(p);
                var old = graph.current(id);
                var next = graph.plan(p,old);
                graph.install(id,next);
                for (var q : poses.values()) {
                    int j = q.id();
                    if (id==j) continue;
                    double distance = Math.hypot(Math.hypot(p.x()-q.x(),p.z()-q.z()),p.y()-q.y());
                    boolean prior = players[id][j];
                    boolean want = distance <= 16 || distance <= (prior ? exit : enter);
                    players[id][j]=players[j][id]=want;
                    boolean got = graph.current(j).players().contains(id);
                    assertEquals(got,next.players().contains(j));
                    global++;
                    if (got || prior) proposed++;
                    if (got != prior) { churn+=2; proposed++; }
                    if (want && !got) misses++;
                    if (!want && got) extras++;
                }
                for (var d : drops.values()) {
                    int j = d.id();
                    boolean prior = items[id][j];
                    boolean want = required(p,d,prior ? exit : enter);
                    items[id][j]=want;
                    boolean got = next.drops().contains(j);
                    assertEquals(got,graph.watching(j).contains(id));
                    if (got != prior) { churn++; proposed++; }
                    if (want && !got) misses++;
                    if (!want && got) extras++;
                }
                var d = new ItemDrop(id,1,1,p.x(),p.y()+1,p.z());
                drops.put(id,d);
                index.track(d);
                var watching = graph.update(d);
                for (var q : poses.values()) {
                    int j=q.id();
                    boolean prior=items[j][id];
                    boolean want=required(q,d,prior ? exit : enter);
                    items[j][id]=want;
                    boolean got=watching.contains(j);
                    assertEquals(got,graph.current(j).drops().contains(id));
                    global++;
                    if (got || prior) proposed++;
                    if (got != prior) churn++;
                    if (want && !got) misses++;
                    if (!want && got) extras++;
                }
            }
            System.out.printf("Shadow spread=%d enter=%d exit=%d global=%d proposed=%d churn=%d misses=%d extras=%d%n",
                    spread,enter,exit,global,proposed,churn,misses,extras);
            assertEquals(0,misses);
            assertEquals(0,extras);
        }
    }

    private static boolean required(Protocol.Pose p, ItemDrop d, int radius) {
        double xz=Math.hypot(d.x()-p.x(),d.z()-p.z());
        return Math.hypot(xz,d.y()-p.y())<=radius || Math.hypot(xz,d.y()-p.y()-.7)<=2;
    }

    @TempDir Path root;
    SecureTransport.ServerIdentity identity;

    MultiplayerServer start(MultiplayerServer.Streams streams, Subscriptions.Mode mode) throws Exception {
        return start(streams,mode,SessionProfile.STAGING);
    }

    MultiplayerServer start(MultiplayerServer.Streams streams, Subscriptions.Mode mode, SessionProfile profile) throws Exception {
        identity=SecureTransport.server(root.resolve("tls"));
        var file=root.resolve("pile.dat");
        var server=new MultiplayerServer("127.0.0.1",0,java.nio.file.Files.exists(file) ? file : null,new AccountStore(null),identity.context(),
                Terrain.DEFAULT_SEED,GameConfig.sandbox(),ProductionCatalog.cityGame(),3,streams,
                profile,mode);
        new Thread(new FutureTask<Void>(() -> { server.run(); return null; })).start();
        return server;
    }

    MultiplayerClient login(MultiplayerServer server,String name,boolean register) throws IOException {
        return new MultiplayerClient("127.0.0.1",server.port(),name,"test-password".toCharArray(),
                register,identity.fingerprint());
    }

    static void until(BooleanSupplier condition, MultiplayerClient... clients) throws Exception {
        long end=System.nanoTime()+5_000_000_000L;
        do {
            for (var c : clients) {
                c.poll();
                assertTrue(c.connected(),c.status());
            }
            if (condition.getAsBoolean()) return;
            Thread.sleep(2);
        } while (System.nanoTime()<end);
        fail("Network event timeout");
    }

    static Protocol.Pose at(MultiplayerClient c, float offset) {
        return new Protocol.Pose(c.id,c.spawn.x()+offset,c.spawn.y(),c.spawn.z(),0,0,0,0,true);
    }

    static void roster(MultiplayerClient c, Set<Integer> ids) {
        assertEquals(ids,c.players.keySet());
        assertEquals(ids,c.names.keySet());
        assertEquals(ids,c.remotePlayers.keySet());
    }

    @Test @Timeout(30) void repeatedCrossings() throws Exception {
        try (var server=start(new MultiplayerServer.Streams(){},Subscriptions.Mode.FILTER);
             var a=login(server,"still",true)) {
            try (var b=login(server,"moving",true)) {
                assertTrue(b.subscribeBridges());
                until(() -> a.players.containsKey(b.id) && b.bridgeReady(),a,b);
                var previous=b.remotePlayers.get(a.id);
                for (int i=0;i<100;i++) {
                    for (float offset : new float[]{33,40}) {
                        var pose=at(b,offset);
                        b.move(pose);
                        until(() -> pose.equals(a.players.get(b.id)),a,b);
                        assertSame(previous,b.remotePlayers.get(a.id));
                        Thread.sleep(10);
                    }
                    b.move(at(b,41));
                    until(() -> a.players.isEmpty() && b.players.isEmpty(),a,b);
                    roster(a,Set.of());
                    roster(b,Set.of());
                    Thread.sleep(10);
                    var near=at(b,32);
                    b.move(near);
                    until(() -> near.equals(a.players.get(b.id)) && b.players.containsKey(a.id),a,b);
                    roster(a,Set.of(b.id));
                    roster(b,Set.of(a.id));
                    assertNotSame(previous,b.remotePlayers.get(a.id));
                    previous=b.remotePlayers.get(a.id);
                    Thread.sleep(10);
                }
                assertEquals(400,server.traffic().churn());
                System.out.println("100 exit/reentry cycles "+server.traffic());
            }
            until(() -> a.players.isEmpty(),a);
            try (var again=login(server,"moving",false)) {
                until(() -> a.players.containsKey(again.id),a,again);
                roster(a,Set.of(again.id));
            }
        }
    }

    @Test void detailReentryBeforeFirstPose() throws Exception {
        var streams=new MultiplayerServer.Streams(){};
        assertThrows(IllegalArgumentException.class,()->start(streams,Subscriptions.Mode.OFF,SessionProfile.DETAIL));
        try (var server=start(streams,Subscriptions.Mode.FILTER,SessionProfile.DETAIL);
             var a=login(server,"idle",true)) {
            try (var b=login(server,"mobile",true)) {
                until(()->a.players.containsKey(b.id) && b.players.containsKey(a.id),a,b);
                b.move(at(b,50));
                until(()->a.players.isEmpty() && b.players.isEmpty(),a,b);
                b.move(at(b,25));
                b.move(at(b,26));
                until(()->at(b,26).equals(a.players.get(b.id)) && b.players.containsKey(a.id),a,b);
            }
            until(()->a.players.isEmpty(),a);
            var summary=server.subscriptionSummary();
            assertFalse(summary.contains("proposed"));
            var sent=server.metricsSnapshot().sent();
            for (var family:List.of(ServerMetrics.Family.MOVE,ServerMetrics.Family.JOIN,ServerMetrics.Family.LEAVE)) {
                var count=sent.get(family);
                assertTrue(count.messages()>0);
                assertTrue(summary.contains(family+" messages="+count.messages()+" bytes="+count.bytes()));
            }
        }
    }

    @Test void shadowLeavesGlobalFramesIntact() throws Exception {
        try (var server=start(new MultiplayerServer.Streams(){},Subscriptions.Mode.SHADOW);
             var a=login(server,"still",true);var b=login(server,"moving",true)) {
            var far=at(b,-100);
            b.move(far);
            until(() -> far.equals(a.players.get(b.id)),a,b);
            assertEquals(2,server.traffic().churn());
            assertEquals("Sandbox subscriptions "+server.traffic(),server.subscriptionSummary());
            roster(a,Set.of(b.id));
        }
    }

    @Test void pausedWriterAndPollAcrossReentry() throws Exception {
        var stopped=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        var streams=new MultiplayerServer.Streams() {
            volatile int pause;
            public void delivered(int id,long queued,long started,long flushed,boolean last) {
                if (pause==id) {
                    stopped.countDown();
                    try { resume.await(1500,TimeUnit.MILLISECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
            }
        };
        try (var server=start(streams,Subscriptions.Mode.FILTER);
             var a=login(server,"still",true);var b=login(server,"moving",true)) {
            assertTrue(b.subscribeBridges());
            until(() -> a.players.containsKey(b.id) && b.bridgeReady(),a,b);
            var previous=a.remotePlayers.get(b.id);
            streams.pause=a.id;
            b.move(at(b,1));
            assertTrue(stopped.await(1,TimeUnit.SECONDS));
            b.move(at(b,2));
            var tree=new SparseVoxelOctree(8);
            tree.set(3,3,3,0xffe65a91);
            assertTrue(b.createModel(new ModelDefinition("Pink",tree)));
            until(() -> b.modelResults>0,b);
            int item=b.inventory.type(0);
            assertNotNull(b.models.get(item));
            var held=new Protocol.Pose(b.id,11,b.spawn.y(),24,0,0,0,0,true,1,item);
            b.move(held);
            b.move(at(b,100));
            until(() -> b.players.isEmpty(),b);
            b.move(held);
            until(() -> b.players.containsKey(a.id),b);
            resume.countDown();
            until(() -> held.equals(a.players.get(b.id)),a);
            assertNotNull(a.models.get(item));
            assertNotSame(previous,a.remotePlayers.get(b.id));
            assertTrue(server.metricsSnapshot().backlog().coalesced()>0);
            assertTrue(b.drop(0,held));
            until(() -> a.drops.containsKey(a.id),a,b);
            var d=a.drops.get(a.id);
            assertEquals(item,d.type());
            var denied=new Protocol.Edit(1,(int)b.spawn.y(),1,0);
            assertTrue(b.edit(denied,at(b,-100)));
            until(() -> !b.pending(denied) && a.players.isEmpty(),a,b);
            assertTrue(b.drops.isEmpty());
            assertTrue(b.craft(999,at(b,0)));
            until(() -> !b.craftPending() && b.drops.containsKey(d.id()),a,b);
            roster(b,Set.of(a.id));
            a.move(new Protocol.Pose(a.id,d.x(),d.y(),d.z(),0,0));
            until(() -> a.drops.isEmpty() && b.drops.isEmpty() && a.inventory.type(0)==item,a,b);
            roster(b,Set.of(a.id));
        } finally { resume.countDown(); }
    }

    private int pile(int x, int count) throws IOException {
        int floor = new Terrain(Terrain.DEFAULT_SEED,3).column(8,24).height()+2;
        try (var out = new DataOutputStream(java.nio.file.Files.newOutputStream(root.resolve("pile.dat")))) {
            out.writeInt(Protocol.MAGIC);
            out.writeInt(-8);
            out.writeLong(Terrain.DEFAULT_SEED);
            out.writeInt(3);
            new ModelLibrary().write(out);
            out.writeInt(2);
            new Protocol.Edit(x,floor,24,Blocks.STONE).write(out);
            new Protocol.Edit(x,floor-1,24,Blocks.STONE).write(out);
            out.writeInt(0);
            out.writeInt(count);
            for (int id=1; id<=count; id++)
                new ItemDrop(id,Blocks.STONE,1,x+.5f,floor+1.3f,24.5f).write(out);
        }
        return floor;
    }

    @Test void denseStepAndExit() throws Exception {
        int count = 10000;
        pile(41,count);
        try (var server=start(new MultiplayerServer.Streams(){},Subscriptions.Mode.FILTER);
             var c=login(server,"visitor",true)) {
            assertTrue(c.drops.isEmpty());
            for (int offset : new int[]{2,-8,2,-8}) {
                c.move(at(c,offset));
                int expected = offset == 2 ? count : 0;
                long end=System.nanoTime()+5_000_000_000L;
                do {
                    Thread.sleep(16);
                    c.poll();
                    assertTrue(c.connected(),c.status());
                } while (c.drops.size()!=expected && System.nanoTime()<end);
                assertEquals(expected,c.drops.size());
                for (int id=1;id<=expected;id++) assertEquals(1,c.drops.get(id).count());
            }
            var sent=server.metricsSnapshot().sent().get(ServerMetrics.Family.DROP);
            assertEquals(4L*count,sent.messages());
            assertEquals(19L*4*count,sent.bytes());
            assertNull(server.transportFailure());
        }
    }

    @Test void readyReconcilesFrozenSnapshot() throws Exception {
        int count = 2000;
        int floor = pile(23,count);
        var frozen=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        var streams=new MultiplayerServer.Streams() {
            volatile boolean gate;
            public OutputStream socket(Socket socket) throws IOException {
                if (!gate) return socket.getOutputStream();
                return new FilterOutputStream(socket.getOutputStream()) {
                    boolean first=true;
                    public void write(byte[] b,int off,int len) throws IOException {
                        if (first && len>=9 && b[off+8]==1) { // successful auth, snapshot captured
                            frozen.countDown();
                            try {
                                if (!resume.await(5,TimeUnit.SECONDS)) throw new IOException("gate timeout");
                            } catch (InterruptedException e) { throw new IOException(e); }
                        }
                        first=false;
                        out.write(b,off,len);
                    }
                };
            }
        };
        try (var server=start(streams,Subscriptions.Mode.FILTER);var a=login(server,"miner",true)) {
            var mine=new Protocol.Edit(11,(int)a.spawn.y()-1,24,0);
            assertTrue(a.edit(mine,a.spawn));
            until(() -> a.drops.containsKey(count+1),a);
            streams.gate=true;
            var pending=new FutureTask<>(() -> login(server,"joining",true));
            new Thread(pending).start();
            assertTrue(frozen.await(5,TimeUnit.SECONDS));
            server.applyCityEdits(List.of(new Protocol.Edit(23,floor,24,Blocks.AIR)));
            a.move(at(a,3));
            until(() -> a.drops.size()==count
                    && a.drops.values().stream().allMatch(d -> d.y()<floor+.3f),a);
            assertTrue(a.craft(999,at(a,100)));
            until(() -> !a.craftPending(),a);
            resume.countDown();
            try (var b=pending.get(5,TimeUnit.SECONDS)) {
                assertEquals(a.spawn,b.players.get(a.id));
                assertEquals(count+1,b.drops.size());
                assertTrue(b.drops.get(1).y()>floor+1);
                assertTrue(b.subscribeBridges());
                until(b::bridgeReady,a,b);
                roster(b,Set.of());
                roster(a,Set.of());
                assertEquals(count,b.drops.size());
                assertFalse(b.drops.containsKey(count+1));
                assertTrue(b.drops.values().stream().allMatch(d -> d.y()<floor+.3f));
                assertNull(server.transportFailure());
            }
        } finally { resume.countDown(); }
    }
}
