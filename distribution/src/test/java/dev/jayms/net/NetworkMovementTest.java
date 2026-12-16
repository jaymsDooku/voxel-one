package dev.jayms.net;

import dev.jayms.net.Protocol.*;
import dev.jayms.net.city.*;
import java.nio.file.Path;
import java.io.DataOutputStream;
import dev.jayms.net.mobile.MobileGateway;
import dev.jayms.net.model.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class NetworkMovementTest {
    @TempDir Path directory;
    private SecureTransport.ServerIdentity tls;

    private MultiplayerServer start(GameConfig game) throws Exception {
        tls = SecureTransport.server(directory.resolve("tls"));
        var accounts = new AccountStore(null);
        for (String name : List.of("walker","observer")) accounts.register(name,"test-password".toCharArray());
        var server = new MultiplayerServer("127.0.0.1",0,null,accounts,tls.context(),
                Terrain.DEFAULT_SEED,game,ProductionCatalog.cityGame(),3,new MultiplayerServer.Streams(){},
                SessionProfile.STANDARD,Subscriptions.Mode.OFF,true);
        new Thread(() -> {
            try { server.run(); } catch (Exception e) { throw new AssertionError(e); }
        }).start();
        if (!game.city()) {
            var floor = new ArrayList<Edit>();
            for (int x=5;x<28;x++) floor.add(new Edit(x,80,24,Blocks.STONE));
            server.applyCityEdits(floor);
        }
        return server;
    }

    private MultiplayerClient join(int port,String name) throws Exception {
        var c = new MultiplayerClient("127.0.0.1",port,name,"test-password".toCharArray(),false,tls.fingerprint());
        assertTrue(c.strictMovement);
        return c;
    }

    private void until(BooleanSupplier done, MultiplayerClient... clients) throws Exception {
        long start = System.nanoTime();
        while (!done.getAsBoolean()) {
            for (var c : clients) {
                c.poll();
                assertTrue(c.connected(),c.status());
            }
            if (System.nanoTime()-start > 5_000_000_000L)
                fail(clients[0].notice()+" "+clients[0].authoritative());
            Thread.sleep(5);
        }
    }

    private void ack(MultiplayerClient client,long id) throws Exception {
        until(() -> client.authoritative()!=null && client.authoritative().command()>=id,client);
        assertTrue(client.authoritative().accepted(),() -> client.authoritative().toString());
    }

    @Test void walkFlightLateEditsCorrectionAndFatalInteraction() throws Exception {
        try (var server=start(GameConfig.sandbox());
             var relay=new TrialRelay(server.port(),2,2,75_000_000);
             var c=join(relay.ports[0],"walker");
             var other=join(relay.ports[1],"observer")) {
            assertTrue(c.subscribeBridges());
            until(c::bridgeReady,c);
            int count=0;
            var old = new Pose(c.id,8.5f,81,24.5f,0,0);
            c.move(old);
            count++;
            for (int i=1;i<=8;i++) {
                Thread.sleep(50);
                c.move(new Pose(c.id,8.5f+.375f*i,81,24.5f,0,0));
                count++;
            }
            var current = new Pose(c.id,11.5f,81,24.5f,0,0);
            ack(c,count);
            assertNull(c.takeCorrection());
            for (int i=1;i<=3;i++) {
                Thread.sleep(250);
                current = new Pose(c.id,11.5f+2*i,81,24.5f,0,0);
                c.move(current);
                count++;
            }
            var nearOld = new Edit(7,80,24,0);
            var nearNow = new Edit(18,80,24,0);
            var copied = new Pose(c.id,8.5f,81,24.5f,0,0);
            assertTrue(c.edit(nearOld,copied));
            assertTrue(c.edit(nearNow,copied));
            count+=2;
            var latest=current;
            until(() -> !c.editPending() && latest.equals(other.players.get(c.id)),c,other);
            assertFalse(c.lastEditAccepted());
            ack(c,count);
            assertEquals(latest,c.authoritative().pose());
            server.inspect(() -> {
                var world=(WorldVoxels)MixedHost.field(server,"voxels");
                assertEquals(Blocks.AIR,world.region(nearOld));
                assertEquals(Blocks.STONE,world.region(nearNow));
                return null;
            });
            c.move(new Pose(c.id,80,81,24,0,0));
            int rejected=++count;
            until(() -> c.authoritative().command()==rejected,c);
            assertEquals(latest,c.takeCorrection().pose());
            for (int i=1;i<=8;i++) {
                Thread.sleep(250);
                c.move(new Pose(c.id,17.5f,81+3*i,24.5f,0,0,0,0,true));
                count++;
            }
            ack(c,count);
            long life = c.authoritative().generation();
            c.move(new Pose(c.id,17.5f,105,24.5f,0,0));
            count++;
            for (int y : new int[]{104,102,98,92,85}) {
                Thread.sleep(250);
                c.move(new Pose(c.id,17.5f,y,24.5f,0,0));
                count++;
            }
            Thread.sleep(200);
            assertTrue(c.editCaptured(nearNow,c.captureNow(new Pose(c.id,17.5f,81,24.5f,0,0)),0));
            c.swap(0,1);
            int queued=count+2;
            until(() -> c.authoritative().command()==queued && !c.editPending(),c);
            assertNotEquals(life,c.authoritative().generation());
            assertEquals(MovementWire.Reason.STALE,c.authoritative().reason());
            assertFalse(c.lastEditAccepted());
            assertEquals(c.spawn,c.respawn);
            assertEquals(20,c.health);
            until(() -> c.spawn.equals(other.players.get(c.id)),other);
            c.move(c.spawn);
            ack(c,queued+1);
        }
    }

    @Test void staleCommandCannotSpendWithANewRequestId() throws Exception {
        try (var server=start(GameConfig.sandbox())) {
            long generation;
            try (var c=join(server.port(),"walker")) {
                server.inspect(() -> {
                    var inventories=(Map<?,?>)MixedHost.field(server,"inventories");
                    ((Inventory)inventories.get("walker")).add(Blocks.STONE,2);
                    return null;
                });
                assertTrue(c.drop(0,c.spawn));
                ack(c,1);
                assertEquals(1,c.inventory.count(0));
                generation=c.authoritative().generation();
                // No competing writes. Replay with a distinct inventory request to isolate
                // the movement fence from the old inventory-only request counter.
                var out=(DataOutputStream)MixedHost.field(c,"out");
                new MovementWire.Header(generation,1,1,0,null).write(out);
                out.writeByte(Protocol.DROP_ITEM);
                out.writeInt(2);
                out.writeByte(0);
                c.spawn.write(out);
                out.flush();
                until(() -> c.craftResults==2,c);
                assertEquals(1,c.inventory.count(0));
                c.swap(0,1);
                ack(c,2);
                assertEquals(1,c.inventory.count(1));
            }
            try (var next=join(server.port(),"walker")) {
                next.move(next.spawn);
                ack(next,1);
                assertNotEquals(generation,next.authoritative().generation());
                assertEquals(1,next.inventory.count(1));
            }
        }
    }

    @Test void waterThinLeafAndBareMutation() throws Exception {
        try (var server=start(GameConfig.sandbox());var c=join(server.port(),"walker")) {
            server.applyCityEdits(List.of(new Edit(9,81,24,Blocks.WATER),
                    new Edit(10,82,24,Blocks.piece(Blocks.STONE,4),4,7,0,8)));
            c.move(new Pose(c.id,9.5f,81,24.5f,0,0));
            ack(c,1);
            Thread.sleep(300);
            c.move(new Pose(c.id,11.5f,81,24.5f,0,0));
            until(() -> c.authoritative().command()==2,c);
            assertEquals(MovementWire.Reason.BLOCKED,c.takeCorrection().reason());
            assertEquals(9.5f,c.authoritative().pose().x());
            var tree=new SparseVoxelOctree(8);
            tree.set(3,3,3,0xffe65a91);
            assertTrue(c.createModel(new ModelDefinition("Tiny voxel",tree)));
            ack(c,3);
            assertTrue(c.inventory.count(0)>0);
            server.applyCityEdits(List.of(new Edit(10,82,24,0),new Edit(10,81,24,c.inventory.type(0))));
            c.move(new Pose(c.id,11.5f,81,24.5f,0,0));
            until(() -> c.authoritative().command()==4,c);
            assertEquals(MovementWire.Reason.BLOCKED,c.takeCorrection().reason());
            var out=(DataOutputStream)MixedHost.field(c,"out");
            out.writeByte(Protocol.SWAP);
            out.writeByte(0);
            out.writeByte(1);
            out.flush();
            long deadline=System.nanoTime()+5_000_000_000L;
            while(c.connected() && System.nanoTime()<deadline)Thread.sleep(5);
            assertFalse(c.connected());
        }
    }

    @Test void gatewayClickAndCorrection() throws Exception {
        try (var server=start(GameConfig.sandbox());
             var relay=new TrialRelay(server.port(),1,1,75_000_000)) {
            var target=new MobileGateway.Target("127.0.0.1",relay.ports[0],tls.fingerprint());
            try (var gateway=new MobileGateway(0,target,target)) {
                gateway.start();
                try (var phone=new MixedPhone(gateway.port(),0)) {
                    phone.login("sandbox","test-password",true,32);
                    phone.post("move",Map.of("x",8.5,"y",81,"z",24.5,"yaw",0,
                            "pitch",0,"sequence",++phone.sequence,"capture",true),200);
                    Thread.sleep(250);
                    for(int i=1;i<=5;i++) {
                        phone.move(new Pose(1,8.5f+1.5f*i,81,24.5f,0,0));
                        Thread.sleep(255);
                    }
                    var input=new HashMap<String,Object>(Map.of("kind","edit","blockX",7,"blockY",80,
                            "blockZ",24,"type",0,"slot",0,"sequence",1));
                    input.putAll(Map.of("x",8.5,"y",81,"z",24.5,"yaw",0,"pitch",0));
                    var action=phone.post("action",input,200);
                    assertEquals(true,action.get("editAccepted"));
                    phone.post("action",input,409);
                    assertEquals(16d,((List<?>)action.get("pose")).get(0));
                    phone.move(new Pose(1,90,81,24.5f,0,0));
                    Thread.sleep(850);
                    var correction=phone.post("state",Map.of(),200);
                    assertEquals(true,correction.get("resetPose"));
                    assertEquals(16d,((List<?>)correction.get("pose")).get(0));
                }
            }
        }
    }

    @Test void bridgeReceiptsRemainIndependentAcrossConnections() throws Exception {
        long sequence=(1L<<33)+5;
        try (var server=start(GameConfig.sandbox())) {
            try (var c=join(server.port(),"walker")) {
                assertTrue(c.subscribeBridges());
                until(c::bridgeReady,c);
                assertTrue(c.requestBridge(new BridgeWire.Load(sequence,8,80,24)));
                ack(c,1);
                until(() -> c.bridgeResult()!=null,c);
                assertEquals(sequence,c.bridgeResult().sequence());
                assertFalse(c.bridgeResult().accepted());
            }
            try (var c=join(server.port(),"walker")) {
                assertTrue(c.subscribeBridges());
                until(c::bridgeReady,c);
                assertTrue(c.loadBridge(c.spawn,8,80,24));
                ack(c,1);
                until(() -> c.bridgeResult()!=null,c);
                assertEquals(sequence+1,c.bridgeResult().sequence());
            }
        }
    }

    @Test void historicalRideCannotPullDistantPlayerBackToHorse() throws Exception {
        try (var server=start(GameConfig.cityGame());var c=join(server.port(),"walker")) {
            var horse=c.city.horses().get(0);
            c.move(c.spawn);
            ack(c,1);
            Thread.sleep(450);
            var above=new Pose(c.id,c.spawn.x(),c.spawn.y()+6,c.spawn.z(),0,0,0,0,true);
            c.move(above);
            assertTrue(c.cityCommand(new CityCommand(CityCommand.RIDE,horse.id(),List.of()),null,c.spawn));
            ack(c,3);
            assertEquals("Move closer to the horse",c.notice());
            assertEquals(0,c.authoritative().mount());
            assertEquals(above,c.authoritative().pose());
            assertNull(c.takeCorrection());
        }
    }

    @Test void dismountDuringFallPreservesDamageFromOriginalHeight() throws Exception {
        try (var server=start(GameConfig.cityGame());var c=join(server.port(),"walker")) {
            var horse=c.city.horses().get(0);
            assertTrue(c.cityCommand(new CityCommand(CityCommand.RIDE,horse.id(),List.of()),null,c.spawn));
            ack(c,1);
            var seat=c.takeCorrection().pose();
            int floor=(int)Math.floor(horse.y())-11;
            var shaft=new ArrayList<Edit>();
            for (int z=21;z<=22;z++) for(int y=floor;y<floor+11;y++)
                shaft.add(new Edit(8,y,z,y==floor ? Blocks.STONE : 0));
            server.applyCityEdits(shaft);
            for(int i=1;i<=3;i++) {
                Thread.sleep(250);
                c.move(new Pose(c.id,seat.x(),seat.y()-.65f*i*i,seat.z(),0,0));
            }
            assertTrue(c.cityCommand(new CityCommand(CityCommand.RIDE,0,List.of())));
            ack(c,5);
            var dismounted=c.takeCorrection();
            assertEquals(0,dismounted.mount());
            assertEquals(horse.y()-5.85f,dismounted.pose().y(),.001f);
            for(int i=1;i<=3;i++) {
                Thread.sleep(250);
                c.move(new Pose(c.id,seat.x(),Math.max(floor+1,dismounted.pose().y()-.65f*i*i),seat.z(),0,0));
            }
            ack(c,8);
            assertEquals(13,c.health);
        }
    }

    @Test void serverSeatControlsRiding() throws Exception {
        try (var server=start(GameConfig.cityGame());
             var relay=new TrialRelay(server.port(),1,1,75_000_000);
             var c=join(relay.ports[0],"walker")) {
            var horse=c.city.horses().get(0);
            assertTrue(c.cityCommand(new CityCommand(CityCommand.RIDE,horse.id(),List.of()),null,c.spawn));
            ack(c,1);
            assertEquals(horse.id(),c.authoritative().mount(),c.notice());
            var seat=c.takeCorrection().pose();
            assertEquals(horse.y()+.75f,seat.y());
            Thread.sleep(250);
            c.move(new Pose(c.id,seat.x(),seat.y(),seat.z()+2,0,0));
            ack(c,2);
            assertEquals(MovementWire.Mode.RIDE,c.authoritative().mode());
            assertTrue(c.cityCommand(new CityCommand(CityCommand.RIDE,0,List.of())));
            ack(c,3);
            assertEquals(0,c.takeCorrection().mount());
        }
    }
}
