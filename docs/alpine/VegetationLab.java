import dev.jayms.net.*;
import java.nio.file.*;
import java.util.*;

public class VegetationLab {
    static final long SEED = 748291L;

    // Mirror Terrain's private candidate hash. Check its predictions against actual blocks below.
    static double value(int x, int z, long salt) {
        long n = SEED ^ (x * 341873128712L) ^ (z * 132897987541L) ^ salt;
        n = (n ^ (n >>> 30)) * 0xbf58476d1ce4e5b9L;
        n = (n ^ (n >>> 27)) * 0x94d049bb133111ebL;
        return ((n ^ (n >>> 31)) >>> 11) * 0x1.0p-53;
    }

    public static void main(String[] args) throws Exception {
        Terrain t = new Terrain(SEED, Terrain.ALPINE_VERSION);
        StringJoiner rows = new StringJoiner(",\n", "[", "]");
        int count = 0, trunks = 0;
        for (int b = -100; b < -4; b++) {
            for (int a = -48; a < 48; a++) {
                int x = a * 12 + 2 + (int)(value(a,b,211) * 8);
                int z = b * 12 + 2 + (int)(value(a,b,277) * 8);
                var f = t.fields(x,z);
                var e = f.ecology();
                double roll = value(a,b,307);
                boolean wood = t.block(x, f.height()+1, z) == Blocks.WOOD;
                String reason = f.waterLevel() >= f.height() ? "Water" : f.settlement() ? "Settlement" :
                    f.rockExposure() ? "Exposed rock" : f.height() >= e.treeline() ? "Above treeline" :
                    f.moisture() <= .29 ? "Too dry" : f.shape().slope() >= 1.2 ? "Too steep" :
                    t.column(x,z).biome() != Terrain.Biome.FOREST ? "Outside forest" : "";
                if (wood != (reason.isEmpty() && roll <= e.treeChance()))
                    throw new AssertionError("Placement mismatch at " + x + "," + z);
                if (wood) trunks++;
                count++;
                rows.add(String.format(Locale.ROOT,"[%d,%d,%d,%.6f,%.6f,%.6f,%.6f,%.6f,%s,%s,\"%s\",%b]",
                    x,z,f.height(),f.shape().dz(),e.sunlight(),f.moisture(),f.shape().slope(),
                    e.treeline(),e.treeChance(),roll,reason,wood));
            }
        }
        if (trunks == 0 || trunks == count) throw new AssertionError("No variation");
        System.out.println(trunks + " trunks in " + count + " cells");
        Files.writeString(Path.of(args[0]), Files.readString(Path.of("vegetation.html")).replace("/*DATA*/", rows.toString()));
    }
}
