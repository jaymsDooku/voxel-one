package dev.jayms.net;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MixedReceiptTest {
    @Test void delayedPickupKeepsOriginalScheduleWithoutReplayingBreak(){
        long due=100_000_000L;
        var r=new MixedReceipt(due,2);
        assertFalse(r.ready(due-1));
        r.dispatch(due+20_000_000L);
        r.accepted=due+110_000_000L;
        // An accepted break and a snapshot without its later inventory update.
        assertFalse(r.observe(due+933_838_526L,Blocks.AIR,0,false));
        assertFalse(r.ready(due+1_100_000_000L));
        assertThrows(AssertionError.class,()->r.dispatch(due+1_100_000_000L));
        assertFalse(r.observe(due+1_125_000_000L,Blocks.AIR,1,false));
        assertTrue(r.observe(due+1_150_000_000L,Blocks.AIR,1,true));
        assertEquals(due+1_000_000_000L,r.due());
        assertTrue(r.ready(due+1_150_000_000L));
        assertEquals(Blocks.STONE,r.type());
        r.dispatch(due+1_160_000_000L);
        assertEquals(160_000_000L,r.sent-r.due());
        r.accepted=due+1_220_000_000L;
        assertTrue(r.observe(r.accepted,Blocks.STONE,0,true));
        assertTrue(r.done());
        assertFalse(r.ready(Long.MAX_VALUE));
    }

    @Test void lostReceiptWrongInventoryAndDivergenceCannotPass(){
        var r=new MixedReceipt(1,1);
        r.dispatch(1);
        assertThrows(AssertionError.class,()->r.observe(2,Blocks.AIR,1,true));
        r.accepted=3;
        assertFalse(r.observe(4,Blocks.STONE,1,true));
        assertFalse(r.observe(5,Blocks.AIR,0,true));
        assertThrows(AssertionError.class,()->r.observe(6,Blocks.AIR,2,true));
        assertThrows(AssertionError.class,()->r.observe(MixedReceipt.DEADLINE+2,Blocks.AIR,0,true));
        assertFalse(r.done());
    }
}
