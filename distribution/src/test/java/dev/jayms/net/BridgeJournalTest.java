package dev.jayms.net;

import dev.jayms.BlockRaycaster;
import dev.jayms.net.BridgeJournal.*;
import dev.jayms.net.BridgeWire.*;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.model.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BridgeJournalTest {
    final Terrain terrain=new Terrain(Terrain.DEFAULT_SEED,3);
    final WorldVoxels voxels=new WorldVoxels(terrain);
    final WorldVoxels.History history=new WorldVoxels.History();
    final ModelLibrary models=new ModelLibrary();
    final SpanLedger deck=new SpanLedger(1,List.of(
            new Edit(15,80,24,Blocks.PLANKS),new Edit(16,80,24,Blocks.WOOD),
            new Edit(17,80,24,Blocks.PLANKS)),10,72);
    final Receipt receipt=new Receipt(new Load(7,16,80,24),new Result(12,7,1,"Timber bridge overloaded"));

    BridgeJournalTest() {
        apply(new Edit(14,80,24,Blocks.STONE));
        apply(new Edit(18,80,24,Blocks.STONE));
        for (var e:deck.removals()) {
            apply(e);
            apply(new Edit(e.x(),69,24,Blocks.STONE));
        }
    }

    void apply(Edit e) {
        WorldVoxels.remember(history,e);
        voxels.apply(e);
    }

    BridgeAuthority owner() {
        return new BridgeAuthority(new BlockRaycaster.View() {
            public Terrain terrain() { return terrain; }
            public ModelLibrary models() { return models; }
            public boolean isLoaded(int x,int y,int z) { return true; }
            public int getBlock(int x,int y,int z) { return voxels.type(x,y,z); }
            public SparseVoxelOctree cell(int x,int y,int z) { return voxels.cell(x,y,z); }
        },history,e->false,(batch,settling)->fail("Restore must not publish edits"));
    }

    Body moving() throws IOException {
        var simulation=new BridgeFall(deck);
        return new Body(deck,false,simulation.displacement(),simulation.speed());
    }

    BridgeJournal journal(Body... bodies) {
        return new BridgeJournal(history.revision(),108,120,1,List.of(bodies),Map.of("alice",List.of(receipt)));
    }

    static byte[] bytes(BridgeJournal state) throws IOException {
        var bytes=new ByteArrayOutputStream();
        state.write(new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    BridgeJournal read(byte[] bytes) throws IOException {
        return BridgeJournal.read(new DataInputStream(new ByteArrayInputStream(bytes)),3,history.revision());
    }

    @Test void rejectDamagedAndSemanticallyInvalidRecordsEvenWithRecomputedCRC() throws Exception {
        var body=moving();
        var good=journal(body);
        assertEquals(good,read(bytes(good)));
        var raw=bytes(good);
        raw[raw.length-1]^=1;
        assertThrows(IOException.class,()->read(raw));
        assertThrows(IOException.class,()->read(Arrays.copyOf(raw,raw.length-1)));
        assertThrows(IOException.class,()->read(new byte[]{127,-1,-1,-1}));
        long revision=history.revision();
        for (var invalid : List.of(
                journal(body,body),
                journal(new Body(deck,false,Float.NaN,0)),
                journal(new Body(deck,true,-9,0)),
                new BridgeJournal(revision+1,108,0,1,good.bodies(),good.accounts()),
                new BridgeJournal(revision,108,1_000_000_000L,1,good.bodies(),good.accounts()),
                new BridgeJournal(revision,1,0,1,good.bodies(),good.accounts()),
                new BridgeJournal(revision,108,0,1,good.bodies(),Map.of("alice",List.of(receipt,receipt))),
                new BridgeJournal(revision,108,0,1,good.bodies(),Map.of("alice",List.of(
                        new Receipt(new Load(7,10,80,24),receipt.result()))))))
            assertThrows(IOException.class,()->read(bytes(invalid)));
    }

    @Test void validatePoseAndTerrainBeforeExposingAnyBody() throws Exception {
        var moving=moving();
        var owner=owner();
        owner.restore(read(bytes(journal(moving))));
        assertEquals(journal(moving),owner.journal(List.of(),false));
        assertThrows(IOException.class,()->owner().restore(read(bytes(journal(new Body(deck,false,-1,0))))));
        var sleeping=new Body(deck,true,-10,0);
        assertThrows(IOException.class,()->owner().restore(read(bytes(journal(sleeping)))));
        apply(new Edit(14,80,24,Blocks.AIR));
        assertThrows(IOException.class,()->owner().restore(read(bytes(journal(moving)))));
        apply(new Edit(14,80,24,Blocks.STONE));
        apply(new Edit(15,75,24,Blocks.STONE));
        assertThrows(IOException.class,()->owner().restore(read(bytes(journal(moving)))));
        apply(new Edit(15,75,24,Blocks.AIR));
        apply(new Edit(15,80,24,Blocks.PLANKS));
        assertThrows(IOException.class,()->owner().restore(read(bytes(journal(moving)))));
    }
}
