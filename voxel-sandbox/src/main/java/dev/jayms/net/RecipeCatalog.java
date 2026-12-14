package dev.jayms.net;

import dev.jayms.net.Crafting.Recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Built-in recipes in book order. Recipe IDs are part of the multiplayer protocol. */
final class RecipeCatalog {
    private RecipeCatalog() {}

    static List<Recipe> create() {
        List<Recipe> recipes = new ArrayList<>();
        addTools(recipes);
        addGoods(recipes);
        addMaterialRecipes(recipes);
        return List.copyOf(recipes);
    }

    private static void addTools(List<Recipe> recipes) {
        // H is a head material, S is a stick. The same shape works for either material.
        var pickaxe = List.of("HHH", " S ", " S ");
        var sword = List.of(" H ", " H ", " S ");
        var shovel = List.of(" H ", " S ", " S ");
        var axe = List.of("HH ", "HS ", " S ");

        recipes.add(tool(96, Items.WOODEN_PICKAXE, pickaxe));
        recipes.add(tool(97, Items.WOODEN_SWORD, sword));
        recipes.add(tool(98, Items.WOODEN_SHOVEL, shovel));
        recipes.add(tool(99, Items.WOODEN_AXE, axe));
        recipes.add(tool(100, Items.STONE_PICKAXE, pickaxe));
        recipes.add(tool(101, Items.STONE_SWORD, sword));
        recipes.add(tool(102, Items.STONE_SHOVEL, shovel));
        recipes.add(tool(103, Items.STONE_AXE, axe));
    }

    private static Recipe tool(int id, int output, List<String> diagram) {
        return new Recipe(
                id,
                Items.name(output),
                toolCosts(output, diagram),
                output,
                1,
                "Tools",
                "",
                diagram);
    }

    static Map<Integer, Integer> toolCosts(int output, List<String> diagram) {
        if (!Items.tool(output) || diagram.size() != 3)
            throw new IllegalArgumentException("Invalid diagram");
        int heads = 0;
        int sticks = 0;
        for (String row : diagram) {
            if (row.length() != 3) throw new IllegalArgumentException("Invalid diagram");
            for (int column = 0; column < 3; column++) {
                switch (row.charAt(column)) {
                    case 'H' -> heads++;
                    case 'S' -> sticks++;
                    case ' ' -> {}
                    default -> throw new IllegalArgumentException("Invalid diagram");
                }
            }
        }
        int material = output >= Items.STONE_PICKAXE ? Blocks.STONE : Blocks.PLANKS;
        return Map.of(material, heads, Items.STICKS, sticks);
    }

    private static void addGoods(List<Recipe> recipes) {
        recipes.add(
                new Recipe(
                        88,
                        "Saw planks",
                        Map.of(Blocks.WOOD, 1),
                        Blocks.PLANKS,
                        4,
                        "Materials",
                        "",
                        List.of()));
        recipes.add(new Recipe(89, "Make bricks", Map.of(Blocks.STONE, 4), Blocks.BRICKS, 4));
        recipes.add(new Recipe(90, "Make glass", Map.of(Blocks.SAND, 4), Blocks.GLASS, 4));
        recipes.add(
                new Recipe(
                        91,
                        "Grow grass",
                        Map.of(Blocks.DIRT, 1, Blocks.LEAVES, 1),
                        Blocks.GRASS,
                        1));
        recipes.add(new Recipe(92, "Compost grass", Map.of(Blocks.GRASS, 1), Blocks.DIRT, 1));
        recipes.add(
                new Recipe(
                        93,
                        "Flower pot",
                        Map.of(Blocks.SAND, 3, Blocks.DIRT, 1, Blocks.LEAVES, 1),
                        Blocks.FLOWER_POT,
                        1));
        recipes.add(
                new Recipe(
                        94, "LED light", Map.of(Blocks.GLASS, 1, Blocks.STONE, 1), Blocks.LED, 1));
        recipes.add(new Recipe(95, "Make sticks", Map.of(Blocks.PLANKS, 2), Items.STICKS, 4));
    }

    private static void addMaterialRecipes(List<Recipe> recipes) {
        // Each material reserves eight consecutive IDs for four cut/join pairs.
        addCuts(recipes, 0, Blocks.GRASS);
        addCuts(recipes, 8, Blocks.DIRT);
        addCuts(recipes, 16, Blocks.STONE);
        addCuts(recipes, 24, Blocks.SAND);
        addCuts(recipes, 32, Blocks.SNOW);
        addCuts(recipes, 40, Blocks.WOOD);
        addCuts(recipes, 48, Blocks.LEAVES);
        addCuts(recipes, 56, Blocks.PLANKS);
        addCuts(recipes, 64, Blocks.BRICKS);
        addCuts(recipes, 72, Blocks.GLASS);
        addCuts(recipes, 80, Blocks.LED);
    }

    private static void addCuts(List<Recipe> recipes, int firstId, int material) {
        String group = Items.name(material);
        for (int depth = 1; depth <= 4; depth++) {
            int parent = Blocks.piece(material, depth - 1);
            int child = Blocks.piece(material, depth);
            int cutId = firstId + (depth - 1) * 2;
            recipes.add(
                    new Recipe(
                            cutId,
                            "Cut " + Items.name(parent),
                            Map.of(parent, 1),
                            child,
                            8,
                            Items.category(child),
                            group,
                            List.of()));
            recipes.add(
                    new Recipe(
                            cutId + 1,
                            "Join " + Items.name(child),
                            Map.of(child, 8),
                            parent,
                            1,
                            Items.category(parent),
                            group,
                            List.of()));
        }
    }
}
