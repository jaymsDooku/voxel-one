package dev.jayms.net;

import dev.jayms.net.city.*;
import dev.jayms.net.mobile.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static dev.jayms.net.BaselineHost.*;

class MixedGatewayTest {
    @TempDir Path dir;

    @Test void queuedChangeRevokesCoverageUntilReplacementFlushes()throws Exception{
        var stream=new ChunkStream(Terrain.CURRENT_VERSION,new dev.jayms.net.model.ModelLibrary(),List.of());
        var frames=new ArrayList<Outbox.Frame>();
        var view=stream.new View(frames::add,frame->true,true);
        view.ready(new Protocol.Pose(1,1,50,1,0,0));
        assertEquals(Protocol.CHUNK_CENTER,frames.remove(0).bytes()[0]);
        for(int i=0;i<=ChunkStream.WINDOW;i++)
            stream.publish(List.of(new Protocol.Edit(i,50,1,Blocks.STONE)),List.of(view));
        var invalidate=new DataInputStream(new ByteArrayInputStream(frames.get(ChunkStream.WINDOW).bytes()));
        assertEquals(Protocol.CHUNK_CENTER,invalidate.readByte());
        assertEquals(Integer.MAX_VALUE,invalidate.readInt());
        view.ack(1,false);
        assertEquals(Protocol.CHUNK_PAGE,frames.get(ChunkStream.WINDOW+1).bytes()[0]);
        view.ack(2,false);
        var restore=new DataInputStream(new ByteArrayInputStream(frames.get(ChunkStream.WINDOW+2).bytes()));
        assertEquals(Protocol.CHUNK_CENTER,restore.readByte());
        assertEquals(0,restore.readInt());
        assertEquals(0,restore.readInt());
    }

    @Test void cachedStateAndLiveChangesOverPinnedTransport()throws Exception{
        var tls=SecureTransport.server(dir.resolve("tls"));
        var world=dir.resolve("world.dat");
        seed(world,false,MixedTrial.fixture(128));
        var profile=SessionProfile.MIXED128;
        var delivery=new MixedHost.Delivery();
        try(var server=new MultiplayerServer(HOST,0,world,new AccountStore(null),tls.context(),SEED,
                GameConfig.sandbox(),ProductionCatalog.cityGame(),Terrain.CURRENT_VERSION,
                delivery,profile,Subscriptions.Mode.FILTER)){
            AdmissionStage.background(()->{
                try{server.run();}catch(IOException e){throw new UncheckedIOException(e);}
            });
            var target=new MobileGateway.Target(HOST,server.port(),tls.fingerprint());
            try(var gateway=new MobileGateway(0,target,target,profile)){
                gateway.start();
                String pw=UUID.randomUUID().toString();
                Object old;
                try(var p=new MixedPhone(gateway.port(),0)){
                    p.login("sandbox",pw,true,128);
                    p.move(MixedTrial.pose(0,0,1));
                    p.state();
                    long visits=gateway.metrics().get("visits");
                    old=p.previous.get("terrainRevision");
                    assertFalse(p.post("state",Map.of(),200).containsKey("cells"));
                    assertEquals(visits,gateway.metrics().get("visits"));
                    assertTrue(p.post("state",Map.of("terrainCache",false),200).containsKey("cells"));
                    assertEquals(Blocks.STONE,p.cell());
                    p.edit(0);
                    assertNotEquals(old,p.previous.get("terrainRevision"));
                    assertEquals(0,p.cell());
                    var stale=new HashMap<>(p.previous);
                    stale.put("terrainRevision",old);
                    p.previous=stale;
                    assertTrue(p.post("state",Map.of(),200).containsKey("cells"));
                    p.state();
                    assertFalse((boolean)p.post("action",Map.of("kind","edit","blockX",500,"blockY",HEIGHT,
                            "blockZ",100,"type",0,"slot",0),200).get("editAccepted"));
                    p.post("state",Map.of("focusX",9000,"focusZ",9000),409);
                    p.state();
                    assertEquals(1,p.count());
                    var evidence=delivery.inspect(server,0);
                    assertEquals(Map.of(0,1),evidence.get("holders"));
                    assertEquals(Blocks.AIR,evidence.get("cell"));
                    assertTrue((double)evidence.get("inventoryFlushAgeMs")>=0);
                    assertEquals(1,MixedHost.phone(gateway,0).get("stones"));
                    // Server-originated fractional cells reach the cache through the same
                    // ordered stream as ordinary player edits, including removal to air.
                    for (var change : List.of(
                            new Protocol.Edit(100,HEIGHT,100,Blocks.piece(Blocks.LED,4),4,8,8,8,0x2385fe),
                            new Protocol.Edit(100,HEIGHT,100,0))) {
                        var prior=p.previous.get("terrainRevision");
                        server.applyCityEdits(List.of(change));
                        long deadline=System.nanoTime()+3_000_000_000L;
                        do {
                            Thread.sleep(10);
                            p.state();
                            assertTrue(System.nanoTime()<deadline);
                        } while(prior.equals(p.previous.get("terrainRevision")));
                        assertEquals(change.type()==0?0:Blocks.LED,p.cell());
                    }
                    p.logout(true);
                }
                assertEquals(0,gateway.metrics().get("sessions"));
                try(var p=new MixedPhone(gateway.port(),0)){
                    p.login("sandbox",pw,false,128);
                    assertNotEquals(old,p.previous.get("terrainRevision"));
                    p.move(MixedTrial.pose(0,0,1));
                    p.state();
                    assertEquals(0,p.cell());
                    assertEquals(1,p.count());
                    var field=MobileGateway.class.getDeclaredField("sessions");
                    field.setAccessible(true);
                    var session=((Map<?,?>)field.get(gateway)).values().iterator().next();
                    var last=session.getClass().getDeclaredField("lastUsed");
                    last.setAccessible(true);
                    last.setLong(session,System.nanoTime()-901_000_000_000L);
                    p.post("state",Map.of(),401);
                    assertEquals(0,gateway.metrics().get("sessions"));
                }
            }
        }
    }
}
