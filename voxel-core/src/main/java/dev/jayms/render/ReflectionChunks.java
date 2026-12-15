package dev.jayms.render;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import dev.jayms.Mesh;
import dev.jayms.ShaderProgram;
import dev.jayms.World;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

/** Shared chunk culling and model transforms for cubemap and water passes. */
final class ReflectionChunks {
    enum Layer {
        ALL,
        WATER_ONLY
    }

    private final Matrix4f model = new Matrix4f();

    void draw(World world, FrustumIntersection frustum, ShaderProgram shader, Layer layer) {
        for (var entry : world.getLoadedChunks().entrySet()) {
            Chunk chunk = entry.getValue();
            if (chunk.meshPages().isEmpty()) continue;
            // Dry chunks can appear in a reflection but have no water surface to shade.
            if (layer == Layer.WATER_ONLY && !Float.isFinite(chunk.waterHeight())) continue;
            ChunkPos pos = entry.getKey();
            int x = pos.chunkX() * Chunk.WIDTH;
            int y = pos.chunkY() * Chunk.HEIGHT;
            int z = pos.chunkZ() * Chunk.LENGTH;
            if (!frustum.testAab(x, y, z, x + Chunk.WIDTH, y + Chunk.HEIGHT, z + Chunk.LENGTH))
                continue;
            shader.setMatrix4("uModel", model.translation(x, y, z));
            for (Mesh page : chunk.meshPages()) page.render();
        }
    }
}
