package dev.jayms.physics;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL11.*;

/** Explicitly selected only. Requires a working native GL 4.3 driver. */
class ParticleComputeBenchmark {
    @Test void hiddenContext() throws Exception {
        assertTrue(glfwInit(), "Cannot initialize GLFW");
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(32, 32, "Particle compute comparison", 0, 0);
            assertNotEquals(0, window);
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            String renderer = glGetString(GL_RENDERER) + " / " + glGetString(GL_VERSION);
            var report = new ScalingReport();
            // integrate ends with blocking glGetBufferSubData. Include both transfers.
            ParticleComparison.profile(new ScalingReport(), true);
            var checks = ParticleComparison.profile(report, true);
            assertEquals(GL_NO_ERROR, glGetError());
            report.write("physics-compute", renderer, checks);
        } finally {
            GL.setCapabilities(null);
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }
}
