package dev.jayms.net;

import dev.jayms.net.city.*;
import dev.jayms.World;
import java.util.List;
import java.util.function.Predicate;
import org.joml.Vector3f;
import java.io.IOException;
import java.nio.file.Path;

/** Adds the optional city simulation and its sidecar to an offline survival world. */
public final class LocalGame extends SurvivalWorld {
    public CitySimulation city;
    private final Path cityFile;
    private BridgeFall fall;

    public LocalGame(Path save, long requestedSeed) throws IOException {
        this(save, requestedSeed, Terrain.CURRENT_VERSION);
    }

    public LocalGame(Path save, long requestedSeed, int generator) throws IOException {
        super(save, requestedSeed, generator);
        if (span().pending()) fall = new BridgeFall(span());
        cityFile = save.resolveSibling(save.getFileName() + ".city");
    }

    public void startGame(GameConfig config, CitySimulation.Ground ground) throws IOException {
        startGame(config, ground, ProductionCatalog.cityGame());
    }

    public void startGame(
            GameConfig config, CitySimulation.Ground ground, ProductionCatalog catalog)
            throws IOException {
        if (config.city() && span().lastId() != 0) throw new IOException("Bridge save belongs to Sandbox");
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

    private boolean ownsSandbox(World world) {
        return city != null && !city.config().city() && world != null && !world.isClosed()
                && world.models() == models && world.terrain().seed == seed && world.terrain().version == generatorVersion;
    }

    /** Run on the game thread, with the same occupied-cell checks used at settlement. */
    public void loadBridge(World world, long id, Vector3f eye, Vector3f aim, Predicate<Protocol.Edit> occupied)
            throws IOException {
        if (!ownsSandbox(world) || occupied == null || eye == null || aim == null)
            throw new IOException("Bridge loads require an offline sandbox");
        if (span().pending() || id <= 0 || id != span().lastId() + 1)
            throw new IOException("Stale or pending bridge load");
        var plan = BridgeFall.inspect(world, id, eye, aim, occupied);
        var staged = new BridgeFall(plan);
        relocate(world, plan);
        fall = staged;
    }

    public enum BridgeState { IDLE, FALLING, BLOCKED, SETTLED }

    public BridgeState tickBridge(World world, float dt, Predicate<Protocol.Edit> occupied) {
        if (fall == null) return BridgeState.IDLE;
        if (!ownsSandbox(world) || occupied == null || !Float.isFinite(dt) || dt <= 0) return BridgeState.BLOCKED;
        try {
            if (!BridgeFall.clear(world, span(), occupied, false)) return BridgeState.BLOCKED;
            boolean landed = fall.advance(dt);
            if (span().ticks() != fall.ticks()) spanProgress(fall.ticks());
            if (!landed) return BridgeState.FALLING;
            relocate(world, new SpanLedger(span().lastId(), List.of(), 0, 0));
            fall = null;
            return BridgeState.SETTLED;
        } catch (IOException unavailable) {
            // Streaming, occupancy or history limits may temporarily prevent a complete batch.
            return BridgeState.BLOCKED;
        }
    }

    public float bridgeDisplacement() { return fall == null ? 0 : fall.displacement(); }

    @Override
    public void save() throws IOException {
        super.save();
        if (city != null) city.save(cityFile);
    }
}
