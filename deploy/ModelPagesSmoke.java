package dev.jayms;

import dev.jayms.net.ItemDrop;
import dev.jayms.net.model.*;
import dev.jayms.ui.ModelEditor;
import java.io.IOException;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Opt-in GL draw accounting and resource ownership check. Uses the depth pass shader. */
public final class ModelPagesSmoke {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void draws(int pages, long triangles) {
        check(glGetError() == GL_NO_ERROR, "GL error");
        check(Mesh.drawCalls() == pages && Mesh.triangles() == triangles,
                "Unexpected draws " + Mesh.drawCalls() + " triangles " + Mesh.triangles());
        Mesh.beginFrame();
    }

    public static void main(String[] args) throws Exception {
        check(glfwInit(), "GLFW");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long window = glfwCreateWindow(960, 540, "Model pages", 0, 0);
        check(window != 0, "Window");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            long baseline = Mesh.estimatedResidentBytes();
            exercise();
            check(Mesh.estimatedResidentBytes() == baseline, "Resident bytes after close");
            check(glGetError() == GL_NO_ERROR, "Cleanup GL error");
            System.out.println("PASS: preview, placed, held, dropped, partial failure, eviction and close on "
                    + glGetString(GL_RENDERER));
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void exercise() throws Exception {
        var tree = new SparseVoxelOctree(32);
        for (int x = 0; x < 32; x++) for (int y = 0; y < 32; y++) for (int z = 0; z < 32; z++)
            if ((x + y + z) % 2 == 0) tree.set(x, y, z, 0xffdd8844);
        var definition = new ModelDefinition("Maximum", tree);
        long baseline = Mesh.estimatedResidentBytes();
        try {
            ModelMesh.stage(sink -> ModelMesher.pages(tree, page -> {
                sink.accept(page);
                throw new IOException("Injected after first page");
            }));
            throw new AssertionError("Failure not propagated");
        } catch (IOException failure) {
            check("Injected after first page".equals(failure.getMessage()), "Unexpected failure");
        }
        check(Mesh.estimatedResidentBytes() == baseline, "Partial stage leaked");

        try (var shader = new ShaderProgram("shaders/shadow.vert", "shaders/shadow.frag");
             var world = new World();
             var renderer = new VoxelModelRenderer(world.models());
             var editor = new ModelEditor()) {
            int id = world.models().register(definition, "tester").id();
            var chunk = new Chunk();
            chunk.setBlock(0, 0, 0, id);
            chunk.setBlock(1, 0, 0, id);
            world.addChunk(new ChunkPos(0, 0, 0), chunk);
            var empty = new ModelDefinition("Empty", new SparseVoxelOctree(8));
            Mesh.beginFrame();
            editor.load(empty);
            editor.renderPreview(shader, 960, 540);
            long helpers = Mesh.estimatedResidentBytes();
            long floor = Mesh.triangles();
            draws(1, floor);
            editor.load(definition);
            editor.renderPreview(shader, 960, 540);
            draws(13, floor + 196608);
            editor.load(empty);
            editor.renderPreview(shader, 960, 540);
            draws(1, floor);
            check(Mesh.estimatedResidentBytes() == helpers, "Preview replacement leaked");

            var identity = new Matrix4f();
            shader.bind();
            shader.setMatrix4("uProjection", identity);
            shader.setMatrix4("uView", identity);
            renderer.render(world, new FrustumIntersection(identity), shader);
            draws(12, 393216);
            renderer.renderHeld(id, identity, shader);
            draws(12, 196608);
            renderer.renderDrop(new ItemDrop(1, id, 1, 0, 0, 0), 0, shader);
            draws(12, 196608);
            for (int i = 0; i < 4; i++) {
                var entry = world.models().register(new ModelDefinition("Variant " + i, tree), "tester");
                renderer.renderHeld(entry.id(), identity, shader);
                draws(12, 196608);
            }
            check(Mesh.estimatedResidentBytes() - helpers == 4L * 16515072, "LRU eviction");
        }
    }
}
