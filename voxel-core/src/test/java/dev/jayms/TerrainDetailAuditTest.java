package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import org.junit.jupiter.api.Test;

class TerrainDetailAuditTest {
    @Test void winterRidgeMatchesUnroundedMass() {
        var control = Terrain.evolved(748291,8,AlpineSettings.Season.WINTER);
        var detail = Terrain.detailed(748291,8,AlpineSettings.Season.WINTER);
        int covered = 0, recovered = 0;
        for (int z=-608; z<=-353; z++) for (int x=-80; x<=175; x++) {
            var pack = control.fields(x,z).snow();
            double depth = Math.min(control.maxY()-pack.ground(),
                    pack.ice()/.92 + pack.firn()/.60 + pack.snow()/.25);
            if (depth <= 0) continue;
            covered++;
            int units = detail.surfaceUnits(x,z) - 16*(pack.ground()+1);
            assertEquals(0, units%4);
            assertEquals(depth,units/16.,.125);
            if (pack.depth()==0 && units>0) recovered++;
        }
        assertEquals(59584,covered);
        assertEquals(1734,recovered);
    }

    @Test void bothSidesOfNegativeAndPositiveEdgesSurviveReverseGeneration() throws Exception {
        int partial = 0;
        for (int i=0; i<32; i++) {
            var t = Terrain.detailed(748291L+i,8,AlpineSettings.Season.values()[i%4]);
            int x = i%2==0 ? 48 : -48, z = i%3==0 ? -480 : 480;
            int y = Math.floorDiv(t.surfaceHeight(x,z),16)*16;
            long[] hashes = new long[4];
            for (int pass=0; pass<2; pass++) {
                t.clearCaches();
                for (int j=0; j<4; j++) {
                    int corner = pass==0 ? j : 3-j;
                    int dx=(corner&1)==0 ? -16 : 0, dz=corner<2 ? -16 : 0;
                    var pos = new ChunkPos((x+dx)/16,y/16,(z+dz)/16);
                    long hash = 1;
                    try (var c = ChunkGenerator.generate(pos,t)) {
                        for (int edge=0; edge<32; edge++) for (int h=0; h<16; h++) {
                            int u=edge<16 ? edge : dx<0 ? 15 : 0;
                            int v=edge>=16 ? edge-16 : dz<0 ? 15 : 0;
                            var cell = t.cell(x+dx+u,y+h,z+dz+v);
                            assertEquals(cell.type(),c.getBlock(u,h,v));
                            hash = 31*hash + cell.type();
                            if (cell.type()!=Blocks.PARTIAL) continue;
                            partial++;
                            for (int a=0;a<16;a+=4) for (int b=0;b<16;b+=4)
                                for (int k=0;k<16;k+=4) {
                                    int m = c.material(16*u+a,16*h+b,16*v+k);
                                    assertEquals(cell.material(a,b,k),m);
                                    hash = 31*hash + m;
                                }
                        }
                    }
                    if (pass==0) hashes[corner]=hash;
                    else assertEquals(hashes[corner],hash);
                }
            }
        }
        assertTrue(partial>0);
    }
}
