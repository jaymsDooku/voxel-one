package dev.jayms;

import dev.jayms.net.AlpineScenery.*;
import dev.jayms.net.model.ModelMesher;
import dev.jayms.net.model.SparseVoxelOctree;
import java.io.IOException;
import java.util.Arrays;
import java.util.EnumMap;
import org.joml.Matrix4f;

/** One transient position stream per species. Only already-visible detailed chunks submit. */
public final class SceneryRenderer implements AutoCloseable {
    private static final class Batch {
        float[] positions = new float[768];
        int used;
        Mesh mesh;
        void add(Instance s) {
            if (used == positions.length) positions = Arrays.copyOf(positions,used*2);
            positions[used++] = s.x()+s.sx()/16f;
            positions[used++] = s.y()+s.sy()/16f;
            positions[used++] = s.z()+s.sz()/16f;
        }
    }

    private final EnumMap<Species,Batch> batches = new EnumMap<>(Species.class);
    private final Matrix4f identity = new Matrix4f();

    public void submit(Chunk chunk, float x, float z, Density density) {
        for (var s : chunk.scenery()) {
            float dx = s.x()+s.sx()/16f-x, dz = s.z()+s.sz()/16f-z;
            if (!s.visible(density,dx*dx+dz*dz)) continue;
            // Also covers edits in the chunk above a Y=15 support block.
            if (chunk.neighbor(Math.floorMod(s.x(),16),Math.floorMod(s.y(),16)+1,Math.floorMod(s.z(),16)) != 0)
                continue;
            batches.computeIfAbsent(s.species(),k -> new Batch()).add(s);
        }
    }

    public void render(ShaderProgram shader) {
        if (batches.isEmpty()) return;
        shader.setInt("uVertexColor",1);
        shader.setInt("uInstanced",1);
        shader.setMatrix4("uModel",identity);
        for (var e : batches.entrySet()) {
            Batch b = e.getValue();
            if (b.used == 0) continue;
            if (b.mesh == null) b.mesh = new Mesh(template(e.getKey()));
            b.mesh.renderInstanced(b.positions,b.used/3);
            b.used = 0;
        }
        shader.setInt("uInstanced",0);
    }

    static MeshData template(Species species) {
        var tree = new SparseVoxelOctree(16);
        // Keep the entire footprint inside a single 4/16 subcolumn.
        switch (species) {
            case TUFT, GRASS -> {
                int h = species == Species.TUFT ? 5 : 3;
                tree.fill(7,0,7,8,h,8,0xff799634);
                tree.fill(8,0,8,9,h-1,9,0xff92ae47);
                tree.fill(6,0,8,7,2,9,0xff617c2d);
            }
            case SHRUB -> {
                tree.fill(7,0,7,9,5,9,0xff705332);
                tree.fill(6,2,6,10,5,10,0xff366137);
                tree.fill(6,5,7,9,7,9,0xff5d873b);
            }
            case TWIG -> {
                tree.fill(6,0,7,10,1,8,0xff715332);
                tree.fill(8,0,8,9,1,10,0xff926744);
            }
            case GRAVEL -> {
                tree.fill(6,0,6,8,1,7,0xff8a8078);
                tree.fill(8,0,8,10,1,10,0xffad9981);
            }
            case STONE -> {
                tree.fill(6,0,7,10,1,10,0xff77706e);
                tree.fill(7,1,7,10,2,9,0xff958b84);
            }
        }
        try {
            var mesh = ModelMesher.mesh(tree);
            float[] vertices = mesh.vertices();
            for (int i = 0; i < vertices.length; i += MeshData.VERTEX_FLOATS) {
                vertices[i] -= .5f;
                vertices[i+2] -= .5f;
            }
            return new MeshData(vertices,mesh.indices());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public void close() {
        for (Batch b : batches.values()) if (b.mesh != null) b.mesh.close();
        batches.clear();
    }
}
