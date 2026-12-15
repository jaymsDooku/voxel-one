package dev.jayms.net;

import dev.jayms.net.city.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in whole-owner restart comparison. TLS identity creation and shutdown are outside timing. */
class BridgeJournalBenchmark {
    @TempDir Path root;

    private byte[] checkpoint(boolean legacy, boolean sleeping) throws Exception {
        var fixture=new BridgeJournalTest();
        var body=fixture.moving();
        if (sleeping) {
            var sim=new BridgeFall(fixture.deck);
            while (!sim.advance(.1f)) assertTrue(sim.ticks()<SpanLedger.MAX_TICKS);
            var span=new SpanLedger(1,fixture.deck.sources(),fixture.deck.fall(),sim.ticks());
            span.destinations().forEach(fixture::apply);
            body=new BridgeJournal.Body(span,true,-span.fall(),0);
        }
        var bytes=new ByteArrayOutputStream();
        try (var out=new DataOutputStream(bytes)) {
            out.writeInt(Protocol.MAGIC);
            out.writeInt(legacy ? -9 : -10);
            out.writeLong(Terrain.DEFAULT_SEED);
            out.writeInt(3);
            fixture.models.write(out);
            BrickEdits.write(out,BrickEdits.Frame.snapshot(3,fixture.history),fixture.models);
            out.writeInt(0);
            out.writeInt(0);
            if (!legacy) {
                var journal=fixture.journal(body);
                new BridgeJournal(journal.revision(),168,120,1,journal.bodies(),journal.accounts()).write(out);
            }
        }
        return bytes.toByteArray();
    }

    @Test void restart() throws Exception {
        var tls=SecureTransport.server(root.resolve("tls"));
        var accounts=new AccountStore(null);
        var streams=new MultiplayerServer.Streams() {
            public long bridgeNanos() { return 0; }
        };
        var inputs=List.of(checkpoint(true,true),checkpoint(false,false),checkpoint(false,true));
        long[][] times=new long[3][50];
        for (int trial=-15;trial<50;trial++) for(int j=0;j<3;j++) {
            int index=Math.floorMod(trial+j,3);
            Path file=root.resolve(index+".dat");
            Files.write(file,inputs.get(index));
            long start=System.nanoTime();
            try(var server=new MultiplayerServer("127.0.0.1",0,file,accounts,tls.context(),
                    Terrain.DEFAULT_SEED,GameConfig.sandbox(),ProductionCatalog.cityGame(),3,
                    streams,SessionProfile.BRICKS)) {
                if (trial>=0) times[index][trial]=System.nanoTime()-start;
                var bodies=server.bridgeJournal().bodies();
                if(index==0) assertTrue(bodies.isEmpty());
                else assertEquals(index==2,bodies.get(0).sleeping());
            }
        }
        for(int index=0;index<3;index++) {
            Arrays.sort(times[index]);
            System.out.printf(Locale.ROOT,"%s bytes=%d p50_ms=%.3f p95_ms=%.3f%n",
                    List.of("legacy","moving","sleeping").get(index),inputs.get(index).length,
                    times[index][24]/1e6,times[index][47]/1e6);
        }
    }
}
