package io.github.jeirecipebooksync;

import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.item.crafting.display.FurnaceRecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SmithingRecipeDisplay;
import net.minecraft.world.item.crafting.display.StonecutterRecipeDisplay;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Structural fingerprint used to deduplicate server-sent Recipe Book and Stonecutter displays
 * against vanilla/modded recipes already registered in JEI.
 */
public record RecipeFingerprint(
    Kind kind,
    Identifier outputItem,
    int outputCount,
    DataComponentPatch outputComponents,
    List<List<SlotItemKey>> inputs,
    int cookingDuration,
    float cookingExperience
) {
    public enum Kind {
        CRAFTING_SHAPED,
        CRAFTING_SHAPELESS,
        SMELTING,
        SMOKING,
        BLASTING,
        CAMPFIRE_COOKING,
        STONECUTTING,
        SMITHING
    }

    public record SlotItemKey(
        Identifier itemId,
        DataComponentPatch components
    ) implements Comparable<SlotItemKey> {
        @Override
        public int compareTo(SlotItemKey other) {
            int cmp = this.itemId.toString().compareTo(other.itemId.toString());
            if (cmp != 0) {
                return cmp;
            }
            return this.components.toString().compareTo(other.components.toString());
        }
    }

    public static @Nullable RecipeFingerprint fromRecipe(Recipe<?> recipe, ContextMap contextMap) {
        List<RecipeFingerprint> all = fromRecipeAll(recipe, contextMap);
        return all.isEmpty() ? null : all.getFirst();
    }

    public static List<RecipeFingerprint> fromRecipeAll(Recipe<?> recipe, ContextMap contextMap) {
        List<RecipeDisplay> displays = recipe.display();
        if (displays.isEmpty()) {
            return List.of();
        }
        List<RecipeFingerprint> result = new ArrayList<>(displays.size());
        for (RecipeDisplay display : displays) {
            RecipeFingerprint fp = fromRecipeDisplay(recipe, display, contextMap);
            if (fp != null) {
                result.add(fp);
            }
        }
        return result;
    }

    private static @Nullable RecipeFingerprint fromRecipeDisplay(
        Recipe<?> recipe,
        RecipeDisplay display,
        ContextMap contextMap
    ) {
        if (recipe instanceof ShapedRecipe && display instanceof ShapedCraftingRecipeDisplay shaped) {
            return fromShaped(shaped, contextMap);
        }
        if (recipe instanceof ShapelessRecipe && display instanceof ShapelessCraftingRecipeDisplay shapeless) {
            return fromShapeless(shapeless, contextMap);
        }
        if (recipe instanceof CraftingRecipe) {
            if (display instanceof ShapedCraftingRecipeDisplay shaped) {
                return fromShaped(shaped, contextMap);
            }
            if (display instanceof ShapelessCraftingRecipeDisplay shapeless) {
                return fromShapeless(shapeless, contextMap);
            }
            return null;
        }
        if (recipe instanceof SmeltingRecipe && display instanceof FurnaceRecipeDisplay furnace) {
            return fromCooking(Kind.SMELTING, furnace, contextMap);
        }
        if (recipe instanceof SmokingRecipe && display instanceof FurnaceRecipeDisplay furnace) {
            return fromCooking(Kind.SMOKING, furnace, contextMap);
        }
        if (recipe instanceof BlastingRecipe && display instanceof FurnaceRecipeDisplay furnace) {
            return fromCooking(Kind.BLASTING, furnace, contextMap);
        }
        if (recipe instanceof CampfireCookingRecipe && display instanceof FurnaceRecipeDisplay furnace) {
            return fromCooking(Kind.CAMPFIRE_COOKING, furnace, contextMap);
        }
        if (recipe instanceof AbstractCookingRecipe && display instanceof FurnaceRecipeDisplay furnace) {
            return fromFurnaceDisplay(furnace, contextMap);
        }
        if (recipe instanceof StonecutterRecipe && display instanceof StonecutterRecipeDisplay stonecutter) {
            return fromSingleInput(Kind.STONECUTTING, stonecutter.input(), stonecutter.result(), contextMap);
        }
        if (recipe instanceof SmithingTransformRecipe && display instanceof SmithingRecipeDisplay smithing) {
            return fromSmithingDisplay(smithing, contextMap);
        }
        if (recipe instanceof SmithingRecipe && display instanceof SmithingRecipeDisplay smithing) {
            return fromSmithingDisplay(smithing, contextMap);
        }
        return null;
    }

    public static @Nullable RecipeFingerprint fromDisplay(RecipeDisplay display, ContextMap contextMap) {
        if (display instanceof ShapedCraftingRecipeDisplay shaped) {
            return fromShaped(shaped, contextMap);
        }
        if (display instanceof ShapelessCraftingRecipeDisplay shapeless) {
            return fromShapeless(shapeless, contextMap);
        }
        if (display instanceof FurnaceRecipeDisplay furnace) {
            return fromFurnaceDisplay(furnace, contextMap);
        }
        if (display instanceof StonecutterRecipeDisplay stonecutter) {
            return fromSingleInput(Kind.STONECUTTING, stonecutter.input(), stonecutter.result(), contextMap);
        }
        if (display instanceof SmithingRecipeDisplay smithing) {
            return fromSmithingDisplay(smithing, contextMap);
        }
        return null;
    }

    public static @Nullable RecipeFingerprint fromStonecutterEntry(
        Ingredient input,
        SlotDisplay resultSlot,
        ContextMap contextMap
    ) {
        return fromSingleInput(Kind.STONECUTTING, input.display(), resultSlot, contextMap);
    }

    private static @Nullable RecipeFingerprint fromShaped(ShapedCraftingRecipeDisplay shaped, ContextMap contextMap) {
        ItemStack result = resolveFixedResultStack(shaped.result(), contextMap);
        if (result.isEmpty()) {
            return null;
        }
        int w = shaped.width();
        int h = shaped.height();
        List<SlotDisplay> raw = shaped.ingredients();
        if (w <= 0 || h <= 0 || raw.size() < w * h) {
            return null;
        }

        List<List<SlotItemKey>> grid = new ArrayList<>(w * h);
        int minX = w, maxX = -1, minY = h, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                List<SlotItemKey> items = resolveSlotItems(raw.get(y * w + x), contextMap);
                grid.add(items);
                if (!items.isEmpty()) {
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                    minY = Math.min(minY, y);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return null;
        }

        // Normalize shaped grid to its tight bounding box + include row width separator
        List<List<SlotItemKey>> trimmed = new ArrayList<>();
        int trimmedW = maxX - minX + 1;
        int trimmedH = maxY - minY + 1;
        trimmed.add(List.of(new SlotItemKey(Identifier.fromNamespaceAndPath("dim", trimmedW + "x" + trimmedH), DataComponentPatch.EMPTY)));
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                trimmed.add(grid.get(y * w + x));
            }
        }
        return create(Kind.CRAFTING_SHAPED, result, trimmed, 0, 0f);
    }

    private static @Nullable RecipeFingerprint fromShapeless(ShapelessCraftingRecipeDisplay shapeless, ContextMap contextMap) {
        ItemStack result = resolveFixedResultStack(shapeless.result(), contextMap);
        if (result.isEmpty()) {
            return null;
        }
        List<List<SlotItemKey>> inputs = new ArrayList<>();
        for (SlotDisplay slot : shapeless.ingredients()) {
            List<SlotItemKey> items = resolveSlotItems(slot, contextMap);
            if (!items.isEmpty()) {
                inputs.add(items);
            }
        }
        if (inputs.isEmpty()) {
            return null;
        }
        inputs.sort(Comparator.comparing(Object::toString));
        return create(Kind.CRAFTING_SHAPELESS, result, inputs, 0, 0f);
    }

    private static @Nullable RecipeFingerprint fromFurnaceDisplay(FurnaceRecipeDisplay furnace, ContextMap contextMap) {
        Kind kind = RecipeDisplayConverter.detectCookingKind(furnace.craftingStation(), contextMap);
        return fromCooking(kind, furnace, contextMap);
    }

    private static @Nullable RecipeFingerprint fromCooking(Kind kind, FurnaceRecipeDisplay furnace, ContextMap contextMap) {
        ItemStack result = resolveFixedResultStack(furnace.result(), contextMap);
        if (result.isEmpty()) {
            return null;
        }
        List<SlotItemKey> inputItems = resolveSlotItems(furnace.ingredient(), contextMap);
        if (inputItems.isEmpty()) {
            return null;
        }
        float xp = furnace.experience() == 0.0f ? 0.0f : furnace.experience();
        return create(kind, result, List.of(inputItems), furnace.duration(), xp);
    }

    private static @Nullable RecipeFingerprint fromSingleInput(Kind kind, SlotDisplay input, SlotDisplay resultSlot, ContextMap contextMap) {
        ItemStack result = resolveFixedResultStack(resultSlot, contextMap);
        if (result.isEmpty()) {
            return null;
        }
        List<SlotItemKey> inputItems = resolveSlotItems(input, contextMap);
        if (inputItems.isEmpty()) {
            return null;
        }
        return create(kind, result, List.of(inputItems), 0, 0f);
    }

    private static @Nullable RecipeFingerprint fromSmithingDisplay(SmithingRecipeDisplay smithing, ContextMap contextMap) {
        if (smithing.result() instanceof SlotDisplay.SmithingTrimDemoSlotDisplay) {
            return null;
        }
        ItemStack result = resolveFixedResultStack(smithing.result(), contextMap);
        if (result.isEmpty()) {
            return null;
        }
        List<SlotItemKey> templateItems = resolveSlotItems(smithing.template(), contextMap);
        List<SlotItemKey> baseItems = resolveSlotItems(smithing.base(), contextMap);
        List<SlotItemKey> additionItems = resolveSlotItems(smithing.addition(), contextMap);
        if (baseItems.isEmpty()) {
            return null;
        }
        return create(Kind.SMITHING, result, List.of(templateItems, baseItems, additionItems), 0, 0f);
    }

    private static RecipeFingerprint create(
        Kind kind,
        ItemStack result,
        List<List<SlotItemKey>> inputs,
        int cookingDuration,
        float cookingExperience
    ) {
        Identifier outputId = BuiltInRegistries.ITEM.getKey(result.getItem());
        return new RecipeFingerprint(
            kind,
            outputId,
            result.getCount(),
            result.getComponentsPatch(),
            List.copyOf(inputs),
            cookingDuration,
            cookingExperience
        );
    }

    public static ItemStack resolveFixedResultStack(SlotDisplay slot, ContextMap contextMap) {
        if (RecipeDisplayConverter.isDynamicMultiResultDisplay(slot)) {
            return ItemStack.EMPTY;
        }
        if (slot instanceof SlotDisplay.ItemStackSlotDisplay stackSlot) {
            return stackSlot.stack().create();
        }
        if (slot instanceof SlotDisplay.ItemSlotDisplay itemSlot) {
            return new ItemStack(itemSlot.item().value());
        }
        try {
            List<ItemStack> stacks = slot.resolveForStacks(contextMap);
            ItemStack unique = ItemStack.EMPTY;
            for (ItemStack stack : stacks) {
                if (stack.isEmpty()) {
                    continue;
                }
                if (unique.isEmpty()) {
                    unique = stack;
                } else if (unique.getCount() != stack.getCount() || !ItemStack.isSameItemSameComponents(unique, stack)) {
                    return ItemStack.EMPTY;
                }
            }
            return unique;
        } catch (Exception e) {
            return ItemStack.EMPTY;
        }
    }

    public static List<SlotItemKey> resolveSlotItems(SlotDisplay slot, ContextMap contextMap) {
        if (slot instanceof SlotDisplay.Empty) {
            return List.of();
        }
        TreeSet<SlotItemKey> sorted = new TreeSet<>();
        try {
            for (ItemStack stack : slot.resolveForStacks(contextMap)) {
                if (!stack.isEmpty()) {
                    sorted.add(new SlotItemKey(
                        BuiltInRegistries.ITEM.getKey(stack.getItem()),
                        stack.getComponentsPatch()
                    ));
                }
            }
        } catch (Exception ignored) {
            return List.of();
        }
        return List.copyOf(sorted);
    }

    @SuppressWarnings("unused")
    public static List<SlotItemKey> resolveIngredientItems(Optional<Ingredient> ingredient, ContextMap contextMap) {
        return ingredient.map(ing -> resolveSlotItems(ing.display(), contextMap)).orElse(List.of());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RecipeFingerprint that)) return false;
        return outputCount == that.outputCount
            && cookingDuration == that.cookingDuration
            && Float.compare(cookingExperience, that.cookingExperience) == 0
            && kind == that.kind
            && Objects.equals(outputItem, that.outputItem)
            && Objects.equals(outputComponents, that.outputComponents)
            && Objects.equals(inputs, that.inputs);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, outputItem, outputCount, outputComponents, inputs, cookingDuration, Float.floatToIntBits(cookingExperience));
    }
}
