package dev.jayms.net;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Recipe lookup and inventory transactions shared by offline and multiplayer crafting. */
public final class Crafting {
    public static final int MAX_BATCH = 64, MAX_DROPS = 100000;
    public static final List<String> CATEGORIES =
            List.of("All", "Tools", "Materials", "Building", "Decorations", "Lighting");
    private static final String INVALID_BATCH = "Batch quantity must be 1-" + MAX_BATCH + ".";
    private static final List<Recipe> RECIPES = RecipeCatalog.create();
    private static final Map<Integer, Recipe> BY_ID;
    private static final Map<Integer, String> SEARCH;

    static {
        validateCatalog(RECIPES);
        BY_ID =
                RECIPES.stream()
                        .collect(Collectors.toUnmodifiableMap(Recipe::id, Function.identity()));
        SEARCH =
                RECIPES.stream()
                        .collect(Collectors.toUnmodifiableMap(Recipe::id, Crafting::searchText));
    }

    private Crafting() {}

    public record Recipe(
            int id,
            String name,
            Map<Integer, Integer> inputs,
            int output,
            int count,
            String category,
            String group,
            List<String> diagram) {
        public Recipe {
            // Stable ingredient order for both the book and rejection messages.
            inputs = Collections.unmodifiableMap(new TreeMap<>(inputs));
            diagram = List.copyOf(diagram);
        }

        public Recipe(int id, String name, Map<Integer, Integer> inputs, int output, int count) {
            this(id, name, inputs, output, count, Items.category(output), "", List.of());
        }

        public Map<Integer, Integer> costs(int quantity) {
            if (!validQuantity(quantity)) throw new IllegalArgumentException(INVALID_BATCH);
            if (quantity == 1) return inputs;
            Map<Integer, Integer> result = new TreeMap<>();
            inputs.forEach(
                    (item, amount) -> result.put(item, Math.multiplyExact(amount, quantity)));
            return Collections.unmodifiableMap(result);
        }

        public int maximum(Inventory inventory) {
            int batches = MAX_BATCH;
            for (var ingredient : inputs.entrySet()) {
                int available = inventory.countType(ingredient.getKey());
                batches = Math.min(batches, available / ingredient.getValue());
            }
            return batches;
        }

        public boolean available(Inventory inventory) {
            return maximum(inventory) > 0;
        }

        public String ingredients(Inventory inventory) {
            return ingredients(inventory, 1);
        }

        public String ingredients(Inventory inventory, int quantity) {
            StringJoiner summary = new StringJoiner(" | ");
            costs(quantity)
                    .forEach(
                            (item, required) ->
                                    summary.add(
                                            Items.name(item)
                                                    + " "
                                                    + inventory.countType(item)
                                                    + "/"
                                                    + required));
            return summary.toString();
        }

        public String missing(Inventory inventory, int quantity) {
            return missingIngredients(inventory, costs(quantity));
        }

        public String variant() {
            if (!Items.tool(output)) return Items.name(Blocks.material(output));
            return output >= Items.STONE_PICKAXE ? "Stone head" : "Wooden head";
        }
    }

    public record Result(
            boolean accepted, Inventory inventory, int output, int excess, String message) {}

    public static void validateCatalog(Collection<Recipe> recipes) {
        Set<Integer> ids = new HashSet<>();
        for (Recipe recipe : recipes) {
            if (recipe.id() < 0
                    || !ids.add(recipe.id())
                    || recipe.name() == null
                    || recipe.name().isBlank()
                    || !validStack(recipe.output(), recipe.count())
                    || recipe.inputs().isEmpty()) {
                throw new IllegalArgumentException("Invalid or duplicate recipe");
            }
            if (!CATEGORIES.contains(recipe.category()) || recipe.group() == null) {
                throw new IllegalArgumentException("Invalid recipe metadata");
            }
            // Reject overflow at catalog load, even for the largest permitted batch.
            Math.multiplyExact(recipe.count(), MAX_BATCH);
            for (var ingredient : recipe.inputs().entrySet()) {
                if (!validStack(ingredient.getKey(), ingredient.getValue()))
                    throw new IllegalArgumentException("Invalid ingredient");
                Math.multiplyExact(ingredient.getValue(), MAX_BATCH);
            }
            if (!recipe.diagram().isEmpty()) {
                var costs = RecipeCatalog.toolCosts(recipe.output(), recipe.diagram());
                if (recipe.inputs().size() != costs.size())
                    throw new IllegalArgumentException("Diagram costs disagree");
                for (var cost : costs.entrySet()) {
                    int supplied = recipe.inputs().getOrDefault(cost.getKey(), 0);
                    if (supplied != cost.getValue())
                        throw new IllegalArgumentException("Diagram costs disagree");
                }
            }
        }
    }

    private static boolean validStack(int type, int count) {
        return type != Blocks.AIR && Items.valid(type) && count > 0;
    }

    private static boolean validQuantity(int quantity) {
        return quantity >= 1 && quantity <= MAX_BATCH;
    }

    public static List<Recipe> recipes() {
        return RECIPES;
    }

    public static Recipe recipe(int id) {
        return BY_ID.get(id);
    }

    private static String searchText(Recipe recipe) {
        String ingredients =
                recipe.inputs().keySet().stream().map(Items::name).collect(Collectors.joining(" "));
        return (recipe.name() + " " + Items.name(recipe.output()) + " " + ingredients)
                .toLowerCase(Locale.ROOT);
    }

    public static boolean matches(Recipe recipe, String query) {
        return SEARCH.get(recipe.id()).contains(query.toLowerCase(Locale.ROOT).trim());
    }

    public static Recipe ingredientRecipe(int item) {
        // Prefer processing recipes. Raw materials link to harvest instructions, never a join.
        Recipe cut = null;
        for (Recipe recipe : RECIPES) {
            if (recipe.output() != item) continue;
            if (recipe.group().isEmpty()) return recipe;
            if (Blocks.isPiece(item) && recipe.count() == 8 && cut == null) cut = recipe;
        }
        return cut;
    }

    public static int dropSlots(int type, int count) {
        return count == 0 ? 0 : (count - 1) / Items.stackLimit(type) + 1;
    }

    public static Result prepare(Inventory inventory, int id) {
        return prepare(inventory, id, 1);
    }

    public static Result prepare(Inventory inventory, int id, int quantity) {
        return prepare(inventory, id, quantity, MAX_DROPS);
    }

    /** Prepare on a copy so a failed craft always returns the untouched original inventory. */
    public static Result prepare(Inventory inventory, int id, int quantity, int freeDropSlots) {
        Recipe recipe = recipe(id);
        if (recipe == null) return reject(inventory, "Unknown recipe.");
        if (!validQuantity(quantity)) return reject(inventory, INVALID_BATCH);
        try {
            var costs = recipe.costs(quantity);
            String missing = missingIngredients(inventory, costs);
            if (!missing.isEmpty()) return reject(inventory, "Missing: " + missing + ".");

            Inventory next = inventory.copy();
            if (!next.consume(costs)) return reject(inventory, "Inventory changed; try again.");

            // Consuming ingredients first may free slots for the result.
            int output = Math.multiplyExact(recipe.count(), quantity);
            int excess = next.add(recipe.output(), output);
            if (dropSlots(recipe.output(), excess) > freeDropSlots) {
                return reject(inventory, "Too many ground items: collect some before crafting.");
            }
            String message = "Crafted " + output + " " + Items.name(recipe.output()) + ".";
            if (excess > 0) message += " " + excess + " dropped nearby.";
            return new Result(true, next, recipe.output(), excess, message);
        } catch (ArithmeticException e) {
            return reject(inventory, "Recipe quantity overflow.");
        }
    }

    private static String missingIngredients(Inventory inventory, Map<Integer, Integer> costs) {
        StringJoiner missing = new StringJoiner(", ");
        costs.forEach(
                (item, required) -> {
                    int shortfall = required - inventory.countType(item);
                    if (shortfall > 0) missing.add(Items.name(item) + " " + shortfall);
                });
        return missing.toString();
    }

    private static Result reject(Inventory inventory, String message) {
        return new Result(false, inventory, 0, 0, message);
    }
}
