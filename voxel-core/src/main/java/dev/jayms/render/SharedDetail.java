package dev.jayms.render;

import dev.jayms.Chunk;
import dev.jayms.ChunkPos;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

/** Borrowed for one stable terrain submission. Never owns or retains mesh pages. */
final class SharedDetail implements AutoCloseable {
    static final int LIMIT = 8192;
    final Chunk[] chunks = new Chunk[LIMIT];
    final ChunkPos[] positions = new ChunkPos[LIMIT];
    final boolean[] visible = new boolean[LIMIT];
    final Matrix4f transform = new Matrix4f();
    int size;
    long savedVisits, savedProbes;

    boolean fits(int loaded) {
        return loaded <= LIMIT;
    }

    static boolean selected(ChunkPos p, Set<ChunkPos> detailed, FrustumIntersection frustum) {
        if (!detailed.contains(new ChunkPos(p.chunkX(), 0, p.chunkZ()))) return false;
        int x=p.chunkX()*16, y=p.chunkY()*16, z=p.chunkZ()*16;
        return frustum.testAab(x,y,z,x+16,y+16,z+16);
    }

    void collect(Map<ChunkPos, Chunk> loaded, Set<ChunkPos> detailed, FrustumIntersection frustum) {
        if (!fits(loaded.size())) throw new IllegalArgumentException("Too many detail candidates");
        int meshed = 0;
        for (var entry : loaded.entrySet()) {
            Chunk c = entry.getValue();
            if (c.getMesh() != null) meshed++;
            ChunkPos p = entry.getKey();
            if (!selected(p, detailed, frustum)) continue;
            positions[size] = p;
            chunks[size] = c;
            visible[size] = true;
            size++;
        }
        // Legacy colour visits every entry. Legacy seed only tests columns with meshes.
        savedVisits += loaded.size();
        savedProbes += meshed;
    }

    @Override public void close() {
        Arrays.fill(chunks, 0, size, null);
        Arrays.fill(positions, 0, size, null);
        size = 0;
    }
}
