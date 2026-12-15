package dev.jayms;

import dev.jayms.net.model.ModelMesher;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import static org.lwjgl.opengl.GL11.*;

/** All render pages for one model. Only complete uploads escape the staging scope. */
public final class ModelMesh implements AutoCloseable {
    private final List<Mesh> pages = new ArrayList<>();
    private long bytes;

    private ModelMesh() {}

    @FunctionalInterface
    interface Source {
        void emit(ModelMesher.PageSink sink) throws IOException;
    }

    static ModelMesh stage(Source source) throws IOException {
        var result = new ModelMesh();
        boolean complete = false;
        try {
            source.emit(page -> {
                var mesh = new Mesh(new MeshData(page.vertices(), page.indices()));
                result.pages.add(mesh);
                if (glGetError() != GL_NO_ERROR)
                    throw new IOException("Could not upload model page " + result.pages.size());
                result.bytes += mesh.byteSize();
            });
            complete = true;
            return result;
        } finally {
            if (!complete) result.close();
        }
    }

    public int pageCount() { return pages.size(); }
    public long bytes() { return bytes; }

    public void render() {
        for (Mesh page : pages) page.render();
    }

    void renderInstanced(float[] positions, int count) {
        for (Mesh page : pages) page.renderInstanced(positions, count);
    }

    @Override public void close() {
        pages.forEach(Mesh::close);
        pages.clear();
        bytes = 0;
    }
}
