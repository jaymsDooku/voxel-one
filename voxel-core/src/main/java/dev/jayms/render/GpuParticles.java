package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

import dev.jayms.ShaderProgram;

import org.joml.Matrix4f;

import java.util.List;

/** OpenGL 3.3 transform feedback advances one buffer while reading the other. */
public final class GpuParticles implements AutoCloseable {
    private static final float MAX_STEP_SECONDS = .05f;
    private final ShaderProgram update;
    private final ShaderProgram render;
    private final int[] buffers;
    private final int[] vertexArrays;
    private final String[] colourUniforms = new String[ParticleLayout.MAX_EMITTERS];
    private int index;
    private long time;
    private List<ClusteredLights.Light> emitters = List.of();

    public GpuParticles() {
        update =
                ShaderProgram.transformFeedback(
                        "shaders/particle-update.vert", "oPosition", "oVelocity", "oOrigin");
        try {
            render = new ShaderProgram("shaders/particles.vert", "shaders/particles.frag");
        } catch (RuntimeException failure) {
            update.close();
            throw failure;
        }
        buffers = new int[] {glGenBuffers(), glGenBuffers()};
        // Each VAO remembers the buffer supplying its three attributes across swaps.
        vertexArrays = new int[] {createVertexArray(buffers[0]), createVertexArray(buffers[1])};
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        for (int i = 0; i < colourUniforms.length; i++) colourUniforms[i] = "uColours[" + i + "]";
    }

    public void emitters(List<ClusteredLights.Light> lights) {
        emitters = ParticleLayout.selectEmitters(lights);
        float[] data = ParticleLayout.initialState(emitters);
        for (int buffer : buffers) {
            glBindBuffer(GL_ARRAY_BUFFER, buffer);
            glBufferData(GL_ARRAY_BUFFER, data, GL_DYNAMIC_COPY);
        }
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        time = System.nanoTime();
    }

    public int count() {
        return emitters.size() * ParticleLayout.PER_EMITTER;
    }

    public void render(Matrix4f vp, int viewportHeight) {
        if (emitters.isEmpty()) return;
        long now = System.nanoTime();
        float dt = Math.min(MAX_STEP_SECONDS, (now - time) / 1e9f);
        time = now;
        int previous = glGetInteger(GL_CURRENT_PROGRAM);
        try {
            simulate(dt);
            draw(vp, viewportHeight);
        } finally {
            glBindVertexArray(0);
            glUseProgram(previous);
        }
    }

    private void simulate(float dt) {
        int next = 1 - index;
        update.bind();
        update.setFloat("uDt", dt);
        glBindVertexArray(vertexArrays[index]);
        glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, 0, buffers[next]);
        glEnable(GL_RASTERIZER_DISCARD);
        glBeginTransformFeedback(GL_POINTS);
        glDrawArrays(GL_POINTS, 0, count());
        glEndTransformFeedback();
        glDisable(GL_RASTERIZER_DISCARD);
        glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, 0, 0);
        index = next;
    }

    private void draw(Matrix4f vp, int viewportHeight) {
        render.bind();
        render.setMatrix4("uVP", vp);
        render.setFloat("uHeight", viewportHeight);
        for (int i = 0; i < emitters.size(); i++) {
            var color = emitters.get(i).color();
            render.setVector3(colourUniforms[i], color.x, color.y, color.z);
        }
        glBindVertexArray(vertexArrays[index]);
        glEnable(GL_PROGRAM_POINT_SIZE);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE);
        glDepthMask(false);
        glDrawArrays(GL_POINTS, 0, count());
        glDepthMask(true);
        glDisable(GL_BLEND);
        glDisable(GL_PROGRAM_POINT_SIZE);
    }

    private static int createVertexArray(int buffer) {
        int vao = glGenVertexArrays();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, buffer);
        for (int attr = 0; attr < ParticleLayout.ATTRIBUTES; attr++) {
            long offset = (long) attr * ParticleLayout.COMPONENTS * Float.BYTES;
            glVertexAttribPointer(
                    attr,
                    ParticleLayout.COMPONENTS,
                    GL_FLOAT,
                    false,
                    ParticleLayout.STRIDE_BYTES,
                    offset);
            glEnableVertexAttribArray(attr);
        }
        return vao;
    }

    @Override
    public void close() {
        update.close();
        render.close();
        for (int vao : vertexArrays) glDeleteVertexArrays(vao);
        for (int buffer : buffers) glDeleteBuffers(buffer);
    }
}
