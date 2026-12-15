package dev.jayms.physics;

import dev.jayms.net.Blocks;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Immutable, scene-local assignments. Model IDs are local to each world. */
public final class PhysicalMaterials {
    public record Material(String name, float densityKgM3, float friction, float restitution,
                           float strengthPa, float specificHeatJPerKgK, float moisture,
                           float compressionPa, float tensionPa, float shearPa, float bendingPa) {
        public Material(String name, float densityKgM3, float friction, float restitution,
                        float strengthPa, float specificHeatJPerKgK, float moisture) {
            this(name, densityKgM3, friction, restitution, strengthPa, specificHeatJPerKgK, moisture,
                    strengthPa, strengthPa, strengthPa, strengthPa);
        }

        public Material {
            range("density", densityKgM3, .001f, 100_000);
            range("friction", friction, 0, 1);
            range("restitution", restitution, 0, 1);
            range("strength", strengthPa, 1, 1e12f);
            range("compression", compressionPa, 1, 1e12f);
            range("tension", tensionPa, 1, 1e12f);
            range("shear", shearPa, 1, 1e12f);
            range("bending", bendingPa, 1, 1e12f);
            range("specificHeat", specificHeatJPerKgK, 1, 100_000);
            range("moisture", moisture, 0, 1);
        }

        private static void range(String field, float value, float min, float max) {
            if (!(value >= min && value <= max))
                throw new IllegalArgumentException(field + " must be in [" + min + ", " + max + "]");
        }

        public boolean failsAt(float stressPa) {
            range("stress", stressPa, 0, Float.MAX_VALUE);
            return stressPa > strengthPa;
        }
    }

    public record Solid(Material material, float volumeM3) {
        public Solid {
            if (!(volumeM3 > 0 && volumeM3 <= 1))
                throw new IllegalArgumentException("Expected occupied volume in (0, 1]");
        }

        public float massKg() { return volumeM3 * material.densityKgM3(); }
    }

    private static final Map<String, String> BUNDLED = bundled();
    public static final PhysicalMaterials DEFAULTS = new PhysicalMaterials(BUNDLED);

    private final Map<Integer, Material> blocks;
    private final Map<String, Material> models;
    private final Material fallback;

    private static Map<String, String> bundled() {
        var stream = PhysicalMaterials.class.getResourceAsStream("materials.conf");
        if (stream == null) throw new IllegalStateException("Missing materials.conf");
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return Map.copyOf(parse(reader));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Overlay individual keys on the bundled defaults. The caller owns the reader. */
    public static PhysicalMaterials withOverrides(Reader reader) throws IOException {
        var merged = new TreeMap<>(BUNDLED);
        merged.putAll(parse(reader));
        return new PhysicalMaterials(merged);
    }

    private static Map<String, String> parse(Reader reader) throws IOException {
        var result = new HashMap<String, String>();
        var lines = new BufferedReader(reader);
        for (String line; (line = lines.readLine()) != null;) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int split = line.indexOf('=');
            if (split < 1) throw new IllegalArgumentException("Expected key=value");
            String key = line.substring(0, split).strip();
            String value = line.substring(split + 1).strip();
            if (result.put(key, value) != null) throw new IllegalArgumentException("Duplicate " + key);
        }
        return result;
    }

    private PhysicalMaterials(Map<String, String> entries) {
        var fields = new TreeMap<String, Map<String, String>>();
        for (var entry : entries.entrySet()) {
            String key = entry.getKey();
            if (key.matches("material\\.[a-z][a-z0-9_]*\\.[a-zA-Z]+")) {
                var parts = key.split("\\.");
                fields.computeIfAbsent(parts[1], ignored -> new TreeMap<>()).put(parts[2], entry.getValue());
            } else if (!key.equals("fallback") && !key.matches("block\\.[1-9][0-9]{0,2}")
                    && !key.matches("model\\.[a-f0-9]{64}")) {
                throw new IllegalArgumentException("Unknown key " + key);
            }
        }
        var materials = new HashMap<String, Material>();
        fields.forEach((name, values) -> {
            float strength = number(values, "strength", "Pa");
            materials.put(name, new Material(name, number(values, "density", "kg/m3"),
                    number(values, "friction", ""), number(values, "restitution", ""),
                    strength, number(values, "specificHeat", "J/(kg*K)"),
                    number(values, "moisture", ""), limit(values, "compression", strength),
                    limit(values, "tension", strength), limit(values, "shear", strength),
                    limit(values, "bending", strength)));
            if (!values.isEmpty()) throw new IllegalArgumentException("Unknown properties of " + name + values.keySet());
        });

        var blockMap = new HashMap<Integer, Material>();
        var modelMap = new HashMap<String, Material>();
        fallback = require(materials, entries.get("fallback"));
        entries.forEach((key, value) -> {
            if (key.startsWith("block.")) {
                int id = Integer.parseInt(key.substring(6));
                if (!Blocks.valid(id) || Blocks.isPiece(id) || Blocks.isModel(id) || id == Blocks.WATER)
                    throw new IllegalArgumentException("Expected solid base block ID for " + key);
                blockMap.put(id, require(materials, value));
            } else if (key.startsWith("model.")) {
                modelMap.put(key.substring(6), require(materials, value));
            }
        });
        blocks = Map.copyOf(blockMap);
        models = Map.copyOf(modelMap);
    }

    private static Material require(Map<String, Material> materials, String name) {
        var material = materials.get(name);
        if (material == null) throw new IllegalArgumentException("Unknown material " + name);
        return material;
    }

    private static float limit(Map<String, String> values, String key, float fallback) {
        return values.containsKey(key) ? number(values, key, "Pa") : fallback;
    }

    private static float number(Map<String, String> values, String field, String unit) {
        String value = values.remove(field);
        if (value == null) throw new IllegalArgumentException("Missing " + field);
        String[] parts = value.split("\\s+", 2);
        if (!unit.equals(parts.length == 2 ? parts[1] : ""))
            throw new IllegalArgumentException("Wrong units for " + field);
        return Float.parseFloat(parts[0]);
    }

    public Solid resolve(int type, ModelLibrary library) {
        if (!Blocks.valid(type) || type == Blocks.AIR || type == Blocks.WATER)
            throw new IllegalArgumentException("Structural material required");
        if (Blocks.isModel(type)) {
            var entry = library.get(type);
            if (entry == null) throw new IllegalArgumentException("Unknown model " + type);
            var definition = entry.definition();
            var tree = definition.voxels();
            int n = tree.size();
            var material = models.isEmpty() ? fallback : models.getOrDefault(definition.fingerprint(), fallback);
            return new Solid(material, (float) tree.occupied() / (n * n * n));
        }
        return new Solid(blocks.getOrDefault(Blocks.material(type), fallback), 1f / (1 << (3 * Blocks.depth(type))));
    }
}
