package dev.jayms.combat.client;

import dev.jayms.Mesh;
import dev.jayms.MeshData;
import dev.jayms.ShaderProgram;
import dev.jayms.combat.CombatEngine.Item;
import dev.jayms.net.model.ModelMesher;
import org.joml.Matrix4f;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.EnumMap;

/** Corked splash bottles, meshed once per liquid and shared by all throwers. */
final class PracticePotionModels implements AutoCloseable {
    private static final int[] RADIUS = {3, 4, 5, 6, 6, 6, 6, 5, 4, 3, 2, 2, 3, 3, 2, 2};
    private final EnumMap<Item, Mesh> meshes = new EnumMap<>(Item.class);

    boolean contains(Item item) {
        return item == Item.HEALING || item == Item.POISON || item == Item.SLOWNESS;
    }

    void render(PracticeProjectileTimeline.Projectile shot, long now, ShaderProgram shader) {
        float revolution = (now % 800_000_000L) / 800_000_000f * (float) (2 * Math.PI);
        var pose = new Matrix4f().translation(shot.x(), shot.y(), shot.z())
                .rotateY((shot.id() % 17) * .37f).rotateZ(revolution).scale(.36f).translate(-.5f, -.5f, -.5f);
        shader.setInt("uVertexColor", 1);
        shader.setInt("uInstanced", 0);
        shader.setMatrix4("uModel", pose);
        meshes.computeIfAbsent(shot.item(), PracticePotionModels::makeMesh).render();
    }

    private static Mesh makeMesh(Item item) {
        int liquid = switch (item) {
            case HEALING -> 0xf05262;
            case POISON -> 0x71ad47;
            case SLOWNESS -> 0x927bc2;
            default -> throw new IllegalArgumentException("No thrown potion model for " + item);
        };
        try {
            var geometry = ModelMesher.mesh(16, (x, y, z) -> voxel(x, y, z, liquid));
            return new Mesh(new MeshData(geometry.vertices(), geometry.indices()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int voxel(int x, int y, int z, int liquid) {
        if (y < 0 || y >= RADIUS.length) return 0;
        float dx = x - 7.5f, dz = z - 7.5f;
        if (dx * dx + dz * dz > RADIUS[y] * RADIUS[y]) return 0;
        if (y >= 14) return y == 15 ? 0xd5a477 : 0x93613e;
        if (y == 12 || y == 13 || y == 0) return 0x91b8c7;
        if (y >= 8) return 0xc4e3e8;
        if (x == 4 && z < 7 && y >= 4) return 0xebf8ff;
        return liquid;
    }

    @Override public void close() {
        meshes.values().forEach(Mesh::close);
    }
}
