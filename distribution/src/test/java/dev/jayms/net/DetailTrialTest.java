package dev.jayms.net;

import java.util.*;
import java.io.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DetailTrialTest {
    @Test void priorityAndCadence() {
        var poses=new HashMap<Integer,Protocol.Pose>();
        var observer=new Protocol.Pose(128,0,0,0,0,0);
        for (int i=1;i<=127;i++) poses.put(i,new Protocol.Pose(i,20,0,0,0,0));
        var view=DetailBudget.rank(observer,poses.keySet(),poses::get);
        assertEquals(64,view.size());
        for (int i=1;i<=64;i++) {
            assertEquals(i>24,view.get(i));
            int count=0;
            for (int tick=0;tick<20;tick++) if (DetailBudget.due(view.get(i),i,tick)) count++;
            assertEquals(i>24?5:20,count);
        }
        for (int i=90;i<=127;i++) poses.put(i,new Protocol.Pose(i,0,16,0,0,0));
        view=DetailBudget.rank(observer,poses.keySet(),poses::get);
        assertEquals(78,view.size());
        for (int i=90;i<=127;i++) assertFalse(view.get(i));
        assertFalse(view.containsKey(41));
        assertTrue(view.get(40));
    }

    @Test void interpolationSwitchNeverRewinds() {
        var avatar=new RemotePlayer("test",true);
        float last=-1;
        for (int ms=0;ms<=1600;ms+=10) {
            if (ms%200==0 || ms>1200 && ms%50==0)
                avatar.accept(new Protocol.Pose(1,ms,0,0,0,0),ms*1_000_000L);
            var x=avatar.sample(ms*1_000_000L).x();
            assertTrue(x>=last);
            if (ms==1000) assertEquals(760,x,.001);
            if (ms==1600) assertEquals(1515,x,.001);
            last=x;
        }
    }

    @Test void capabilities() throws Exception {
        var bytes=new ByteArrayOutputStream();
        SessionProfile.DETAIL.writeCapabilities(new DataOutputStream(bytes));
        var data=bytes.toByteArray();
        assertEquals(128,SessionProfile.readCapacity(new DataInputStream(new ByteArrayInputStream(data)),33));
        for (int i:new int[]{3,7}) {
            data[i]^=1;
            assertThrows(IOException.class,()->SessionProfile.readCapacity(new DataInputStream(new ByteArrayInputStream(data)),33));
            data[i]^=1;
        }
        assertThrows(IllegalArgumentException.class,()->SessionProfile.parse("128"));
    }
}
