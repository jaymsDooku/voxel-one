package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.net.Blocks;
import org.junit.jupiter.api.Test;

class OpaqueDetailTest {
    private static MeshData block(int type) {
        var chunk=new Chunk();
        chunk.setBlock(8,8,8,type);
        return MeshDataGenerator.generate(chunk);
    }

    @Test void everySurfaceOfEveryPageMustQualify() {
        var stone=block(Blocks.STONE);
        var side=block(Blocks.STONE);
        side.surface()[side.surface().length-1]=-2;
        for (var page:new MeshData[]{stone,side,block(Blocks.GLASS),block(Blocks.ICE),block(Blocks.LED),
                block(Blocks.WATER),new MeshData(stone.vertices(),stone.indices())}) {
            try (var stage=new DetailMesh.Stage()) {
                stage.add(null,stone);
                stage.add(null,page);
                stage.add(null,stone);
                assertEquals(page==stone,stage.take(false).opaque());
            }
        }
        assertFalse(new Chunk().opaqueDetail());
    }
}
