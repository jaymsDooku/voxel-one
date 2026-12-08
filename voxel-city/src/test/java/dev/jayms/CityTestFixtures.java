package dev.jayms;

import dev.jayms.net.Protocol;
import dev.jayms.net.Terrain;
import dev.jayms.net.WorldVoxels;
import dev.jayms.net.city.CitySimulation;
import dev.jayms.net.city.GameConfig;
import dev.jayms.net.city.Polygon;
import dev.jayms.net.city.ProductionCatalog;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class CityTestFixtures {
    private CityTestFixtures() {}

    static class Ground implements CitySimulation.Ground {
        final Terrain terrain;
        final WorldVoxels voxels;

        Ground() {
            this(Terrain.CURRENT_VERSION);
        }

        Ground(int generatorVersion) {
            terrain = new Terrain(Terrain.DEFAULT_SEED, generatorVersion);
            voxels = new WorldVoxels(terrain);
        }

        final Map<String, Protocol.Edit> edits = new WorldVoxels.History();
        boolean occupied;

        public int type(int x, int y, int z) {
            return voxels.type(x, y, z);
        }

        public void apply(List<Protocol.Edit> batch) {
            for (var e : batch) {
                assertTrue(e.valid());
                voxels.apply(e);
                WorldVoxels.remember(edits, e);
            }
        }

        public boolean occupied(int x, int y, int z, int w, int d) {
            return occupied;
        }
    }

    static CitySimulation simulation(Ground ground) {
        return new CitySimulation(
                new GameConfig(true, false, 1200, 10),
                ground,
                ground.terrain,
                null,
                ProductionCatalog.toolEra());
    }

    static Polygon box(int x, int z, int w, int d) {
        return new Polygon(
                List.of(
                        new Polygon.Point(x, z),
                        new Polygon.Point(x + w, z),
                        new Polygon.Point(x + w, z + d),
                        new Polygon.Point(x, z + d)));
    }
}
