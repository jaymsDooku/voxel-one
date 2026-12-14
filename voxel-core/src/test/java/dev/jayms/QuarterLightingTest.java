package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.*;
import dev.jayms.net.model.SparseVoxelOctree;
import dev.jayms.render.LightVolume;
import org.junit.jupiter.api.Test;

class QuarterLightingTest {
    @Test void fineOpeningAboveQuarterWallAndCap() {
        var shape = new SparseVoxelOctree(16);
        shape.fill(0,0,0,16,4,16,WorldVoxels.encode(Blocks.SNOW));
        shape.fill(4,4,0,8,16,16,WorldVoxels.encode(Blocks.ICE));
        var volume = LightVolume.bake(0,0,0,1,1,1,1,new LightVolume.Sampler() {
            public int value(int x,int y,int z) { return -1; }
            public SparseVoxelOctree detail(int x,int y,int z) { return shape; }
            public float skyVisibility(float x,float y,float z) {
                // A single 1/32 opening at a footprint corner, missed by centre sampling.
                return x < 1f/32 && z < 1f/32 ? 1 : 0;
            }
        },true);
        assertEquals(1f,volume.sampleLighting(.1f,.75f,.1f)[3]);
        assertEquals(0f,volume.sampleLighting(.1f,.24f,.1f)[3]);
        assertEquals(0f,volume.sampleLighting(.4f,.75f,.1f)[3]);
        assertEquals(0f,volume.sampleLighting(.8f,.75f,.1f)[3]);
    }
}
