import dev.jayms.net.Blocks;
import dev.jayms.net.Geography;
import dev.jayms.net.Terrain;
import java.nio.file.Files;
import java.nio.file.Path;

/** Read V3's regional noise and recover the cooling term before ocean shaping. */
public final class ClimateLab {
    public static void main(String[] args) throws Exception {
        var terrain = new Terrain(748291, 3);
        var geography = new Geography(748291, true);
        var noise = Geography.class.getDeclaredMethod("noise", double.class, double.class, long.class);
        noise.setAccessible(true);
        StringBuilder data = new StringBuilder("[");
        for (int z : new int[]{-728, 232, -72}) {
            if (data.length() > 1) data.append(',');
            data.append('[');
            for (int x = -800; x <= 800; x++) {
                var f = terrain.fields(x, z);
                double n = (double) noise.invoke(geography, x / 420.0, z / 420.0, 91L);
                double regional = n * .9 + .2;
                double temperature = f.temperature();
                if (temperature <= 0 || temperature >= 1)
                    throw new AssertionError("Clipped temperature at " + x + ", " + z);
                double cooling = regional - temperature;
                boolean snowBiome = terrain.column(x, z).biome() == Terrain.Biome.SNOWY_MOUNTAINS;
                boolean snowy = terrain.block(x, f.height(), z) == Blocks.SNOW;
                if (x > -800) data.append(',');
                data.append("\n[").append(f.height()).append(',').append(regional)
                    .append(',').append(cooling).append(',').append(temperature)
                    .append(',').append(f.waterLevel()).append(',').append(f.rockExposure())
                    .append(',').append(snowBiome).append(',').append(snowy).append(']');
            }
            data.append(']');
        }
        String template = Files.readString(Path.of("climate.html"));
        if (!template.contains("/*CLIMATE*/ null")) throw new IllegalStateException("Missing marker");
        Files.writeString(Path.of(args[0]), template.replace("/*CLIMATE*/ null", data.append(']').toString()));
    }
}
