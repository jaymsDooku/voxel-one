package dev.jayms.net.mobile;

import dev.jayms.net.*;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static java.nio.charset.StandardCharsets.UTF_8;

class MixedResponseTest {
    @Test void exactProfileAndCapabilities()throws Exception{
        for(var profile:List.of(SessionProfile.MIXED128,SessionProfile.MIXED256)){
            var buffer=new ByteArrayOutputStream();
            profile.writeCapabilities(new DataOutputStream(buffer));
            byte[] wire=buffer.toByteArray();
            assertEquals(profile.capacity,SessionProfile.readCapacity(input(wire),profile.version));
            for(int i=0;i<wire.length;i++){
                wire[i]^=1;
                assertThrows(IOException.class,()->SessionProfile.readCapacity(input(wire),profile.version));
                wire[i]^=1;
            }
        }
        assertThrows(IOException.class,()->SessionProfile.readCapacity(input(new byte[8]),0x425206));
        assertThrows(IllegalArgumentException.class,()->SessionProfile.parse("256"));
    }
    static DataInputStream input(byte[] b){return new DataInputStream(new ByteArrayInputStream(b));}

    @Test void byteBudgetIncludesEscapesDenseListsAndLoginEnvelope(){
        var state=Map.of("cells",Collections.nCopies(49_005,List.of(-999999,95,1000000,189,16777215)),
                "notice","ä🎲\t\n\"\\\0","city",Map.of("roads",Collections.nCopies(10000,List.of(1,2,3,4))));
        var login=Map.of("token","x".repeat(43),"state",state);
        var bytes=MobileResponse.encode(login,MobileResponse.MAX);
        assertArrayEquals(Json.write(login).getBytes(UTF_8),bytes);
        assertThrows(MobileResponse.Oversize.class,()->MobileResponse.encode(login,bytes.length-1));
        assertThrows(MobileResponse.Oversize.class,()->MobileResponse.encode(Collections.nCopies(8,login),MobileResponse.MAX));
        assertTrue(Json.response(new String(bytes,UTF_8)).containsKey("state"));
        assertThrows(IllegalArgumentException.class,()->Json.object(new String(bytes,UTF_8)));
        assertThrows(IllegalArgumentException.class,()->Json.object(Json.write(Map.of("x",Collections.nCopies(129,1)))));
    }

    @Test void negativeBoundsAndChunkIntersections(){
        var terrain=new Terrain(42);
        var bounds=MobileSnapshot.bounds(terrain,new Protocol.Pose(1,-.1f,10,-.1f,0,0),16);
        assertEquals(49_005,bounds.visits());
        assertTrue(bounds.contains(-17,2,-17));
        assertTrue(bounds.intersects(dev.jayms.ChunkPos.fromBlock(-17,2,-17)));
        assertFalse(bounds.intersects(dev.jayms.ChunkPos.fromBlock(16,2,16)));
        assertFalse(bounds.contains(-17,47,-17));
    }
}
