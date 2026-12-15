package dev.jayms;

import dev.jayms.net.*;
import dev.jayms.render.WorldSkyVisibility;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorldSkyVisibilityTest {
    @org.junit.jupiter.api.Test void boundedRowPresenceMatchesExactLookup()throws Exception {
        try(var world=new World(42)){
            for(int x:new int[]{-40,0,40})for(int z:new int[]{-3,-1,0,3})world.addChunk(new ChunkPos(x,4,z),new Chunk());
            var sky=dev.jayms.render.WorldSkyVisibility.build(world);
            for(int x:new int[]{-640,-639,0,1,640,641,1000})for(int z:new int[]{-50,-16,0,20,Integer.MAX_VALUE-32})for(int count:new int[]{0,1,16,49,64}){
                long expected=0;for(int i=0;i<count;i++){long position=(long)z+i;if(position<=Integer.MAX_VALUE&&sky.sampleKnown(x,80,(int)position,-1)>=0)expected|=1L<<i;}
                org.junit.jupiter.api.Assertions.assertEquals(expected,sky.knownColumnMask(x,z,count));
            }
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,()->sky.knownColumnMask(0,0,65));
        }
    }

    @Test void visibleColumnsBeyondGiAndAtAltitudeHaveSkyButRoofsStayClosed()throws Exception{
        try(var world=new World()){
            for(int cx:new int[]{-5,0,4})for(int cy:new int[]{1,8}){
                var chunk=new Chunk();for(int x=0;x<16;x++)for(int z=0;z<16;z++)chunk.setBlock(x,8,z,Blocks.STONE);
                world.addChunk(new ChunkPos(cx,cy,0),chunk);
            }
            var sky=WorldSkyVisibility.build(world);
            for(float x:new float[]{-72.5f,8.5f,72.5f}){
                assertEquals(1,sky.sample(x,137.001f,8.5f));
                assertEquals(0,sky.sample(x,136.5f,8.5f));
                assertEquals(0,sky.sample(x,25.001f,8.5f),"High roof blocks lower receiver even outside GI");
            }
            assertEquals(0,sky.sample(999,150,999),"Unknown columns conservative");
        }
    }
    @Test void fineOpaqueFootprintsAndGlassRemainExactBeyondGi()throws Exception{
        try(var world=new World()){
            world.addChunk(new ChunkPos(4,8,0),new Chunk());
            // One 1/16 leaf over the test ray; adjacent micro-rays remain clear.
            world.apply(new Protocol.Edit(72,140,8,Blocks.STONE,4,0,8,0));
            world.apply(new Protocol.Edit(73,140,8,Blocks.GLASS));
            var sky=WorldSkyVisibility.build(world);
            assertEquals(0,sky.sample(72.01f,139,8.01f));assertEquals(1,sky.sample(72.2f,139,8.2f));
            assertEquals(.7f,sky.sample(73.5f,139,8.5f),.00001);
            assertEquals(1,sky.sample(72.01f,141,8.01f));
        }
    }
    @Test void modelCellsRepeatAndTinyRoofsBlockTheirExactFootprint()throws Exception{
        try(var world=new World()){
            var geometry=new dev.jayms.net.model.SparseVoxelOctree(32);geometry.fill(0,16,0,32,17,32,0xff8899aa);
            var model=world.models().register(new dev.jayms.net.model.ModelDefinition("Sky test roof",geometry),"synthetic");
            var chunk=new Chunk();for(int x=4;x<6;x++)for(int y=4;y<6;y++)for(int z=4;z<6;z++)chunk.setBlock(x,y,z,model.id());
            world.addChunk(new ChunkPos(4,8,0),chunk);var sky=WorldSkyVisibility.build(world);
            assertEquals(0,sky.sample(68.5f,131,4.5f));assertEquals(0,sky.sample(69.5f,131,5.5f));assertEquals(1,sky.sample(69.5f,134,5.5f));
        }
    }
    @Test void roofAboveLocalVolumeOccludesItsTopSkySeed()throws Exception{
        try(var world=new World()){
            var chunk=new Chunk();for(int x=0;x<16;x++)for(int z=0;z<16;z++)chunk.setBlock(x,10,z,Blocks.STONE);world.addChunk(new ChunkPos(4,8,0),chunk);
            var sky=WorldSkyVisibility.build(world);
            var volume=dev.jayms.render.LightVolume.bake(68,80,4,9,16,9,1,new dev.jayms.render.LightVolume.Sampler(){
                public int value(int x,int y,int z){return x==68||x==76||z==4||z==12||y==80?WorldVoxels.encode(Blocks.STONE):0;}
                public float skyVisibility(float x,float y,float z){return sky.sample(x,y,z);}
            },true);
            assertEquals(0,volume.sampleLighting(72.5f,85,8.5f)[3]);
        }
    }
    @Test void complexColumnOverflowCannotOpenRoofsOrDarkenSkyAboveThem()throws Exception{
        try(var world=new World()){
            world.addChunk(new ChunkPos(4,0,0),new Chunk());
            for(int i=0;i<130;i++)world.apply(new Protocol.Edit(72,1000+i*2,8,Blocks.STONE));
            var sky=WorldSkyVisibility.build(world);assertEquals(0,sky.sample(72.5f,990,8.5f));assertEquals(1,sky.sample(72.5f,1300,8.5f));
        }
    }
    @Test void coverageRevisionTracksWholeAndFineEditsButNotMeshInvalidation(){
        var chunk=new Chunk();long initial=chunk.geometryVersion();chunk.markDirty();assertEquals(initial,chunk.geometryVersion());
        chunk.setBlock(1,2,3,Blocks.STONE);assertEquals(initial+1,chunk.geometryVersion());
        chunk.apply(new Protocol.Edit(1,2,3,Blocks.GLASS,4,0,0,0));assertEquals(initial+2,chunk.geometryVersion());
    }
    @Test void unloadedEditedRoofsStillBlockLoadedReceivers()throws Exception{
        try(var world=new World()){
            world.addChunk(new ChunkPos(4,8,0),new Chunk());world.apply(new Protocol.Edit(72,180,8,Blocks.STONE));
            assertEquals(0,WorldSkyVisibility.build(world).sample(72.5f,140,8.5f));
        }
    }
    @Test void modelRoofGapsSurviveUnloadAndReload()throws Exception{
        try(var world=new World()){
            var geometry=new dev.jayms.net.model.SparseVoxelOctree(32);
            geometry.fill(0,16,0,16,17,16,0xff8899aa);
            int type=world.models().register(new dev.jayms.net.model.ModelDefinition("Quarter roof",geometry),"synthetic").id();
            var position=new ChunkPos(4,11,2);world.addChunk(position,new Chunk());
            world.apply(new Protocol.Edit(70,180,45,type));
            for(int state=0;state<3;state++){
                if(state==1){world.unloadChunk(position);}
                if(state==2)world.addChunk(position,new Chunk());
                assertEquals(state!=1,world.isLoaded(70,180,45));
                var sky=WorldSkyVisibility.build(world);
                assertEquals(1,sky.sample(70.8f,170,45.8f),"Model gap state="+state);
                assertEquals(0,sky.sample(70.2f,170,45.2f),"Opaque model footprint state="+state);
                assertEquals(1,sky.sample(70.2f,181,45.2f),"Above roof state="+state);
            }
        }
    }

    @Test void buriedOpaqueTerrainDoesNotDelayVisibleSky()throws Exception{
        try(var world=new World()){
            for(int y=-32;y<80;y++)world.apply(new Protocol.Edit(-1,y,-1,y%2==0?Blocks.STONE:Blocks.DIRT));
            world.apply(new Protocol.Edit(-1,100,-1,Blocks.GLASS));
            world.apply(new Protocol.Edit(-1,102,-1,Blocks.GLASS));
            world.apply(new Protocol.Edit(-1,104,-1,Blocks.STONE,4,0,0,0));
            var sky=WorldSkyVisibility.build(world);
            assertEquals(1,sky.columns);assertEquals(4+4*7,sky.indexSpan==0?sky.data.length:sky.indexOffset,"One opaque ceiling, two transparent layers and one exact fractional overhang");
            for(float x:new float[]{-.99f,-.8f,-.01f})for(float z:new float[]{-.99f,-.8f,-.01f}){
                assertEquals(0,sky.sample(x,79,z));
                boolean tiny=x<-.9375f&&z<-.9375f;
                assertEquals(tiny?0:.49f,sky.sample(x,80,z),.00001);
                assertEquals(tiny?0:.7f,sky.sample(x,101,z),.00001);
                assertEquals(tiny?0:1,sky.sample(x,103,z));
                assertEquals(x<-.9375f&&z<-.9375f?0:1,sky.sample(x,104,z));
                assertEquals(1,sky.sample(x,104.0625f,z));
            }
        }
    }

    @Test void denseDirectoryBoundsSurviveMergeAndFallback() throws Exception {
        try (var world = new World()) {
            // Row zero establishes the Z origin. Rows 1..4 exercise both limits.
            int firstZ = -200;
            for (int x = 0; x < 5; x++) {
                int z = firstZ + new int[]{0,-128,127,-129,128}[x];
                world.apply(new Protocol.Edit(x,10,z,Blocks.STONE));
            }
            for (int z = firstZ; z < firstZ + 255; z++)
                world.apply(new Protocol.Edit(5,10,z,Blocks.GLASS));
            var sky = WorldSkyVisibility.build(world);
            assertEquals(firstZ, sky.indexZOrigin);
            boolean packed = Boolean.parseBoolean(System.getProperty("voxel.packedSkyRows", "true"));
            int p = sky.indexOffset;
            assertEquals(packed ? 0x80010100 : 1, sky.data[p+5]);
            assertEquals(packed ? 0x800201ff : 2, sky.data[p+8]);
            assertEquals(3, sky.data[p+11]);
            assertEquals(4, sky.data[p+14]);
            assertEquals(packed ? 0x8005ff80 : 5, sky.data[p+17]);
            assertEquals(-1L, sky.knownColumnMask(5,firstZ,64));
            assertArrayEquals(sky.data, WorldSkyVisibility.merge(java.util.List.of(sky)).data);
        }
    }

    @Test void oversizedRowsAndHeaderIndicesRetainFullOffsets() throws Exception {
        try (var world = new World()) {
            for (int x = 0; x < 8; x++) for (int z = 0; z < 16; z++)
                world.addChunk(new ChunkPos(x,0,z),new Chunk());
            world.addChunk(new ChunkPos(8,0,0),new Chunk());
            var sky = WorldSkyVisibility.build(world);
            assertEquals(256, sky.data[sky.indexOffset+1]);
            assertEquals(256, sky.data[sky.indexOffset+5]);
            assertEquals(32768, sky.data[sky.indexOffset+128*3+2]);
            assertEquals(1, sky.sample(128.5f,40,.5f));
        }
    }

    @Test void boundedRowDirectoryKeepsSparseAndNegativeColumnsExact()throws Exception{
        try(var world=new World()){
            for(int[] p:new int[][]{{-2,-3},{-2,-2},{-1,-3},{-1,-1},{1,4}})world.apply(new Protocol.Edit(p[0],10,p[1],Blocks.GLASS));
            var sky=WorldSkyVisibility.build(world);assertEquals(-2,sky.indexOrigin);assertEquals(4,sky.indexSpan);
            assertEquals(2,sky.data[sky.indexOffset+1]);assertEquals(-1,sky.data[sky.indexOffset+4]);
            assertEquals(0,sky.data[sky.indexOffset+7]);assertEquals(1,sky.data[sky.indexOffset+10]);
            int bytes=sky.data.length;
            for(int i=0;i<10;i++){
                sky=WorldSkyVisibility.merge(java.util.List.of(sky));assertEquals(bytes,sky.data.length,"Directory tails must not accumulate on repeated merge");
                assertEquals(.7f,sky.sample(-1.5f,9,-2.5f),.00001);assertEquals(.7f,sky.sample(-.5f,9,-.5f),.00001);
                assertEquals(-1,sky.sampleKnown(-.5f,9,-1.5f,-1));assertEquals(-1,sky.sampleKnown(.5f,9,4.5f,-1));
            }
            world.apply(new Protocol.Edit(1000,10,0,Blocks.STONE));sky=WorldSkyVisibility.build(world);
            assertEquals(0,sky.indexSpan,"Widely separated edits keep binary lookup and bounded storage");
            assertEquals(0,sky.sample(1000.5f,9,.5f));assertEquals(1,sky.sample(1000.5f,11,.5f));
        }
    }

    @Test
    void indexedMasksClipAtBothEndsOfAFullWord() throws Exception {
        try (var world = new World(42)) {
            for (int z = -2; z < 2; z++) world.addChunk(new ChunkPos(0, 4, z), new Chunk());
            var sky = WorldSkyVisibility.build(world);
            assertTrue(sky.indexSpan > 0);
            assertEquals(-1L, sky.knownColumnMask(0, -32, 64));
            assertEquals(Long.MIN_VALUE, sky.knownColumnMask(0, -95, 64));
            assertEquals(1L, sky.knownColumnMask(0, 31, 64));
            assertEquals(0L, sky.knownColumnMask(0, Integer.MAX_VALUE, 64));
            world.unloadChunk(new ChunkPos(0, 4, -1));
            sky = WorldSkyVisibility.build(world);
            assertEquals(0xffff_ffff_0000_ffffL, sky.knownColumnMask(0, -32, 64));
            assertEquals(-1f, sky.sampleKnown(0, 70, -1, -1));
            assertEquals(1f, sky.sampleKnown(0, 70, 0, -1));
        }
    }
    @Test
    void thinRoofCompactsWithoutBridgingGapsOnEitherAxis() throws Exception {
        try (var world = new World()) {
            var roof = new dev.jayms.net.model.SparseVoxelOctree(32);
            for (int x : new int[] {0, 17}) {
                for (int z : new int[] {0, 17}) {
                    roof.fill(x, 16, z, x + 15, 17, z + 15, 0xff8899aa);
                }
            }
            var model = world.models().register(
                    new dev.jayms.net.model.ModelDefinition("Four roof panels", roof), "synthetic");
            var chunk = new Chunk();
            chunk.setBlock(4, 4, 4, model.id());
            world.addChunk(new ChunkPos(0, 8, 0), chunk);
            var sky = WorldSkyVisibility.build(world);
            // Packed headers contain x, z, segment offset and segment count.
            int header = 0;
            while (header < sky.columns * 4
                    && (sky.data[header] != 4 || sky.data[header + 1] != 4)) header += 4;
            assertTrue(header < sky.columns * 4, "Missing roof column");
            assertEquals(4, sky.data[header + 3], "Each panel should compact to one rectangle");
            for (float x : new float[] {4.25f, 4.5f, 4.75f}) {
                for (float z : new float[] {4.25f, 4.5f, 4.75f}) {
                    float expected = x == 4.5f || z == 4.5f ? 1f : 0f;
                    assertEquals(expected, sky.sample(x, 131, z));
                }
            }
            assertEquals(1f, sky.sample(4.25f, 133, 4.25f));
        }
    }
    @Test
    void mergedPayloadMatchesDirectPackingWithInterleavedAndOverflowColumns() throws Exception {
        try (var left = new World(42); var right = new World(42); var both = new World(42)) {
            for (int i = 0; i <= WorldSkyVisibility.MAX_COLUMN_SEGMENTS; i++) {
                var glass = new Protocol.Edit(-2, 200 + 2 * i, -3, Blocks.GLASS);
                left.apply(glass);
                both.apply(glass);
            }
            var stone = new Protocol.Edit(3, 140, 0, Blocks.STONE);
            left.apply(stone);
            both.apply(stone);
            var glass = new Protocol.Edit(0, 130, 1, Blocks.GLASS);
            right.apply(glass);
            both.apply(glass);

            var first = WorldSkyVisibility.build(left);
            var second = WorldSkyVisibility.build(right);
            assertEquals(-1, first.data[3], "First column uses the overflow height");
            var empty = WorldSkyVisibility.merge(java.util.List.of());
            var merged = WorldSkyVisibility.merge(java.util.List.of(second, empty, first));
            var direct = WorldSkyVisibility.build(both);
            assertEquals(direct.columns, merged.columns);
            assertArrayEquals(direct.data, merged.data);
        }
    }
}
