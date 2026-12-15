package dev.jayms.net;

import dev.jayms.ShaderProgram;
import dev.jayms.VoxelModelRenderer;
import dev.jayms.player.PlayerModel;
import dev.jayms.window.Window;
import java.util.*;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Two independent OpenGL contexts. Each draws that network client's interpolated peers. */
final class BaselineRender implements AutoCloseable {
    static final int W = 480, H = 360;
    final View[] views = new View[2];
    long next;

    static final class View implements AutoCloseable {
        final long handle;
        final GLCapabilities caps;
        final ShaderProgram shader;
        final PlayerModel rig;
        final VoxelModelRenderer models;
        final List<Long> frames = new ArrayList<>(), ages = new ArrayList<>();
        int pixels;
        long last;

        View(MultiplayerClient client) {
            handle = new Window(W, H, "Baseline", true, false).getHandle();
            glfwMakeContextCurrent(handle);
            caps = GL.createCapabilities();
            glfwSwapInterval(0);
            glEnable(GL_DEPTH_TEST);
            glEnable(GL_CULL_FACE);
            shader = new ShaderProgram("shaders/voxel.vert", "shaders/voxel.frag");
            rig = new PlayerModel();
            models = new VoxelModelRenderer(client.models);
            shader.bind();
            String[][] units = {{"Environment","ReflectionProbe"}, {"Shadow","Materials"},
                    {"Irradiance","VoxelRadiance","DistanceField","CascadeProbes[0]","CascadeProbes[1]","CascadeProbes[2]"},
                    {"Clusters","FineRoots"}, {"LightIndices","FineLight"}, {"Lights"}, {"Transmittance"}};
            for (int i = 0; i < units.length; i++)
                for (String key : units[i]) shader.setInt("u" + key, i);
            shader.setVector3("uLightDirection", -.4f, -.8f, -.5f);
            shader.setInt("uFog", 0);
            shader.setInt("uLightingEnabled", 0);
            shader.setInt("uHeld", 0);
            shader.setMatrix4("uProjection", new Matrix4f().perspective(1.1f, (float) W/H, .03f, 50));
            shader.setMatrix4("uView", new Matrix4f().lookAt(9, 89, 18, 9, 85, 1, 0, 1, 0));
        }

        void bind() {
            glfwMakeContextCurrent(handle);
            GL.setCapabilities(caps);
        }

        void draw(Baseline b, int index, boolean measured) {
            bind();
            glViewport(0, 0, W, H);
            glClearColor(0, 0, 0, 1);
            glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            shader.bind();
            long now = System.nanoTime();
            for (int j = 0; j < b.n; j++) {
                if (index == j) continue;
                var remote = b.clients.get(index).remotePlayers.get(b.clients.get(j).id);
                var p = remote.sample(now);
                if (p == null) throw new AssertionError("Missing remote");
                rig.render(p, shader, models);
                int tick = (int)Math.floor(p.yaw());
                if (measured && tick >= 0 && tick < b.sent[j].length && b.sent[j][tick] != 0)
                    ages.add(now - b.sent[j][tick]);
            }
            if (measured && last == 0) {
                var data = BufferUtils.createByteBuffer(W * H * 3);
                glReadPixels(0, 0, W, H, GL_RGB, GL_UNSIGNED_BYTE, data);
                for (int i = 0; i < W * H; i++)
                    if ((data.get(i*3) | data.get(i*3+1) | data.get(i*3+2)) != 0) pixels++;
                if (pixels == 0) throw new AssertionError("Blank renderer");
            }
            glfwSwapBuffers(handle);
            glFinish();
            if (glGetError() != GL_NO_ERROR) throw new AssertionError("GL error");
            if (measured) {
                long end = System.nanoTime();
                if (last != 0) frames.add(end - last);
                last = end;
            }
        }

        public void close() {
            bind();
            models.close();
            rig.close();
            shader.close();
            glfwDestroyWindow(handle);
        }
    }

    BaselineRender(Baseline b) {
        glfwInitHint(GLFW_PLATFORM, GLFW_PLATFORM_X11);
        if (!glfwInit()) throw new AssertionError("GLFW unavailable");
        for (int i = 0; i < views.length; i++) views[i] = new View(b.clients.get(i));
        b.result.put("renderer", glGetString(GL_RENDERER));
    }

    void render(Baseline b, boolean measured) {
        long now = System.nanoTime();
        if (now < next) return;
        next = now + 16_666_667;
        for (int i = 0; i < views.length; i++) views[i].draw(b, i, measured);
        glfwPollEvents();
    }

    void report(Baseline b) {
        for (int i = 0; i < views.length; i++) {
            var v = views[i];
            Baseline.stats(b.result, "frame" + i + "_", v.frames);
            Baseline.stats(b.result, "age" + i + "_", v.ages);
            b.result.put("pixels" + i, v.pixels);
        }
    }

    public void close() {
        for (var v : views) v.close();
        glfwTerminate();
    }
}
