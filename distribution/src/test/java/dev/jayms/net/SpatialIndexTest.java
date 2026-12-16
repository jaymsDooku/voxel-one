package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.model.ModelLibrary;
import java.util.*;
import org.junit.jupiter.api.Test;

class SpatialIndexTest {
    private final Map<Integer, Protocol.Pose> poses = new TreeMap<>();
    private SpatialIndex index = new SpatialIndex(poses::get);
    private final ModelLibrary models = new ModelLibrary();

    private Protocol.Pose move(int id, float x, float y, float z) {
        var p = new Protocol.Pose(id, x, y, z, 0, 0);
        poses.put(id, p);
        index.track(p);
        return p;
    }

    private static float coordinate(Random random) {
        float face = 16 * (random.nextInt(5) - 2);
        return switch (random.nextInt(5)) {
            case 0 -> face;
            case 1 -> Math.nextDown(face);
            case 2 -> Math.nextUp(face);
            default -> face + random.nextFloat() * 16;
        };
    }

    @Test void regionsMatchExhaustiveScansAndPruneEmptyColumns() {
        index = new SpatialIndex(poses::get,true);
        indexedQueriesMatchExhaustiveScans();
        for (int id:poses.keySet()) index.leave(id);
        index.collected(1);
        assertEquals(0,index.regionCount());
        move(1,-.01f,0,-128);
        move(2,0,0,-128.01f);
        assertEquals(2,index.regionCount());
        assertEquals(Set.of(1,2),index.players(0,0,-128,1));
    }

    @Test void indexedQueriesMatchExhaustiveScans() {
        var random = new Random(0x22707);
        for (int id = 64; id > 0; id--)
            move(id, coordinate(random), coordinate(random), coordinate(random));
        for (int i = 0; i < 5000; i++) {
            var p = move(1 + random.nextInt(64), coordinate(random), coordinate(random), coordinate(random));
            int x = (int) Math.floor(p.x()) - random.nextInt(2);
            int y = (int) Math.floor(p.y()) + random.nextInt(3);
            int z = (int) Math.floor(p.z()) - random.nextInt(2);
            var edit = switch (i % 3) {
                case 0 -> new Protocol.Edit(x, y, z, Blocks.WOOD);
                case 1 -> new Protocol.Edit(x, y, z, Blocks.FLOWER_POT);
                default -> new Protocol.Edit(x, y, z, Blocks.WOOD, 2,
                        random.nextInt(4), random.nextInt(4), random.nextInt(4));
            };
            assertEquals(poses.values().stream().anyMatch(q -> SpatialIndex.overlaps(q, edit, models)),
                    index.occupied(edit, models), "edit " + i);

            int width = 1 + random.nextInt(48), depth = 1 + random.nextInt(48);
            assertEquals(poses.values().stream().anyMatch(q ->
                    q.x() + .3 > x && q.x() - .3 < x + width
                            && q.y() + 1.8 > y && q.y() < y + 7
                            && q.z() + .3 > z && q.z() - .3 < z + depth),
                    index.occupied(x, y, z, width, depth), "city " + i);

            var d = new ItemDrop(1, Blocks.WOOD, 1,
                    p.x() + random.nextFloat() * 5 - 2.5f,
                    p.y() + random.nextFloat() * 5 - 1.8f,
                    p.z() + random.nextFloat() * 5 - 2.5f);
            index.track(d);
            var pickups = index.new Pickups();
            float after = i % 2 == 0 ? d.y() - .3f : d.y();
            var fallen = new ItemDrop(1, Blocks.WOOD, 1, d.x(), after, d.z());
            var expected = poses.values().stream().filter(q -> {
                double dx = d.x() - q.x(), dy = after - q.y() - .7, dz = d.z() - q.z();
                return dx * dx + dy * dy + dz * dz <= 4;
            }).map(Protocol.Pose::id).toList();
            var actual = new ArrayList<Integer>();
            // A full inventory makes transfer visit every eligible player.
            var full = new Inventory();
            full.add(Blocks.WOOD, Inventory.SIZE * Inventory.STACK);
            assertNull(pickups.transfer(fallen, id -> {
                actual.add(id);
                return full;
            }));
            assertEquals(expected, actual, "drop " + i);
            index.track(fallen);
        }
    }

    @Test void partialTransferHasOneOwnerAndRemainderSurvivesUntilNextTick() {
        move(2, -16, 15, 16);
        move(1, -16, 15, 16);
        var first = new Inventory();
        var second = new Inventory();
        int capacity = Inventory.SIZE * Inventory.STACK;
        first.add(Blocks.WOOD, capacity - 1);
        index.track(new ItemDrop(3, Blocks.WOOD, 5, -16, 16, 16));
        var fallen = new ItemDrop(3, Blocks.WOOD, 5, -16, 15.7f, 16);
        var pickup = index.new Pickups().transfer(fallen, id -> id == 1 ? first : second);
        assertEquals(new SpatialIndex.Pickup(1, 4), pickup);
        assertEquals(capacity, first.countType(Blocks.WOOD));
        assertEquals(0, second.countType(Blocks.WOOD));
        var rest = new ItemDrop(3, Blocks.WOOD, pickup.remaining(), -16, 15.7f, 16);
        index.track(rest);
        assertEquals(new SpatialIndex.Pickup(2, 0),
                index.new Pickups().transfer(rest, id -> id == 1 ? first : second));
        assertEquals(4, second.countType(Blocks.WOOD));
        index.collected(3);
        assertNull(index.new Pickups().transfer(rest, id -> fail("collected")));
    }

    @Test void exactRadiusMovementRespawnAndLeave() {
        move(1, -16, 0, 16);
        var d = new ItemDrop(1, Blocks.WOOD, 1, -18, .7f, 16);
        index.track(d);
        assertEquals(new SpatialIndex.Pickup(1, 0), index.new Pickups().transfer(d, id -> new Inventory()));
        move(1, Math.nextUp(-16f), 0, 16);
        assertNull(index.new Pickups().transfer(d, id -> new Inventory()));
        move(1, 512, 100, -512);
        assertFalse(index.occupied(-16, 0, 16, 1, 1));
        assertTrue(index.occupied(512, 100, -512, 1, 1));
        move(1, 0, 0, 0);
        assertTrue(index.occupied(0, 0, 0, 1, 1));
        index.leave(1);
        poses.clear();
        assertFalse(index.occupied(0, 0, 0, 1, 1));
        assertFalse(index.occupied(512, 100, -512, 1, 1));
        assertFalse(index.occupied(-16, 0, 16, 1, 1));
    }
}
