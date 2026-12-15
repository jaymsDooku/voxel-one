package dev.jayms.physics;

import dev.jayms.World;
import dev.jayms.net.Blocks;
import dev.jayms.net.model.*;
import java.io.StringReader;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static dev.jayms.physics.PhysicalMaterials.DEFAULTS;
import static org.junit.jupiter.api.Assertions.*;

class PhysicalMaterialsTest {
    private static final VoxelStructures.Cell CELL = new VoxelStructures.Cell(0, 1, 0);

    private static PhysicalMaterials overrides(String text) throws Exception {
        return PhysicalMaterials.withOverrides(new StringReader(text));
    }

    @Test void legacyDefaultsAndOverrides() throws Exception {
        var models = new ModelLibrary();
        var wood = DEFAULTS.resolve(Blocks.WOOD, models);
        assertEquals(wood, DEFAULTS.resolve(Blocks.PLANKS, models));
        assertEquals(600, wood.massKg());
        assertEquals(1700, wood.material().specificHeatJPerKgK());
        assertEquals(.12f, wood.material().moisture());
        assertEquals(2600, DEFAULTS.resolve(Blocks.STONE, models).massKg());
        assertEquals(1000, DEFAULTS.resolve(Blocks.GRASS, models).massKg());
        var local = overrides("""
                fallback=stone
                material.stone.density=2300 kg/m3
                material.stone.specificHeat=870 J/(kg*K)
                material.stone.moisture=0.04
                """);
        var grass = local.resolve(Blocks.GRASS, models);
        assertEquals(2300, grass.massKg());
        assertEquals(870, grass.material().specificHeatJPerKgK());
        assertEquals(.04f, grass.material().moisture());
        assertEquals(.8f, grass.material().friction());
        assertEquals(2600, DEFAULTS.resolve(Blocks.STONE, models).massKg());
        assertEquals(1000f / 4096, DEFAULTS.resolve(Blocks.piece(Blocks.GRANITE, 4), models).massKg());
    }

    @Test void malformedOverridesFailBeforeUse() {
        for (String bad : new String[]{
                "material.stone.density=0 kg/m3", "material.stone.density=1 g/cm3",
                "material.stone.strength=3 MPa", "material.stone.strength=-1 Pa",
                "material.stone.specificHeat=Infinity J/(kg*K)", "material.stone.specificHeat=100 J/K",
                "material.stone.moisture=-0.01", "material.stone.friction=NaN",
                "material.stone.restitution=1.01", "material.stone.grip=1",
                "material.incomplete.moisture=1", "block.3=timber\nblock.3=brick",
                "block.185=brick", "block.9=brick", "block.999=brick", "block.3=missing",
                "model.short=brick", "fallback=missing", "broken", "unknown=1"})
            assertThrows(IllegalArgumentException.class, () -> overrides(bad), bad);
    }

    @Test void pieceDebrisUsesOccupiedVolume() throws Exception {
        try (var world = new World()) {
            var physics = new PhysicsWorld();
            var scene = new Destruction(world, physics);
            int piece = Blocks.piece(Blocks.WOOD, 1);
            scene.place(CELL, piece, false);
            assertEquals(512, world.cell(0, 1, 0).occupied());
            assertEquals(.25f, physics.bodies.get(0).halfSize.x);
            assertEquals(1, scene.detach());
            var debris = physics.bodies.get(0);
            assertEquals(piece, debris.material);
            assertEquals(75, 1 / debris.inverseMass, .001);
            assertEquals(.245f, debris.halfSize.x);
        }
    }

    static ModelDefinition halfModel() {
        var tree = new SparseVoxelOctree(8);
        tree.fill(0, 0, 0, 4, 8, 8, 0xff112233);
        return new ModelDefinition("Panel", tree);
    }

    @Test void modelAssignmentFollowsFingerprintAcrossWorlds() throws Exception {
        var model = halfModel();
        var local = overrides("model." + model.fingerprint() + "=timber");
        for (boolean shifted : new boolean[]{false, true}) {
            try (var world = new World()) {
                var library = world.models();
                if (shifted) library.register(new ModelDefinition("Other", model.voxels()), "builder");
                int id = library.register(model, "builder").id();
                assertEquals(500, DEFAULTS.resolve(id, library).massKg());
                var physics = new PhysicsWorld();
                var scene = new Destruction(world, physics, local);
                scene.place(CELL, id, false);
                assertEquals(1, scene.detach());
                assertEquals(300, 1 / physics.bodies.get(0).inverseMass, .001);
                assertEquals(id, physics.bodies.get(0).material);
            }
        }
    }

    private record Result(float mass, float slideSpeed, int failed) {}

    private Result scenario(String assignment) throws Exception {
        var materials = overrides("block." + Blocks.PLANKS + "=" + assignment);
        try (var world = new World()) {
            var physics = new PhysicsWorld();
            var scene = new Destruction(world, physics, materials);
            scene.place(CELL, Blocks.PLANKS, false);
            var fixed = physics.bodies.get(0);
            assertEquals(0, fixed.inverseMass);
            assertEquals(1, scene.detach());
            var debris = physics.bodies.get(0);
            assertEquals(fixed.friction, debris.friction);
            assertEquals(fixed.restitution, debris.restitution);
            debris.velocity.x = 6;
            physics.bodies.add(new RigidBody(new Vector3f(0, .5f, 0), new Vector3f(8, .5f, 8), 0));
            for (int i = 0; i < 20; i++) physics.step(1f / 120);
            scene.place(new VoxelStructures.Cell(0, 0, 0), Blocks.STONE, true);
            scene.place(CELL, Blocks.PLANKS, false);
            return new Result(1 / debris.inverseMass, debris.velocity.x, scene.stressFracture(50_000_000));
        }
    }

    @Test void swapMaterialWithoutChangingGeometry() throws Exception {
        var timber = scenario("timber");
        var stone = scenario("stone");
        System.out.println("Timber " + timber + ", stone " + stone);
        assertEquals(600, timber.mass, .001);
        assertEquals(2600, stone.mass, .001);
        assertTrue(stone.slideSpeed < timber.slideSpeed && timber.slideSpeed < 6);
        assertEquals(1, timber.failed);
        assertEquals(0, stone.failed);
    }
}
