package dev.jayms.render;

import static org.lwjgl.opengl.GL33.*;

import dev.jayms.ShaderProgram;

/** Shared voxel shader inputs for the main view, reflection captures and held objects. */
final class SceneBindings {
    // These values select the root lookup in irradiance.glsl.
    private static final int ATLAS_ROOTS = 0;
    private static final int BUFFER_ROOTS = 1;
    private static final int UNIFORM_ROOTS = 2;

    private SceneBindings() {}

    private record Sampler(String name, int unit, int target) {
        void bind(int texture) {
            glActiveTexture(GL_TEXTURE0 + unit);
            glBindTexture(target, texture);
        }

        void bind(ShaderProgram shader, int texture) {
            bind(texture);
            shader.setInt(name, unit);
        }
    }

    private static final Sampler ENVIRONMENT = new Sampler("uEnvironment", 0, GL_TEXTURE_CUBE_MAP);
    private static final Sampler SHADOW = new Sampler("uShadow", 1, GL_TEXTURE_2D_ARRAY);
    private static final Sampler MATERIALS = new Sampler("uMaterials", 2, GL_TEXTURE_2D_ARRAY);
    private static final Sampler IRRADIANCE = new Sampler("uIrradiance", 3, GL_TEXTURE_3D);
    private static final Sampler ROOTS = new Sampler("uFineRoots", 4, GL_TEXTURE_3D);
    private static final Sampler LIGHT = new Sampler("uFineLight", 5, GL_TEXTURE_BUFFER);

    // Unit 1 also hosts the near array, on a separate texture target and program.
    private static final Sampler DISTANT_SHADOW = new Sampler("uDistantShadow", 1, GL_TEXTURE_2D);

    static void bindDistantShadow(ShaderProgram shader, int texture) {
        DISTANT_SHADOW.bind(shader, texture);
    }

    static void bindDistant(ShaderProgram shader, int environment, int materials) {
        MATERIALS.bind(shader, materials);
        ENVIRONMENT.bind(shader, environment);
    }

    static void bindSurface(ShaderProgram shader, int environment, int shadows, int materials) {
        ENVIRONMENT.bind(shader, environment);
        SHADOW.bind(shader, shadows);
        MATERIALS.bind(shader, materials);
    }

    static void bindLighting(ShaderProgram shader, int irradiance, int roots, int light) {
        IRRADIANCE.bind(shader, irradiance);
        ROOTS.bind(shader, roots);
        LIGHT.bind(shader, light);
    }

    /** Grading binds a floating-point LUT on the integer roots unit. Restore textures only. */
    static void restoreLighting(int irradiance, int roots, int light) {
        IRRADIANCE.bind(irradiance);
        ROOTS.bind(roots);
        LIGHT.bind(light);
        glActiveTexture(GL_TEXTURE0);
    }

    static void volume(ShaderProgram shader, LightVolume volume, boolean separateRoots) {
        int mode = ATLAS_ROOTS;
        if (separateRoots) {
            mode = volume != null && volume.uniformRoots() ? UNIFORM_ROOTS : BUFFER_ROOTS;
        }
        shader.setInt("uRootBuffer", mode);
        // Only the buffer layout prefixes fine nodes with an explicit root table.
        shader.setInt(
                "uFineOffset", mode == BUFFER_ROOTS && volume != null ? volume.roots.length : 0);
        if (volume != null) {
            shader.setVector3("uVolumeOrigin", volume.x, volume.y, volume.z);
            shader.setVector3("uVolumeSize", volume.width, volume.height, volume.length);
        }
    }

    static void sky(ShaderProgram shader, WorldSkyVisibility sky, int offset) {
        shader.setInt("uSkyColumns", sky == null ? 0 : sky.columns);
        shader.setInt("uSkyOffset", offset);
        shader.setInt("uSkyIndexOrigin", sky == null ? 0 : sky.indexOrigin);
        shader.setInt("uSkyIndexZOrigin", sky == null ? 0 : sky.indexZOrigin);
        shader.setInt("uSkyIndexSpan", sky == null ? 0 : sky.indexSpan);
        shader.setInt("uSkyIndexOffset", sky == null ? 0 : sky.indexOffset);
    }
}
