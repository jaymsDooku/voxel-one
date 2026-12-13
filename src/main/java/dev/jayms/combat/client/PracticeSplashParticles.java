package dev.jayms.combat.client;

import dev.jayms.ShaderProgram;
import dev.jayms.combat.CombatEngine;
import dev.jayms.combat.CombatEngine.PotionImpact;
import dev.jayms.combat.practice.PracticeMatch.View;
import org.joml.Matrix4f;

import java.util.ArrayDeque;

import static org.lwjgl.opengl.GL33.*;

/** One short, depth-tested burst per confirmed bottle impact. */
final class PracticeSplashParticles implements AutoCloseable {
    private final ShaderProgram shader = new ShaderProgram("shaders/potion-splash.vert", "shaders/potion-splash.frag");
    private final int vao = glGenVertexArrays();
    private record Burst(PotionImpact impact, long start) {}
    private static final long STEP = 1_000_000_000L / CombatEngine.TICKS_PER_SECOND;
    private final ArrayDeque<Burst> bursts = new ArrayDeque<>();
    private long observedTick = -1;

    void render(View view, Matrix4f clipFromWorld, int height, long now) {
        if (view.tick() > observedTick) {
            for (var impact : view.potionImpacts()) {
                if (impact.tick() > observedTick) {
                    if (bursts.size() == CombatEngine.MAX_POTION_IMPACTS) bursts.removeFirst();
                    bursts.addLast(new Burst(impact, now - (view.tick() - impact.tick()) * STEP));
                }
            }
            observedTick = view.tick();
        }
        bursts.removeIf(burst -> now - burst.start() >= CombatEngine.IMPACT_TICKS * STEP);
        if (bursts.isEmpty()) return;
        shader.bind();
        shader.setMatrix4("uClip", clipFromWorld);
        shader.setFloat("uHeight", height);
        glBindVertexArray(vao);
        glEnable(GL_PROGRAM_POINT_SIZE);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDepthMask(false);
        for (var burst : bursts) {
            var impact = burst.impact();
            float age = (now - burst.start()) * 1e-9f;
            int rgb = PracticePotionModels.liquidColor(impact.item());
            shader.setVector3("uLiquid", (rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f);
            shader.setVector3("uImpact", impact.x(), impact.y(), impact.z());
            shader.setFloat("uSeed", impact.id() % 1021);
            shader.setFloat("uAge", age);
            glDrawArrays(GL_POINTS, 0, 28);
        }
        glDepthMask(true);
        glDisable(GL_BLEND);
        glDisable(GL_PROGRAM_POINT_SIZE);
        glBindVertexArray(0);
    }

    @Override public void close() {
        glDeleteVertexArrays(vao);
        shader.close();
    }
}
