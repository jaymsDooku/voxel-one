import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Build the offline field guide from the game's V3 implementation. */
public final class SampleTerrain {
    private static final int[] SLICES = {-728, 232, -72};
    private static final long[] SEEDS = {748291, 748292};

    public static void main(String[] args) throws IOException {
        StringBuilder rows = new StringBuilder("[");
        for (long seed : SEEDS) {
            Terrain terrain = new Terrain(seed, 3);
            Terrain reverse = new Terrain(seed, 3);
            for (int z : SLICES) {
                if (rows.length() > 1) rows.append(",\n");
                rows.append('[');
                for (int x = -800; x <= 800; x++) {
                    var fields = terrain.fields(x, z);
                    var column = terrain.column(x, z);
                    if (fields.height() != column.height()) throw new AssertionError("Height mismatch");
                    int block = terrain.block(x, column.height(), z);
                    if (x > -800) rows.append(',');
                    rows.append('[').append(z).append(',').append(x).append(',')
                        .append(fields.height()).append(',').append(fields.waterLevel()).append(',')
                        .append(fields.temperature()).append(',').append(column.biome().ordinal())
                        .append(',').append(block).append(',').append(fields.rockExposure() ? 1 : 0)
                        .append(',').append(fields.moisture()).append(',').append(fields.fertility())
                        .append(']');
                    if (seed == SEEDS[0]) {
                        if (z == 232 && x == 181 && (column.height() != 15 || block != Blocks.SNOW))
                            throw new AssertionError("Check the coastal example");
                        if (z == -728 && x == -300 && (column.height() != 64 || block != Blocks.GRASS))
                            throw new AssertionError("Check the ridge example");
                    }
                }
                rows.append(']');
                for (int x = 800; x >= -800; x--) {
                    if (!reverse.fields(x, z).equals(terrain.fields(x, z))
                            || !reverse.column(x, z).equals(terrain.column(x, z)))
                        throw new AssertionError("Order changed the result at " + x + ", " + z);
                }
            }
        }
        String template = Files.readString(Path.of("lesson.html"));
        if (!template.contains("/*SAMPLES*/ null")) throw new IOException("Missing sample placeholder");
        Files.writeString(Path.of(args[0]), template.replace("/*SAMPLES*/ null", rows.append(']').toString()));
    }
}
