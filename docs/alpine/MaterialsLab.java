import dev.jayms.net.*;
import java.nio.file.*;
import java.util.*;

public class MaterialsLab {
    public static void main(String[] args) throws Exception {
        Terrain terrain = new Terrain(748291L, Terrain.ALPINE_VERSION);
        StringJoiner rows = new StringJoiner(",\n", "[", "]");
        int[] counts = new int[6];
        for (int z = -608; z < -576; z++) {
            for (int x = -96; x < -64; x++) {
                int h = terrain.surfaceHeight(x, z);
                int b = terrain.block(x, h, z);
                var zone = terrain.fields(x, z).ecology().zone();
                if (h != terrain.column(x, z).height() ||
                        (b == Blocks.GRASS && zone != Geography.Zone.MEADOW))
                    throw new AssertionError("Check surface at " + x + ", " + z);
                counts[b]++;
                rows.add("[" + b + "," + h + ",\"" + zone + "\"]");
            }
        }
        if (!Arrays.equals(counts, new int[]{0, 200, 0, 323, 7, 494}))
            throw new AssertionError(Arrays.toString(counts));
        System.out.println("200 grass, 323 stone, 7 sand, 494 snow");
        Files.writeString(Path.of(args[0]), Files.readString(Path.of("materials.html"))
                .replace("/*DATA*/", rows.toString()));
    }
}
