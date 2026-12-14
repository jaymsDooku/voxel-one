package dev.jayms.ui;

import dev.jayms.net.Items;
import dev.jayms.net.model.ModelLibrary;

import java.util.HashMap;
import java.util.Map;

/** Model thumbnails shared by the hotbar, inventory and recipe book. */
final class InventoryIcons {
    private static final int ICON_SIZE = 16;
    private final Map<ModelLibrary.Entry, int[]> pixelsByModel = new HashMap<>();
    private ModelLibrary library;
    private long revision = -1;

    void prepare(ModelLibrary models) {
        if (library == models && revision == models.revision()) return;
        library = models;
        revision = models.revision();
        pixelsByModel.clear();
        for (var entry : models.entries()) icon(entry);
        for (int id = Items.STICKS; id <= Items.STONE_AXE; id++) icon(models.get(id));
    }

    private int[] icon(ModelLibrary.Entry model) {
        return pixelsByModel.computeIfAbsent(model, InventoryIcons::rasterize);
    }

    private static int[] rasterize(ModelLibrary.Entry model) {
        var voxels = model.definition().voxels();
        int size = voxels.size();
        int[] pixels = new int[ICON_SIZE * ICON_SIZE];
        // Each pixel samples a ray through its centre. Screen rows run opposite world Y.
        for (int row = 0; row < ICON_SIZE; row++) {
            float y = (ICON_SIZE - row - .5f) / ICON_SIZE;
            for (int column = 0; column < ICON_SIZE; column++) {
                float x = (column + .5f) / ICON_SIZE;
                var hit = voxels.raycast(x, y, 2, 0, 0, -1, 0, 3);
                if (hit == null) continue;
                // Step inside the hit face before converting to a voxel coordinate.
                float z = 2 - hit.distance() - .00001f;
                int depth = Math.max(0, Math.min(size - 1, (int) (z * size)));
                pixels[column + row * ICON_SIZE] =
                        voxels.get((int) (x * size), (int) (y * size), depth);
            }
        }
        return pixels;
    }

    void draw(Overlay ui, ModelLibrary.Entry model, float x, float y, float side) {
        int[] pixels = icon(model);
        float size = side / ICON_SIZE;
        for (int row = 0; row < ICON_SIZE; row++) {
            for (int column = 0; column < ICON_SIZE; column++) {
                int color = pixels[column + row * ICON_SIZE];
                if (color == 0) continue;
                ui.rectangle(
                        x + column * size,
                        y + row * size,
                        size,
                        size,
                        ((color >>> 16) & 255) / 255f,
                        ((color >>> 8) & 255) / 255f,
                        (color & 255) / 255f,
                        1);
            }
        }
    }
}
