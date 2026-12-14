import dev.jayms.net.*;
import java.nio.file.*;
import java.util.*;

public class SnowLab {
    public static void main(String[] args) throws Exception {
        Terrain terrain = new Terrain(748291L, Terrain.ALPINE_VERSION);
        int count = 0;
        StringJoiner rows = new StringJoiner(",\n", "[", "]");
        for (int x = -16; x <= 112; x++) {
            var f = terrain.fields(x, -480);
            int h = f.height();
            boolean snow = terrain.block(x, h, -480) == Blocks.SNOW;
            boolean expected = f.ecology().zone() == Geography.Zone.NIVAL && f.water().flow() == 0;
            if (snow != expected || terrain.column(x,-480).height() != h)
                throw new AssertionError("Check V4 surface at X=" + x);
            if (snow) count++;
            rows.add(String.format(Locale.ROOT, "[%d,%d,%.3f,%b,\"%s\"]",
                x, h, f.ecology().snowline(), snow, f.ecology().zone()));
        }
        if (count != 96) throw new AssertionError("Snow reference changed");
        System.out.println(count + " snow surfaces in 129 columns");
        Files.writeString(Path.of(args[0]), Files.readString(Path.of("snow.html")).replace("/*DATA*/", rows.toString()));
    }
}
