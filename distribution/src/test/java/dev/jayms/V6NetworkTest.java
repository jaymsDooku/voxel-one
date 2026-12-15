package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.city.GameConfig;
import dev.jayms.net.city.ProductionCatalog;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class V6NetworkTest {
    @TempDir Path temp;
    private static final long SEED = 748291;
    private static final int VERSION = Terrain.detailVersion(8, AlpineSettings.Season.WINTER);
    // V5 ground 200, cumulative V6 ice top 208.5, firn top 211.5 and snow top 213.75.
    private static final Protocol.Edit CUT = new Protocol.Edit(56,208,-480,0,1,0,0,0);

    private MultiplayerClient join(MultiplayerServer server, SecureTransport.ServerIdentity identity,
                                   String name) throws Exception {
        return new MultiplayerClient("127.0.0.1", server.port(), name,
                ("fixture-pass-" + name).toCharArray(), false, identity.fingerprint());
    }

    private List<Protocol.Edit> request(MultiplayerClient actor, Protocol.Edit edit) throws Exception {
        var pose = new Protocol.Pose(actor.id,52,209,-480,-90,0);
        assertTrue(actor.edit(edit, pose));
        long deadline = System.nanoTime() + 8_000_000_000L;
        var updates = new ArrayList<Protocol.Edit>();
        while (actor.pending(edit)) {
            updates.addAll(actor.poll());
            assertTrue(actor.connected());
            assertTrue(System.nanoTime() < deadline, "Missing authoritative cell response");
            if (actor.pending(edit)) Thread.sleep(5);
        }
        assertFalse(updates.isEmpty());
        return updates;
    }

    private static void verifyCell(WorldVoxels cells, boolean cut) {
        var cell = cells.cell(CUT.x(),CUT.y(),CUT.z());
        for (int x=0;x<16;x++) for (int y=0;y<16;y++) for (int z=0;z<16;z++) {
            int expected = y >= 8 ? Blocks.FIRN : cut && x < 8 && z < 8 ? Blocks.AIR : Blocks.ICE;
            assertEquals(expected, WorldVoxels.decode(cell.get(x,y,z)));
        }
    }

    @Test void generatedMixedCellSurvivesRejectionTwoPlayersAndRestart() throws Exception {
        var identity = SecureTransport.server(temp.resolve("tls"));
        var accounts = new AccountStore(temp.resolve("accounts.db"));
        for (String name : List.of("alpine", "observer"))
            accounts.register(name, ("fixture-pass-" + name).toCharArray());
        var save = temp.resolve("detail.dat");
        for (boolean restart : new boolean[]{false,true}) {
            try (var server = new MultiplayerServer("127.0.0.1",0,save,accounts,identity.context(),
                    restart ? 42 : SEED, GameConfig.sandbox(), ProductionCatalog.cityGame(),
                    restart ? Terrain.CURRENT_VERSION : VERSION)) {
                var loop = new FutureTask<Void>(() -> {server.run(); return null;});
                var worker = new Thread(loop);
                worker.start();
                try (var a = join(server,identity,"alpine"); var b = join(server,identity,"observer")) {
                    assertEquals(VERSION,a.generatorVersion);
                    assertEquals(SEED,b.seed);
                    var own = new WorldVoxels(new Terrain(a.seed,a.generatorVersion));
                    var remote = new WorldVoxels(new Terrain(b.seed,b.generatorVersion));
                    a.initialEdits.forEach(own::apply);
                    b.initialEdits.forEach(remote::apply);
                    verifyCell(own,restart);
                    verifyCell(remote,restart);
                    if (restart) {
                        assertEquals(List.of(CUT),b.initialEdits);
                        continue;
                    }
                    var mixed = new Protocol.Edit(CUT.x(),CUT.y(),CUT.z(),0);
                    own.apply(mixed); // Predict a full removal. The server must restore both strata.
                    request(a,mixed).forEach(own::apply);
                    verifyCell(own,false);
                    assertTrue(a.drops.isEmpty());
                    request(a,CUT).forEach(own::apply);
                    verifyCell(own,true);
                    long deadline = System.nanoTime()+8_000_000_000L;
                    while (remote.region(CUT) != 0) {
                        b.poll().forEach(remote::apply);
                        assertTrue(System.nanoTime()<deadline,"Observer missed the edit");
                        Thread.sleep(5);
                    }
                    verifyCell(remote,true);
                    request(a,CUT).forEach(own::apply);
                    verifyCell(own,true);
                    assertEquals(1,a.drops.size());
                    var drop = a.drops.values().iterator().next();
                    assertEquals(Blocks.piece(Blocks.ICE,1),drop.type());
                    assertEquals(1,drop.count());
                } finally {
                    server.close();
                    worker.join(5000);
                    assertFalse(worker.isAlive());
                    loop.get();
                }
            }
        }
    }
}
