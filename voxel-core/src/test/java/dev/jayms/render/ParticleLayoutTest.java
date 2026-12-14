package dev.jayms.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.render.ClusteredLights.Light;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

class ParticleLayoutTest {
    private static Light emitter(float x) {
        return new Light(new Vector3f(x, 5, -3), new Vector3f(1, 0, 0), 12);
    }

    @Test
    void emptySceneHasStorageButNoEmitters() {
        var lights = ParticleLayout.selectEmitters(List.of());
        assertTrue(lights.isEmpty());
        assertArrayEquals(new float[12], ParticleLayout.initialState(lights));
    }

    @Test
    void shaderPaletteKeepsFirstSixteenLightsInOrder() {
        var source = new ArrayList<Light>();
        for (int i = 0; i < 20; i++) source.add(emitter(i));
        var selected = ParticleLayout.selectEmitters(source);
        source.clear();
        assertEquals(16, selected.size());
        for (int i = 0; i < 16; i++) assertEquals(i, selected.get(i).position().x);
        assertEquals(256 * 12, ParticleLayout.initialState(selected).length);
    }

    @Test
    void eachEmitterRestartsAgesButKeepsDistinctSeedsAndColorIndices() {
        var data = ParticleLayout.initialState(List.of(emitter(-1), emitter(8)));
        assertEquals(48, ParticleLayout.STRIDE_BYTES);
        for (int particle = 0; particle < 32; particle++) {
            int emitter = particle / 16;
            float x = emitter == 0 ? -1 : 8;
            float age = particle % 16 * 2.5f / 16;
            assertArrayEquals(
                    new float[] {x, 5, -3, age, 0, .5f, 0, emitter, x, 5, -3, particle},
                    Arrays.copyOfRange(data, particle * 12, (particle + 1) * 12));
        }
    }
}
