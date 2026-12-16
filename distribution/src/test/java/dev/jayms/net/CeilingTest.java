package dev.jayms.net;

import dev.jayms.net.city.*;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import static dev.jayms.net.BaselineHost.*;
import static dev.jayms.net.SessionProfile.*;
import static dev.jayms.net.Subscriptions.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class CeilingTest {
    CeilingTest() throws IOException {}
    @TempDir Path dir;
    final AccountStore accounts=new AccountStore(null);
    SecureTransport.ServerIdentity tls;
    final MultiplayerServer.Streams enabled=new CeilingProfile();

    private MultiplayerServer start(String bind,MultiplayerServer.Streams streams,Subscriptions.Mode mode) throws IOException {
        return new MultiplayerServer(bind,0,null,accounts,tls.context(),SEED,GameConfig.sandbox(),
                ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,streams,TRIAL512,mode);
    }

    @Test void trialRequiresExplicitAgreement() throws Exception {
        tls=SecureTransport.server(dir);
        assertThrows(IllegalArgumentException.class,() -> start("localhost",enabled,FILTER));
        assertThrows(IllegalArgumentException.class,() -> start(HOST,enabled,OFF));
        assertThrows(IllegalArgumentException.class,() -> start(HOST,new MultiplayerServer.Streams(){},FILTER));
        for (var profile:List.of(TRIAL512,TRIAL1000)) {
            assertThrows(IllegalArgumentException.class,() -> SessionProfile.parse(profile.name().toLowerCase()));
            for (int[] pair:List.of(new int[]{14,profile.capacity},new int[]{15,profile.capacity+1})) {
                var bytes=new ByteArrayOutputStream();
                var out=new DataOutputStream(bytes);
                for (int v:pair) out.writeInt(v);
                assertThrows(IOException.class,() -> readCapacity(
                        new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())),profile.version));
            }
        }
        try (var server=start(HOST,enabled,FILTER)) {
            listen(server);
            for (SessionProfile profile:new SessionProfile[]{null,MIXED256,TRIAL1000})
                assertThrows(IOException.class,() -> join(server,"alice",profile));
            assertEquals(0,server.metricsSnapshot().reservedSessions());
        }
    }

    void listen(MultiplayerServer server) {
        AdmissionStage.background(() -> {
            try { server.run(); } catch (IOException error) { throw new UncheckedIOException(error); }
        });
    }

    MultiplayerClient join(MultiplayerServer server,String user,SessionProfile profile) throws IOException {
        return new MultiplayerClient(HOST,server.port(),user,"test-password".toCharArray(),
                true,tls.fingerprint(),5000,profile);
    }

    private Protocol.Pose at(MultiplayerClient c,float x) {
        return new Protocol.Pose(c.id,x,HEIGHT+.01f,100.5f,0,0);
    }

    final int[] cells={-1,-1};

    void await(MultiplayerClient a,MultiplayerClient b,BooleanSupplier ready) throws Exception {
        long limit=System.nanoTime()+5_000_000_000L;
        do {
            for (var c:List.of(a,b)) {
                c.poll(chunk -> {},e -> {
                    if (e.x()==128 && e.z()==100 && e.y()==HEIGHT) cells[c==a?0:1]=e.type();
                });
                assertTrue(c.connected());
            }
            if (ready.getAsBoolean()) return;
            Thread.sleep(5);
        } while (System.nanoTime()<limit);
        fail("seam timeout");
    }

    void move(MultiplayerClient a,MultiplayerClient b,float left,float right) throws Exception {
        a.move(at(a,left));
        b.move(at(b,right));
        await(a,b,() -> a.covers(128,100) && b.covers(128,100)
                && a.players.containsKey(b.id) && a.players.get(b.id).x()==right
                && b.players.containsKey(a.id) && b.players.get(a.id).x()==left);
    }

    @Test void crossingKeepsOnePickupAndRejectsOverlappingPlacement() throws Exception {
        tls=SecureTransport.server(dir);
        var block=new Protocol.Edit(128,HEIGHT,100,Blocks.STONE);
        try (var server=start(HOST,enabled,FILTER)) {
            var fixture=new ArrayList<Protocol.Edit>();
            for (int x=125;x<=131;x++) fixture.add(new Protocol.Edit(x,HEIGHT-1,100,Blocks.STONE));
            fixture.add(block);
            server.applyCityEdits(fixture);
            listen(server);
            try (var a=join(server,"alice",TRIAL512);var b=join(server,"bob",TRIAL512)) {
                assertTrue(a.id<b.id);
                for (int i=0;i<3;i++) {
                    move(a,b,127.4f,129.6f);
                    move(a,b,129.6f,127.4f);
                }
                move(a,b,127.4f,129.6f);
                assertTrue(a.edit(block.withType(Blocks.AIR),at(a,127.4f),0));
                await(a,b,() -> !a.editPending() && cells[0]==Blocks.AIR && cells[1]==Blocks.AIR
                        && a.inventory.countType(Blocks.STONE)==1);
                assertTrue(a.lastEditAccepted());
                assertEquals(0,b.inventory.countType(Blocks.STONE));
                move(a,b,127.4f,127.9f);
                assertTrue(a.edit(block,at(a,127.4f),0));
                await(a,b,() -> !a.editPending());
                assertFalse(a.lastEditAccepted());
                move(a,b,127.4f,129.6f);
                assertTrue(a.edit(block,at(a,127.4f),0));
                await(a,b,() -> !a.editPending() && cells[0]==Blocks.STONE && cells[1]==Blocks.STONE
                        && a.inventory.countType(Blocks.STONE)==0 && a.drops.isEmpty() && b.drops.isEmpty());
                assertTrue(a.lastEditAccepted());
                server.inspect(() -> {
                    assertTrue(((Map<?,?>)MixedHost.field(server,"drops")).isEmpty());
                    var world=(WorldVoxels)MixedHost.field(server,"voxels");
                    assertEquals(Blocks.STONE,world.type(128,HEIGHT,100));
                    var items=(Map<?,?>)MixedHost.field(server,"inventories");
                    for (var c:List.of(a,b))
                        assertEquals(0,((Inventory)items.get(c.username)).countType(Blocks.STONE));
                    return null;
                });
            }
        }
    }
}
