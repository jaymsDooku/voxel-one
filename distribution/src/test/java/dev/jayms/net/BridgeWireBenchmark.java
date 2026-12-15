package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.BridgeWire.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Optional codec comparison for an observer who stays in range for the entire descent. */
class BridgeWireBenchmark {
    @Test void compare() throws Exception {
        var cells = new ArrayList<Protocol.Edit>();
        for (int x=14;x<=18;x++) cells.add(new Protocol.Edit(x,80,24,x==16 ? Blocks.WOOD : Blocks.PLANKS));
        var deck = new SpanLedger(1,cells,10,0);
        var simulation = new BridgeFall(deck);
        var full = new ArrayList<Message>();
        var delta = new ArrayList<Message>();
        full.add(new Snapshot(0,deck,0));
        delta.add(full.get(0));
        while (!simulation.advance(.1f)) {
            int tick = simulation.ticks();
            assertTrue(tick<SpanLedger.MAX_TICKS);
            full.add(new Snapshot(tick,deck,simulation.displacement()));
            delta.add(new Delta(tick,1,simulation.displacement()));
        }
        full.add(new Remove(simulation.ticks(),1));
        delta.add(full.get(full.size()-1));
        long[][] times = new long[2][1000];
        int[] size = new int[2];
        for (int i=-500; i<1000; i++) for (int j=0; j<2; j++) {
            int layout=(i+j)&1;
            var trial = layout==0 ? full : delta;
            long start=System.nanoTime();
            int total=0;
            for (var message : trial) {
                byte[] bytes=message.frame().bytes();
                total+=bytes.length;
                var in=new DataInputStream(new ByteArrayInputStream(bytes));
                var decoded = BridgeWire.read(in.readUnsignedByte(),in,3);
                if (decoded.tick()!=message.tick()) fail();
            }
            if (i>=0) times[layout][i]=System.nanoTime()-start;
            size[layout]=total;
        }
        for (int layout=0;layout<2;layout++) {
            Arrays.sort(times[layout]);
            System.out.printf(Locale.ROOT,"%s frames=%d bytes=%d p50_us=%.2f p95_us=%.2f%n",
                    layout==0?"snapshots":"deltas",full.size(),size[layout],
                    times[layout][499]/1e3,times[layout][949]/1e3);
        }
        assertTrue(size[1]<size[0]);
    }
}
