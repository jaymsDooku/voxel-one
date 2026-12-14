package dev.jayms.render;

import dev.jayms.render.ClusteredLights.Light;

import java.util.List;

/** Each particle occupies three vec4 attributes shared by simulation and drawing. */
final class ParticleLayout {
    static final int MAX_EMITTERS = 16;
    static final int PER_EMITTER = 16;
    static final int COMPONENTS = 4;
    static final int ATTRIBUTES = 3;
    static final int FLOATS = COMPONENTS * ATTRIBUTES;
    static final int STRIDE_BYTES = FLOATS * Float.BYTES;
    private static final float LIFETIME_SECONDS = 2.5f;

    private ParticleLayout() {}

    static List<Light> selectEmitters(List<Light> lights) {
        return List.copyOf(lights.subList(0, Math.min(MAX_EMITTERS, lights.size())));
    }

    static float[] initialState(List<Light> emitters) {
        int count = emitters.size() * PER_EMITTER;
        // Keep both GPU buffers allocated even for an empty scene.
        float[] data = new float[Math.max(1, count) * FLOATS];
        for (int emitter = 0; emitter < emitters.size(); emitter++) {
            var origin = emitters.get(emitter).position();
            for (int slot = 0; slot < PER_EMITTER; slot++) {
                int particle = emitter * PER_EMITTER + slot;
                int position = particle * FLOATS;
                int velocity = position + COMPONENTS;
                int spawn = velocity + COMPONENTS;
                data[position] = data[spawn] = origin.x;
                data[position + 1] = data[spawn + 1] = origin.y;
                data[position + 2] = data[spawn + 2] = origin.z;
                // Stagger ages so particles from one light do not all respawn together.
                data[position + 3] = slot / (float) PER_EMITTER * LIFETIME_SECONDS;
                data[velocity + 1] = .5f;
                data[velocity + 3] = emitter;
                data[spawn + 3] = particle;
            }
        }
        return data;
    }
}
