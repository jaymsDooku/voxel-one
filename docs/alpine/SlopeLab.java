import dev.jayms.net.Terrain;
import java.nio.file.Files;
import java.nio.file.Path;

/** Ground heights from V3, including a border for the widest inspection radius. */
public final class SlopeLab {
    static final int LEFT = 120, TOP = 8, SIZE = 193, BORDER = 16;

    public static void main(String[] args) throws Exception {
        var terrain = new Terrain(748291, 3);
        int width = SIZE + 2 * BORDER;
        int[] heights = new int[width * width];
        StringBuilder data = new StringBuilder("[");
        for (int i = 0; i < heights.length; i++) {
            int x = LEFT + i % width - BORDER;
            int z = TOP + i / width - BORDER;
            heights[i] = terrain.column(x, z).height();
            if (i > 0) data.append(',');
            if (i % width == 0) data.append('\n');
            data.append(heights[i]);
        }

        // Independent reference totals for every displayed radius.
        StringBuilder checks = new StringBuilder("[");
        for (int r : new int[]{1, 2, 4, 8, 16}) {
            int hash = 0;
            for (int j = BORDER; j < BORDER + SIZE; j++) {
                for (int i = BORDER; i < BORDER + SIZE; i++) {
                    int k = j * width + i;
                    int west = heights[k-r], east = heights[k+r];
                    int north = heights[k-r*width], south = heights[k+r*width];
                    double slope = Math.hypot(east - west, south - north) / (2 * r);
                    double bend = (east + west + north + south - 4 * heights[k]) / (double) (r*r);
                    hash = hash * 31 + (int) Math.round(slope * 10000);
                    hash = hash * 31 + (int) Math.round(bend * 10000);
                }
            }
            if (r > 1) checks.append(',');
            checks.append(hash);
        }
        String template = Files.readString(Path.of("slope.html"));
        if (!template.contains("/*HEIGHTS*/ null") || !template.contains("/*CHECKS*/ null"))
            throw new IllegalStateException("Missing sample placeholders");
        Files.writeString(Path.of(args[0]), template
                .replace("/*HEIGHTS*/ null", data.append(']').toString())
                .replace("/*CHECKS*/ null", checks.append(']').toString()));
    }
}
