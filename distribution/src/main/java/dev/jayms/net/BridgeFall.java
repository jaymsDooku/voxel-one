package dev.jayms.net;

import dev.jayms.BlockRaycaster;
import dev.jayms.World;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.physics.*;
import dev.jayms.physics.VoxelStructures.Cell;
import java.io.IOException;
import java.util.*;
import java.util.function.Predicate;
import org.joml.Vector3f;

/** One isolated straight deck with a level landing. All world writes belong to the caller. */
final class BridgeFall {
    private static final float DT = 1f / 120;
    private final PhysicsWorld physics = new PhysicsWorld();
    private final RigidBody deck;
    private int ticks;
    private float elapsed;
    private boolean landed;

    static SpanLedger inspect(BlockRaycaster.View world, long id, Vector3f eye, Vector3f aim, Predicate<Edit> occupied)
            throws IOException {
        var hit = BlockRaycaster.cast(world, eye, aim, 6);
        return inspect(world, id, hit, occupied);
    }

    static SpanLedger inspect(BlockRaycaster.View world, long id, dev.jayms.BlockHit hit, Predicate<Edit> occupied)
            throws IOException {
        if (hit == null || hit.depth() != 0 || !SpanLedger.timber(block(world, hit.x(), hit.y(), hit.z())))
            throw new IOException("Aim at a timber bridge within six blocks");
        int x = hit.x(), y = hit.y(), z = hit.z();
        boolean alongX = SpanLedger.timber(block(world, x - 1, y, z)) || SpanLedger.timber(block(world, x + 1, y, z));
        int dx = alongX ? 1 : 0, dz = alongX ? 0 : 1;
        for (int n = 0; SpanLedger.timber(block(world, x - dx, y, z - dz)); n++) {
            if (n >= SpanLedger.MAX_LENGTH) throw new IOException("Bridge too long");
            x -= dx;
            z -= dz;
        }
        if (block(world, x - dx, y, z - dz) != Blocks.STONE) throw new IOException("Missing stone abutment");
        var cells = new ArrayList<Edit>();
        while (SpanLedger.timber(block(world, x, y, z))) {
            if (cells.size() == SpanLedger.MAX_LENGTH) throw new IOException("Bridge too long");
            if (block(world, x, y + 1, z) != Blocks.AIR || block(world, x - dz, y, z - dx) != Blocks.AIR
                    || block(world, x + dz, y, z + dx) != Blocks.AIR)
                throw new IOException("Deck must be one block wide and clear");
            cells.add(new Edit(x, y, z, block(world, x, y, z)));
            x += dx;
            z += dz;
        }
        if (cells.size() < 3 || block(world, x, y, z) != Blocks.STONE)
            throw new IOException("Need 3-15 timber blocks between stone abutments");
        var first = cells.get(0);
        int fall = 0;
        while (block(world, first.x(), y - fall - 1, first.z()) == Blocks.AIR) {
            if (++fall > SpanLedger.MAX_FALL) throw new IOException("Landing too far below deck");
        }
        if (fall == 0) throw new IOException("Deck has no clearance");
        var span = new SpanLedger(id, cells, fall, 0);
        if (!clear(world, span, occupied, true)) throw new IOException("Need a clear drop to level solid ground");
        return span;
    }

    private static int block(BlockRaycaster.View world, int x, int y, int z) throws IOException {
        if (!world.isLoaded(x, y, z) || !new Edit(x, y, z, 0).validFor(world.terrain().version))
            throw new IOException("Bridge area unavailable");
        return world.getBlock(x, y, z);
    }

    static boolean clear(BlockRaycaster.View world, SpanLedger span, Predicate<Edit> occupied, boolean before) throws IOException {
        for (var e : span.sources()) {
            for (int d = 0; d <= span.fall(); d++) {
                var check = new Edit(e.x(), e.y() - d, e.z(), e.type());
                int expected = d == 0 && before ? e.type() : Blocks.AIR;
                if (block(world, check.x(), check.y(), check.z()) != expected || occupied.test(check)) return false;
            }
            int floor = block(world, e.x(), e.y() - span.fall() - 1, e.z());
            if (!Blocks.valid(floor) || Blocks.isModel(floor) || Blocks.isPiece(floor)
                    || floor == Blocks.AIR || floor == Blocks.WATER) return false;
        }
        return true;
    }

    BridgeFall(SpanLedger span) throws IOException {
        var cells = span.sources();
        var first = cells.get(0);
        int dx = cells.get(1).x() - first.x(), dz = cells.get(1).z() - first.z();
        // Local coordinates avoid precision loss at distant terrain coordinates.
        // Only the scratch world is ever edited by Destruction.
        try (var scratch = new World()) {
            var scene = new Destruction(scratch, physics);
            var left = new Cell(0, 1, 0);
            var right = new Cell(dx * (cells.size() + 1), 1, dz * (cells.size() + 1));
            scene.place(left, Blocks.STONE, true);
            scene.place(right, Blocks.STONE, true);
            var timber = new ArrayList<Cell>();
            for (int i = 0; i < cells.size(); i++) {
                var c = new Cell(dx * (i + 1), 1, dz * (i + 1));
                scene.place(c, cells.get(i).type(), false);
                timber.add(c);
            }
            // Two simultaneous proof loads break the deck seats. Keep the
            // failed timbers with the unsupported interior in the material ledger.
            var seats = Set.of(timber.get(0), timber.get(timber.size() - 1));
            var force = new Vector3f(0, -8_000_000, 0);
            var report = scene.analyzeLoads(Map.of(timber.get(0), force, timber.get(timber.size() - 1), force));
            for (var seat : seats)
                if (report.demands().stream().noneMatch(d -> d.cell().equals(seat) && d.utilization() > 1))
                    throw new IOException("Bridge withstood load");
            scene.destroy(left);
            if (scene.destroy(right) != cells.size() || physics.bodies.size() != 1)
                throw new IOException("Deck not detached");
            deck = physics.bodies.get(0);
        } catch (Exception e) {
            throw new IOException("Cannot reconstruct bridge", e);
        }
        // Straight, level span: lock rotation and stop at first floor contact.
        deck.inverseInertia.zero();
        var floor = new Vector3f(deck.position.x, .5f - span.fall(), deck.position.z);
        physics.bodies.add(new RigidBody(floor, new Vector3f(cells.size(), .5f, cells.size()), 0));
        while (ticks < span.ticks() && !landed) step();
        if (ticks != span.ticks()) throw new IOException("Invalid bridge tick");
    }

    private void step() {
        physics.step(DT);
        ticks++;
        landed = deck.velocity.y >= 0;
    }

    boolean advance(float dt) {
        elapsed += Math.min(.1f, dt);
        while (!landed && elapsed >= DT && ticks < SpanLedger.MAX_TICKS) {
            elapsed -= DT;
            step();
        }
        return landed;
    }

    int ticks() { return ticks; }
    boolean landed() { return landed; }
    float speed() { return deck.velocity.y; }
    float displacement() { return deck.position.y - 1.5f; }
}
