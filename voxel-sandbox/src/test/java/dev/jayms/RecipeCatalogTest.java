package dev.jayms;

import static org.junit.jupiter.api.Assertions.*;

import dev.jayms.net.Blocks;
import dev.jayms.net.Crafting;
import dev.jayms.net.Inventory;
import dev.jayms.net.Items;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

class RecipeCatalogTest {
    @Test
    void bothToolTiersKeepTheirOriginalCostsAndBookOrder() {
        var recipes = Crafting.recipes();
        assertEquals(104, recipes.size());
        assertTool(recipes.get(0), 96, Items.WOODEN_PICKAXE, Blocks.PLANKS, 3, 2);
        assertTool(recipes.get(1), 97, Items.WOODEN_SWORD, Blocks.PLANKS, 2, 1);
        assertTool(recipes.get(2), 98, Items.WOODEN_SHOVEL, Blocks.PLANKS, 1, 2);
        assertTool(recipes.get(3), 99, Items.WOODEN_AXE, Blocks.PLANKS, 3, 2);
        assertTool(recipes.get(4), 100, Items.STONE_PICKAXE, Blocks.STONE, 3, 2);
        assertTool(recipes.get(5), 101, Items.STONE_SWORD, Blocks.STONE, 2, 1);
        assertTool(recipes.get(6), 102, Items.STONE_SHOVEL, Blocks.STONE, 1, 2);
        assertTool(recipes.get(7), 103, Items.STONE_AXE, Blocks.STONE, 3, 2);
        assertEquals(88, recipes.get(8).id());
        assertEquals(0, recipes.get(16).id());
    }

    private static void assertTool(
            Crafting.Recipe recipe, int id, int output, int material, int heads, int sticks) {
        assertEquals(id, recipe.id());
        assertEquals(output, recipe.output());
        assertEquals(Map.of(material, heads, Items.STICKS, sticks), recipe.costs(1));
    }

    @Test
    void toolDiagramsMustUseKnownSymbolsAndMatchTheIngredients() {
        var inputs = Map.of(Blocks.STONE, 3, Items.STICKS, 2);
        for (var diagram : List.of(List.of("HHH", " X ", " S "), List.of("HH ", " S ", " S "))) {
            var recipe =
                    new Crafting.Recipe(
                            100, "Pickaxe", inputs, Items.STONE_PICKAXE, 1, "Tools", "", diagram);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> Crafting.validateCatalog(List.of(recipe)));
        }
    }

    @Test
    void rejectedBatchListsEveryShortfallInItemOrderAndLeavesTheSourceIntact() {
        Inventory inventory = new Inventory();
        inventory.add(Blocks.PLANKS, 2);
        inventory.add(Items.STICKS, 1);
        var result = Crafting.prepare(inventory, 96, 2);
        assertFalse(result.accepted());
        assertSame(inventory, result.inventory());
        assertEquals(
                "Missing: " + Items.name(Blocks.PLANKS) + " 4, " + Items.name(Items.STICKS) + " 3.",
                result.message());
        assertEquals(2, inventory.countType(Blocks.PLANKS));
        assertEquals(1, inventory.countType(Items.STICKS));
    }

    @Test
    void addingItemsTopsUpLaterStacksBeforeTakingAnEarlierEmptySlot() {
        Inventory inventory = new Inventory();
        inventory.add(Blocks.STONE, Inventory.STACK - 1);
        inventory.swap(0, 10);
        assertEquals(0, inventory.add(Blocks.STONE, 3));
        assertEquals(Inventory.STACK, inventory.count(10));
        assertEquals(2, inventory.count(0));
    }
}
