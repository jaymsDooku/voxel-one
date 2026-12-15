package dev.jayms;

import dev.jayms.net.*;
import dev.jayms.net.model.*;

import org.joml.*;

import java.io.IOException;
import java.util.*;

/** LRU geometry cache. Each page shares the same bounded batches of model positions. */
public final class VoxelModelRenderer implements AutoCloseable {
    private final ModelLibrary library;
    private static final long CACHE_BYTES = 64L << 20;
    private static final int INSTANCE_BATCH = 4096;
    private final Map<Integer, ModelMesh> meshes = new LinkedHashMap<>(16, .75f, true);
    private long cachedBytes;
    private final boolean cosmetic32=Boolean.getBoolean("voxel.cosmetic32");

    public long geometryBytes(int type) {
        var model=meshes.get(type);
        return model==null ? 0 : model.bytes();
    }

    public VoxelModelRenderer(ModelLibrary library) {
        this.library = library;
    }

    public static ModelMesh mesh(ModelDefinition definition) throws IOException {
        return ModelMesh.stage(sink -> ModelMesher.pages(definition.voxels(), sink));
    }

    private ModelMesh mesh(int type) {
        var cached = meshes.get(type);
        if (cached != null) return cached;
        try {
            var base=library.get(type).definition();
            var selected=CosmeticFacade.select(base,cosmetic32,java.lang.Math.min(CACHE_BYTES,1L<<20));
            ModelMesh next;
            try {
                next=mesh(selected);
            } catch (IOException failed) {
                if (selected==base) throw failed;
                next=mesh(base);
            }
            var oldest = meshes.values().iterator();
            while (cachedBytes + next.bytes() > CACHE_BYTES) {
                var victim = oldest.next();
                cachedBytes -= victim.bytes();
                victim.close();
                oldest.remove();
            }
            meshes.put(type, next);
            cachedBytes += next.bytes();
            return next;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot render model " + type + ": " + e.getMessage(), e);
        }
    }

    public void render(World world, FrustumIntersection frustum, ShaderProgram shader) {
        Map<Integer, List<Float>> groups = new HashMap<>();
        for (var entry : world.getLoadedChunks().entrySet()) {
            ChunkPos p = entry.getKey();
            if (entry.getValue().models().isEmpty()
                    || !frustum.testAab(
                            p.chunkX() * 16,
                            p.chunkY() * 16,
                            p.chunkZ() * 16,
                            p.chunkX() * 16 + 16,
                            p.chunkY() * 16 + 16,
                            p.chunkZ() * 16 + 16)) continue;
            for (var item : entry.getValue().models().entrySet()) {
                if (library.get(item.getValue()) == null) continue;
                int i = item.getKey();
                var positions = groups.computeIfAbsent(item.getValue(), k -> new ArrayList<>());
                positions.add((float) (p.chunkX() * 16 + i % 16));
                positions.add((float) (p.chunkY() * 16 + i / 256));
                positions.add((float) (p.chunkZ() * 16 + (i / 16) % 16));
            }
        }
        shader.setInt("uVertexColor", 1);
        shader.setInt("uInstanced", 1);
        shader.setMatrix4("uModel", new Matrix4f());
        for (var group : groups.entrySet()) {
            var positions = group.getValue();
            var model = mesh(group.getKey());
            float[] data = new float[java.lang.Math.min(positions.size(), INSTANCE_BATCH * 3)];
            for (int offset = 0; offset < positions.size(); offset += data.length) {
                int length = java.lang.Math.min(data.length, positions.size() - offset);
                for (int i = 0; i < length; i++) data[i] = positions.get(offset + i);
                model.renderInstanced(data, length / 3);
            }
        }
        shader.setInt("uInstanced", 0);
    }

    public void renderHeld(int type, Matrix4f transform, ShaderProgram shader) {
        if (library.get(type) == null) return;
        shader.setInt("uVertexColor", 1);
        shader.setInt("uInstanced", 0);
        shader.setMatrix4("uModel", transform);
        mesh(type).render();
    }

    public void renderDrop(ItemDrop drop, float time, ShaderProgram shader) {
        if (library.get(drop.type()) == null) return;
        shader.setInt("uVertexColor", 1);
        shader.setInt("uInstanced", 0);
        shader.setMatrix4(
                "uModel",
                new Matrix4f()
                        .translate(
                                drop.x(),
                                drop.y() + .06f * (float) java.lang.Math.sin(time * 3 + drop.id()),
                                drop.z())
                        .rotateY(time + drop.id())
                        .scale(.35f)
                        .translate(-.5f, 0, -.5f));
        mesh(drop.type()).render();
    }

    @Override
    public void close() {
        for (ModelMesh mesh : meshes.values()) mesh.close();
        cachedBytes = 0;
        meshes.clear();
    }
}
