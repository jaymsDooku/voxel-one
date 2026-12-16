package dev.jayms.net;

import dev.jayms.net.Protocol.Pose;
import dev.jayms.net.MovementWire.*;
import static dev.jayms.net.MovementWire.Reason.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class MovementAuthorityTest {
    private long id, now = 1;
    private Pose position = at(0,0);
    private MovementAuthority server = new MovementAuthority(1,now,(x,y,z,u,v,w) -> y < 0);

    private static Pose at(float x,float y) { return new Pose(1,x,y,0,0,0); }

    private Reason send(int millis, Pose target) {
        now += millis * 1_000_000L;
        var result = server.validate(new Header(1,++id,id,0,null),position,target,true,0,now);
        if (result == ACCEPT) position = target;
        return result;
    }

    @Test void idleCreditIsBoundedAndBurstConsumesItOnce() {
        assertEquals(SPEED,send(60000,at(5,0)));
        assertEquals(ACCEPT,send(0,at(4,0)));
        for (int i=0;i<40;i++) assertEquals(SPEED,send(0,at(4.01f,0)));
        assertEquals(ACCEPT,send(250,at(6,0)));
        assertEquals(SPEED,send(250,new Pose(1,9,3,0,0,0,0,0,true)));
        assertEquals(ACCEPT,send(0,new Pose(1,6,3,0,0,0,0,0,true)));
    }

    @Test void noTunnellingOrStepWithoutHeadroom() {
        server = new MovementAuthority(1,now,(x,y,z,u,v,w) -> y<0 || u>1 && x<1.001 && y<3);
        assertEquals(BLOCKED,send(500,at(3,0)));
        for (boolean ceiling : new boolean[]{true,false}) {
            server = new MovementAuthority(1,now,(x,y,z,u,v,w) ->
                    y<0 || u>1 && y<.5 || ceiling && x<.3 && v>2.2);
            assertEquals(ceiling ? BLOCKED : ACCEPT,send(250,at(1.5f,.5f)));
        }
    }

    @Test void walkOffOneBlockLedgeWithoutCrossingWallOrCeiling() {
        position = at(1.2f,0);
        MovementAuthority.Solid cliff = (x,y,z,u,v,w) -> x<1 && y<0 || y< -1;
        for (float obstruction : new float[]{.1f,1.79f}) {
            server = new MovementAuthority(1,now,(x,y,z,u,v,w) ->
                    cliff.intersects(x,y,z,u,v,w) || u>1.6f && x<1.7f && v>obstruction);
            assertEquals(BLOCKED,send(100,at(1.7f,-.1f)));
        }
        server = new MovementAuthority(1,now,cliff);
        for (int i=1;i<=7;i++) {
            float time=.05f*i;
            assertEquals(ACCEPT,send(50,at(1.2f+5*time,Math.max(-1,-12*time*time))));
        }
        assertEquals(-1,position.y());
    }

    @Test void mobileTerminalFallAndVelocityResetAfterCorrection() {
        for (boolean correct : new boolean[]{false,true}) {
            position = at(0,80);
            server = new MovementAuthority(1,now,(x,y,z,u,v,w) -> y<0);
            float speed=0;
            for(int i=1;i<=24 && position.y()>0;i++) {
                if (correct && i==11) {
                    assertEquals(SPEED,send(250,at(100,position.y())));
                    assertEquals(AIR,send(1000,position));
                    assertEquals(AIR,send(250,position));
                    speed=0;
                }
                // World.swift integrates gravity 20 and caps descent at 20. Ten
                // simulated frames per gateway update give the 4 Hz sample stream.
                float y=position.y();
                for(int frame=0;frame<10;frame++) {
                    speed=Math.min(20,speed+20*.025f);
                    y=Math.max(0,y-speed*.025f);
                }
                assertEquals(ACCEPT,send(250,at(0,y)),"sample "+i);
            }
            assertEquals(0,position.y());
        }
    }

    @Test void jumpCannotRestartOrHover() {
        assertEquals(ACCEPT,send(100,at(0,.68f)));
        assertEquals(ACCEPT,send(200,at(0,1.32f)));
        assertEquals(AIR,send(100,at(0,1.6f)));
        assertEquals(ACCEPT,send(0,at(0,1.28f)));
        assertEquals(AIR,send(50,at(0,1.32f)));
        assertEquals(AIR,send(900,at(0,1.28f)));
        assertEquals(ACCEPT,send(100,at(0,0)));
    }

    @Test void evictedSamplesAndImpossibleFallsStayRejected() {
        for(int i=0;i<65;i++) assertEquals(ACCEPT,send(10,position));
        assertEquals(SAMPLE,server.validate(new Header(1,66,1,0,null),position,position,false,0,now));
        position = new Pose(1,0,20,0,0,0,0,0,true);
        server = new MovementAuthority(1,now,(x,y,z,u,v,w) -> y < 0);
        assertEquals(AIR,send(500,at(0,5)));
        assertEquals(ACCEPT,send(0,at(0,17)));
    }

    @Test void historyChecksPoseAgeGenerationAndHorse() {
        var old = at(1,0);
        assertEquals(ACCEPT,send(200,old));
        assertEquals(ACCEPT,send(250,at(3,0)));
        var action = new Header(1,3,1,0,null);
        assertEquals(ACCEPT,server.validate(action,position,old,false,0,now));
        assertEquals(STALE,server.validate(action,position,old,false,0,now));
        assertEquals(SAMPLE,server.validate(new Header(1,4,1,0,null),position,position,false,0,now));
        assertEquals(STALE,server.validate(new Header(2,99,1,0,null),position,old,false,0,now));
        assertEquals(MOUNT,server.validate(new Header(1,5,5,9,null),position,old,true,0,now));
        assertEquals(SAMPLE,server.validate(new Header(1,6,1,0,null),position,old,false,0,now+2_000_000_001L));
    }
}
