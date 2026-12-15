package dev.jayms;

import dev.jayms.net.model.*;
import dev.jayms.physics.VoxelQueries;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CosmeticFacadeTest {
    @Test void exactFingerprintOnlyWithOccupancyAndBudgetGuards() throws Exception {
        var base=ModelGenerators.arcadeWindow();
        String key=base.fingerprint();
        var detailed=CosmeticFacade.select(base,true,1<<20);
        assertEquals(32,detailed.voxels().size());
        assertSame(base,CosmeticFacade.select(base,false,1<<20));
        assertSame(base,CosmeticFacade.select(base,true,ModelMesher.preflight(detailed.voxels()).bytes()-1));
        assertSame(detailed,CosmeticFacade.select(detailed,true,1<<20));
        var plant=ModelGenerators.flowerPot();
        assertSame(plant,CosmeticFacade.select(plant,true,1<<20));
        var damaged=detailed.voxels().copy();
        damaged.set(0,0,0,0xff123456);
        assertSame(base,CosmeticFacade.checked(base,new ModelDefinition(base.name(),damaged),1<<20));
        assertEquals(key,base.fingerprint());
        base.voxels().set(0,0,0,0xff123456);
        assertSame(base,CosmeticFacade.select(base,true,1<<20));
    }

    @Test void everyChildPreservesOccupancyAndEveryFrontRayMatchesPickingAndCollision() throws Exception {
        try(var world=new World()) {
            var entry=world.models().register(ModelGenerators.arcadeWindow(),"offline");
            var base=entry.definition();
            var detailed=CosmeticFacade.select(base,true,1<<20);
            var tree=detailed.voxels();
            int changes=0,open=0;
            for(int z=0;z<32;z++) for(int y=0;y<32;y++) for(int x=0;x<32;x++) {
                int parent=base.voxels().get(x/2,y/2,z/2);
                assertEquals(parent==0,tree.get(x,y,z)==0);
                if (parent!=tree.get(x,y,z)) changes++;
            }
            assertTrue(changes>100);
            world.addChunk(new ChunkPos(0,0,0),new Chunk());
            world.setBlock(4,4,4,entry.id());
            var direction=new Vector3f(0,0,-1);
            for(int y=0;y<32;y++) for(int x=0;x<32;x++) {
                float u=(x+.5f)/32,v=(y+.5f)/32;
                var visual=tree.raycast(u,v,2,0,0,-1,0,3);
                var hit=BlockRaycaster.cast(world,new Vector3f(4+u,4+v,6),direction,3);
                assertEquals(visual==null,hit==null);
                if (hit==null) open++;
                else {
                    assertEquals(visual.distance(),hit.distance(),1e-6);
                    assertEquals(visual.nz(),hit.normalZ());
                }
                assertEquals(hit!=null,VoxelQueries.collides(world,
                        new VoxelQueries.Box(4+u,4+v,4,4+u+.001f,4+v+.001f,5)));
            }
            assertTrue(open>0 && open<1024);
            assertEquals(-1,world.models().find(detailed));
        }
    }
}
