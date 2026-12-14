package dev.jayms.net;

import dev.jayms.net.city.*;
import java.io.IOException;
import java.nio.file.Path;

/** Adds the optional city simulation and its sidecar to an offline survival world. */
public final class LocalGame extends SurvivalWorld {
    public CitySimulation city;
    private final Path cityFile;

    public LocalGame(Path save, long requestedSeed) throws IOException {
        this(save, requestedSeed, Terrain.CURRENT_VERSION);
    }

    public LocalGame(Path save, long requestedSeed, int generator) throws IOException {
        super(save, requestedSeed, generator);
        cityFile = save.resolveSibling(save.getFileName() + ".city");
    }

    public void startGame(GameConfig config, CitySimulation.Ground ground) throws IOException {
        startGame(config, ground, ProductionCatalog.cityGame());
    }

    public void startGame(
            GameConfig config, CitySimulation.Ground ground, ProductionCatalog catalog)
            throws IOException {
        var stored = CitySimulation.load(cityFile);
        validateGame(stored, config);
        city =
                new CitySimulation(
                        stored == null ? config : stored.config(),
                        ground,
                        new Terrain(seed, generatorVersion),
                        stored,
                        catalog);
        city.loadHistory(cityFile);
        city.collectHistory();
    }

    /** Reject a cross-game path before any world edits or saves. Legacy sandbox saves have no sidecar. */
    public static void validateGame(Path save, GameConfig config) throws IOException {
        validateGame(CitySimulation.load(save.resolveSibling(save.getFileName() + ".city")), config);
    }

    private static void validateGame(CityFrame stored, GameConfig config) throws IOException {
        if (stored != null && stored.config().city() != config.city())
            throw new IOException("World belongs to " + (stored.config().city() ? "Voxel City One" : "Voxel Sandbox")
                    + "; select that game or use a different --world path.");
    }

    @Override
    public void save() throws IOException {
        super.save();
        if (city != null) city.save(cityFile);
    }
}
