package dev.jayms.net;

import dev.jayms.net.HandoffTrial.*;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class HandoffTrialTest {
    @TempDir Path dir;
    private final Region west = new Region(-1,0), east = new Region(0,0);
    private final Lease before = new Lease(west, 41, 90), after = new Lease(east, 42, 91);

    private Map<String,String> group(float x, int ticks) {
        var player = new Protocol.Pose(7,x,81,24,0,0);
        var item = new ItemDrop(7,Blocks.STONE,3,x,80,24);
        var deck = new SpanLedger(7,List.of(new Protocol.Edit(-1,80,24,Blocks.WOOD),
                new Protocol.Edit(0,80,24,Blocks.PLANKS),new Protocol.Edit(1,80,24,Blocks.WOOD)),10,ticks);
        var body = new BridgeJournal.Body(deck,false,-ticks/10f,-2);
        return Map.of("player/"+player.id(),player.toString(), "item/"+item.id(),item.toString(),
                "body/"+body.id(),body.toString());
    }

    private final Snapshot initial = new Snapshot(before,group(-.5f,30));
    private final Snapshot moved = new Snapshot(after,group(.5f,31));
    private final Transfer request = new Transfer(99,before,east,91,moved.payloads());

    @Test void negativeColumnsAndMonotoneCutover() throws Exception {
        assertEquals(west, Region.at(-.1,0));
        assertEquals(west, Region.at(-128,127.9));
        assertEquals(new Region(-2,-1), Region.at(-128.1,-128));
        var trial = new HandoffTrial(initial);
        var old = trial.neighbor(east);
        assertThrows(UnsupportedOperationException.class,old.payloads()::clear);
        assertThrows(IllegalArgumentException.class, () ->
                trial.transfer(new Transfer(98,before,east,90,moved.payloads()), stage -> {}));
        assertThrows(IllegalArgumentException.class, () ->
                trial.transfer(new Transfer(98,before,east,91,Map.of()), stage -> {}));
        assertEquals(after,trial.transfer(request, stage -> {
            if (stage != Stage.ACK)
                for (var token : List.of(before,after))
                    assertFalse(trial.apply(token,token.tick(),"item/7",value -> fail()));
        }));
        assertEquals(initial,old);
        assertEquals(moved,trial.neighbor(west));
        assertThrows(IllegalArgumentException.class, () ->
                trial.transfer(new Transfer(100,before,east,92,moved.payloads()), stage -> {}));
        var back = trial.transfer(new Transfer(100,after,west,92,initial.payloads()), stage -> {});
        assertEquals(new Lease(west,43,92),back);
        assertFalse(trial.apply(before,92,"player/7",value -> fail()));
        assertEquals(after,trial.transfer(request, stage -> fail()));
        assertEquals(back,trial.current().lease());
    }

    private void verify(HandoffTrial trial, Snapshot expected) {
        assertEquals(expected,trial.current());
        assertEquals(expected,trial.neighbor(expected == initial ? east : west));
        var lease = expected.lease();
        for (var entry : expected.payloads().entrySet()) {
            var effects = new ArrayList<String>();
            String key = entry.getKey();
            for (var region : List.of(west,east)) {
                var token = new Lease(region,lease.epoch(),lease.tick());
                assertEquals(region.equals(lease.owner()),trial.apply(token,lease.tick(),key,effects::add));
            }
            assertFalse(trial.apply(lease,lease.tick()-1,key,effects::add));
            assertFalse(trial.apply(lease,lease.tick()+1,key,effects::add));
            assertFalse(trial.apply(new Lease(lease.owner(),lease.epoch()-1,lease.tick()),
                    lease.tick(),key,effects::add));
            assertEquals(List.of(entry.getValue()),effects);
        }
    }

    // Escape DurableStore's deferred-publication handler exactly at the injected point.
    private static final class Crash extends Error {}

    @Test void recoverEveryTransitionAndRedoBoundary() throws IOException {
        for (var stage : Stage.values())
            interrupt(stage,stage != Stage.FROZEN && stage != Stage.STAGED);
        for (var phase : DurableStore.Phase.values())
            if (phase != DurableStore.Phase.HISTORY)
                interrupt(phase,phase != DurableStore.Phase.PREPARED);
    }

    private void interrupt(Enum<?> failure, boolean committed) throws IOException {
        Path file = dir.resolve(failure.name());
        var streams = new MultiplayerServer.Streams() {
            boolean armed;
            public void phase(DurableStore.Phase phase) {
                if (armed && phase == failure) throw new Crash();
            }
        };
        var trial = HandoffTrial.create(file,streams,initial);
        verify(trial,initial);
        streams.armed = true;
        assertThrows(Crash.class, () -> trial.transfer(request, stage -> {
            if (stage == failure) throw new Crash();
        }),failure.name());
        streams.armed = false;
        for (int i=0; i<2; i++) {
            var recovered = HandoffTrial.reopen(file,streams);
            verify(recovered,committed ? moved : initial);
            if (committed) {
                assertEquals(after,recovered.transfer(request, stage -> fail("Re-applied receipt")));
                var conflict = new Transfer(99,before,east,91,initial.payloads());
                assertThrows(IllegalArgumentException.class, () -> recovered.transfer(conflict, stage -> fail()));
            }
        }
        var resumed = HandoffTrial.reopen(file,streams);
        assertEquals(after,resumed.transfer(request, stage -> {}));
        verify(HandoffTrial.reopen(file,streams),moved);
    }
}
