package dev.jayms.net;

import dev.jayms.net.BridgeWire.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BridgePresentationTest {
    private final SpanLedger deck = new SpanLedger(1,List.of(
            new Protocol.Edit(14,80,24,Blocks.WOOD),new Protocol.Edit(15,80,24,Blocks.WOOD),
            new Protocol.Edit(16,80,24,Blocks.PLANKS)),10,0);
    private final BridgePresentation view = new BridgePresentation();
    private final Snapshot baseline = new Snapshot(120,deck,0);

    @Test void predictLocalMotionAndCorrectAnInterruptedFall() {
        view.requested(3);
        assertNull(view.display(0));
        view.accept(new Result(120,3,1,"accepted"),0);
        view.accept(baseline,0);
        assertEquals(-.12,view.display(100_000_000).displacement(),1e-6);
        assertEquals(0,view.authoritative().displacement());
        view.accept(new Delta(132,1,-.121f),100_000_000);
        float predicted=view.display(200_000_000).displacement();
        assertTrue(predicted<-.45 && predicted>-.63);
        assertEquals(-.121f,view.authoritative().displacement());
        assertEquals(view.authoritative(),view.display(300_000_000));
        view.accept(new Delta(180,1,-4.2f),500_000_000);
        float corrected=view.display(500_000_000).displacement();
        assertTrue(Math.abs(corrected+4.2)<=.50001);
        assertEquals(view.authoritative(),view.display(700_000_000));
        System.out.printf(java.util.Locale.ROOT,"100ms predicted %.4f, lag correction %.4f, error after 200ms 0%n",
                predicted,corrected+.121f);
    }

    @Test void secondRequestBeforeFirstReplyPreservesPrediction() {
        view.requested(3);
        view.requested(4);
        view.accept(new Result(120,3,1,"accepted"),0);
        view.accept(baseline,0);
        view.accept(new Result(120,4,0,"denied"),0);
        assertEquals(-.12,view.display(100_000_000).displacement(),1e-6);
        assertEquals(baseline,view.authoritative());
    }

    @Test void denialAfterBaselineCannotCancelAnAcceptedLoad() {
        view.requested(3);
        view.accept(new Result(120,3,1,"accepted"),0);
        view.accept(baseline,0);
        view.requested(4);
        view.accept(new Result(121,4,0,"denied"),10_000_000);
        assertEquals(-.12,view.display(100_000_000).displacement(),1e-6);
        assertEquals(baseline,view.authoritative());
    }

    @Test void pendingWindowReleasesOnlyTheMatchingRequest() {
        for (int i=1;i<=BridgeJournal.MAX_RECEIPTS;i++) assertTrue(view.requested(i));
        assertFalse(view.requested(100));
        view.accept(new Result(119,4,0,"denied"),0);
        assertTrue(view.requested(100));
        view.accept(new Result(119,4,0,"duplicate denial"),0);
        assertFalse(view.requested(101));
        view.accept(new Result(120,3,1,"accepted"),0);
        view.accept(baseline,0);
        assertEquals(-.12,view.display(100_000_000).displacement(),1e-6);
        view.clear();
        assertTrue(view.requested(1));
    }

    @Test void remoteMotionUsesTicksAndDiscardsStaleOrUnrelatedPackets() {
        view.requested(3);
        view.accept(new Result(120,3,0,"denied"),0);
        view.accept(baseline,0);
        assertEquals(0,view.display(100_000_000).displacement());
        view.accept(new Delta(126,1,-1),150_000_000);
        assertEquals(-.5,view.display(175_000_000).displacement(),1e-6);
        view.accept(new Delta(125,1,-2),160_000_000);
        view.accept(new Delta(130,7,-8),166_000_000);
        view.accept(new Remove(122,1),170_000_000);
        assertEquals(-1,view.display(200_000_000).displacement());
        assertEquals(126,view.authoritative().tick());
        view.accept(new Remove(134,1),210_000_000);
        view.accept(baseline,230_000_000);
        assertNull(view.display(250_000_000));
        view.accept(new Snapshot(160,deck,-2),260_000_000);
        assertEquals(-2,view.display(260_000_000).displacement());
        view.clear();
        assertNull(view.authoritative());
    }
}
