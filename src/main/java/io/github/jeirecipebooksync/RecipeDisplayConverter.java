package io.github.jeirecipebooksync;

import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.recipe.types.IRecipeHolderType;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SelectableRecipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapedRecipePattern;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.item.crafting.display.FurnaceRecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SmithingRecipeDisplay;
import net.minecraft.world.item.crafting.display.StonecutterRecipeDisplay;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Converts server-sent RecipeDisplayEntry objects from ClientboundRecipeBookAddPacket
 * and Stonecutter entries from ClientboundUpdateRecipesPacket into concrete Minecraft
 * RecipeHolder instances that JEI's built-in categories can render directly.
 */
public final class RecipeDisplayConverter {
    private static final Recipe.CommonInfo COMMON_INFO = new Recipe.CommonInfo(true);
    private static final CraftingRecipe.CraftingBookInfo CRAFTING_BOOK_INFO =
        new CraftingRecipe.CraftingBookInfo(CraftingBookCategory.MISC, "");
    private static final AbstractCookingRecipe.CookingBookInfo COOKING_BOOK_INFO =
        new AbstractCookingRecipe.CookingBookInfo(CookingBookCategory.MISC, "");
    private static final AtomicLong SYNTHETIC_KEY_SEQ = new AtomicLong();

    private RecipeDisplayConverter() {
    }

    public record ConvertedRecipe<R extends Recipe<?>>(
        IRecipeHolderType<R> jeiType,
        RecipeHolder<R> holder,
        ItemStack outputStack,
        RecipeFingerprint fingerprint,
        Set<CustomItemKey> inputCustomKeys
    ) {
    }

    public static boolean isDynamicMultiResultDisplay(SlotDisplay slot) {
        return slot instanceof SlotDisplay.SmithingTrimDemoSlotDisplay
            || slot instanceof SlotDisplay.DyedSlotDemo
            || slot instanceof SlotDisplay.WithAnyPotion
            || slot instanceof SlotDisplay.AnyFuel
            || slot instanceof SlotDisplay.TagSlotDisplay;
    }

    public static @Nullable ConvertedRecipe<?> convert(
        RecipeDisplayEntry entry,
        ContextMap contextMap,
        HolderLookup.Provider registries
    ) {
        RecipeDisplay display = entry.display();
        RecipeFingerprint fingerprint = RecipeFingerprint.fromDisplay(display, contextMap);
        if (fingerprint == null) {
            return null;
        }

        ResourceKey<Recipe<?>> key = ResourceKey.create(
            Registries.RECIPE,
            Identifier.fromNamespaceAndPath(
                JeiRecipeBookSyncClient.MOD_ID,
                "rb_" + SYNTHETIC_KEY_SEQ.incrementAndGet() + "_" + entry.id().index()
            )
        );

        if (display instanceof ShapedCraftingRecipeDisplay shaped) {
            return convertShaped(key, shaped, fingerprint, contextMap, registries);
        }
        if (display instanceof ShapelessCraftingRecipeDisplay shapeless) {
            return convertShapeless(key, shapeless, fingerprint, contextMap, registries);
        }
        if (display instanceof FurnaceRecipeDisplay furnace) {
            return convertFurnace(key, furnace, fingerprint, contextMap, registries);
        }
        if (display instanceof StonecutterRecipeDisplay stonecutter) {
            return convertStonecutter(key, stonecutter, fingerprint, contextMap, registries);
        }
        if (display instanceof SmithingRecipeDisplay smithing) {
            return convertSmithing(key, smithing, fingerprint, contextMap, registries);
        }
        return null;
    }

    public static @Nullable ConvertedRecipe<StonecutterRecipe> convertStonecutterEntry(
        int index,
        SelectableRecipe.SingleInputEntry<StonecutterRecipe> entry,
        ContextMap contextMap
    ) {
        Ingredient input = entry.input();
        SlotDisplay resultSlot = entry.recipe().optionDisplay();
        if (input.isEmpty()) {
            return null;
        }
        ItemStackTemplate result = resolveResultTemplate(resultSlot, contextMap);
        if (result == null) {
            return null;
        }
        RecipeFingerprint fingerprint = RecipeFingerprint.fromStonecutterEntry(input, resultSlot, contextMap);
        if (fingerprint == null) {
            return null;
        }
        ResourceKey<Recipe<?>> key = ResourceKey.create(
            Registries.RECIPE,
            Identifier.fromNamespaceAndPath(
                JeiRecipeBookSyncClient.MOD_ID,
                "sc_" + SYNTHETIC_KEY_SEQ.incrementAndGet() + "_" + index
            )
        );
        StonecutterRecipe recipe = new StonecutterRecipe(COMMON_INFO, input, result);
        return new ConvertedRecipe<>(RecipeTypes.STONECUTTING, new RecipeHolder<>(key, recipe), result.create(), fingerprint, Set.of());
    }

    private static @Nullable ConvertedRecipe<CraftingRecipe> convertShaped(
        ResourceKey<Recipe<?>> key,
        ShapedCraftingRecipeDisplay display,
        RecipeFingerprint fingerprint,
        ContextMap contextMap,
        HolderLookup.Provider registries
    ) {
        ItemStackTemplate result = resolveResultTemplate(display.result(), contextMap);
        if (result == null) {
            return null;
        }
        int width = display.width();
        int height = display.height();
        List<SlotDisplay> slotDisplays = display.ingredients();
        if (width <= 0 || height <= 0 || slotDisplays.size() != width * height) {
            return null;
        }

        List<Optional<Ingredient>> ingredients = new ArrayList<>(slotDisplays.size());
        Set<CustomItemKey> inputCustomKeys = new LinkedHashSet<>();
        boolean hasAnyIngredient = false;
        boolean hasComponentConstrainedInput = false;
        for (SlotDisplay slot : slotDisplays) {
            if (slot instanceof SlotDisplay.Empty) {
                ingredients.add(Optional.empty());
            } else {
                Ingredient ing = toIngredient(slot, contextMap, registries);
                if (ing == null) {
                    return null;
                }
                if (hasComponentConstraint(slot)) {
                    hasComponentConstrainedInput = true;
                    collectInputCustomKeys(slot, contextMap, inputCustomKeys);
                }
                ingredients.add(Optional.of(ing));
                hasAnyIngredient = true;
            }
        }
        if (!hasAnyIngredient) {
            return null;
        }

        ShapedRecipePattern pattern = new ShapedRecipePattern(width, height, ingredients, Optional.empty());
        ShapedRecipe recipe = hasComponentConstrainedInput
            ? new DisplayPreservingShapedRecipe(COMMON_INFO, CRAFTING_BOOK_INFO, pattern, result, display)
            : new ShapedRecipe(COMMON_INFO, CRAFTING_BOOK_INFO, pattern, result);
        return new ConvertedRecipe<>(
            RecipeTypes.CRAFTING,
            new RecipeHolder<>(key, recipe),
            result.create(),
            fingerprint,
            Set.copyOf(inputCustomKeys)
        );
    }

    private static @Nullable ConvertedRecipe<CraftingRecipe> convertShapeless(
        ResourceKey<Recipe<?>> key,
        ShapelessCraftingRecipeDisplay display,
        RecipeFingerprint fingerprint,
        ContextMap contextMap,
        HolderLookup.Provider registries
    ) {
        ItemStackTemplate result = resolveResultTemplate(display.result(), contextMap);
        if (result == null) {
            return null;
        }
        List<Ingredient> ingredients = new ArrayList<>();
        Set<CustomItemKey> inputCustomKeys = new LinkedHashSet<>();
        boolean hasComponentConstrainedInput = false;
        for (SlotDisplay slot : display.ingredients()) {
            if (slot instanceof SlotDisplay.Empty) {
                continue;
            }
            Ingredient ing = toIngredient(slot, contextMap, registries);
            if (ing == null) {
                return null;
            }
            if (hasComponentConstraint(slot)) {
                hasComponentConstrainedInput = true;
                collectInputCustomKeys(slot, contextMap, inputCustomKeys);
            }
            ingredients.add(ing);
        }
        if (ingredients.isEmpty()) {
            return null;
        }

        ShapelessRecipe recipe = hasComponentConstrainedInput
            ? new DisplayPreservingShapelessRecipe(COMMON_INFO, CRAFTING_BOOK_INFO, result, ingredients, display)
            : new ShapelessRecipe(COMMON_INFO, CRAFTING_BOOK_INFO, result, ingredients);
        return new ConvertedRecipe<>(
            RecipeTypes.CRAFTING,
            new RecipeHolder<>(key, recipe),
            result.create(),
            fingerprint,
            Set.copyOf(inputCustomKeys)
        );
    }

    private static @Nullable ConvertedRecipe<?> convertFurnace(
        ResourceKey<Recipe<?>> key,
        FurnaceRecipeDisplay display,
        RecipeFingerprint fingerprint,
        ContextMap contextMap,
        HolderLookup.Provider registries
    ) {
        ItemStackTemplate result = resolveResultTemplate(display.result(), contextMap);
        Ingredient input = toIngredient(display.ingredient(), contextMap, registries);
        if (result == null || input == null) {
            return null;
        }
        boolean componentConstrained = hasComponentConstraint(display.ingredient());
        Set<CustomItemKey> inputCustomKeys = new LinkedHashSet<>();
        if (componentConstrained) {
            collectInputCustomKeys(display.ingredient(), contextMap, inputCustomKeys);
        }

        float xp = display.experience();
        int duration = display.duration();
        ItemStack outputStack = result.create();

        RecipeFingerprint.Kind kind = detectCookingKind(display.craftingStation(), contextMap);
        return switch (kind) {
            case SMOKING -> new ConvertedRecipe<>(
                RecipeTypes.SMOKING,
                new RecipeHolder<>(key, componentConstrained
                    ? new DisplayPreservingSmokingRecipe(COMMON_INFO, COOKING_BOOK_INFO, input, result, xp, duration, display)
                    : new SmokingRecipe(COMMON_INFO, COOKING_BOOK_INFO, input, result, xp, duration)),
                outputStack,
                fingerprint,
                Set.copyOf(inputCustomKeys)
            );
            case BLASTING -> new ConvertedRecipe<>(
                RecipeTypes.BLASTING,
                new RecipeHolder<>(key, componentConstrained
                    ? new DisplayPreservingBlastingRecipe(COMMON_INFO, COOKING_BOOK_INFO, input, result, xp, duration, display)
                    : new BlastingRecipe(COMMON_INFO, COOKING_BOOK_INFO, input, result, xp, duration)),
                outputStack,
                fingerprint,
                Set.copyOf(inputCustomKeys)
            );
            case CAMPFIRE_COOKING -> new ConvertedRecipe<>(
                RecipeTypes.CAMPFIRE_COOKING,
                new RecipeHolder<>(key, componentConstrained
                    ? new DisplayPreservingCampfireRecipe(COMMON_INFO, COOKING_BOOK_INFO, input, result, xp, duration, display)
                    : new CampfireCookingRecipe(COMMON_INFO, COOKING_BOOK_INFO, input, result, xp, duration)),
                outputStack,
                fingerprint,
                Set.copyOf(inputCustomKeys)
            );
            default -> new ConvertedRecipe<>(
                RecipeTypes.SMELTING,
                new RecipeHolder<>(key, componentConstrained
                    ? new DisplayPreservingSmeltingRecipe(COMMON_INFO, COOKING_BOOK_INFO, input, result, xp, duration, display)
                    : new SmeltingRecipe(COMMON_INFO, COOKING_BOOK_INFO, input, result, xp, duration)),
                outputStack,
                fingerprint,
                Set.copyOf(inputCustomKeys)
            );
        };
    }

    private static @Nullable ConvertedRecipe<StonecutterRecipe> convertStonecutter(
        ResourceKey<Recipe<?>> key,
        StonecutterRecipeDisplay display,
        RecipeFingerprint fingerprint,
        ContextMap contextMap,
        HolderLookup.Provider registries
    ) {
        ItemStackTemplate result = resolveResultTemplate(display.result(), contextMap);
        Ingredient input = toIngredient(display.input(), contextMap, registries);
        if (result == null || input == null) {
            return null;
        }
        boolean componentConstrained = hasComponentConstraint(display.input());
        Set<CustomItemKey> inputCustomKeys = new LinkedHashSet<>();
        if (componentConstrained) {
            collectInputCustomKeys(display.input(), contextMap, inputCustomKeys);
        }
        StonecutterRecipe recipe = componentConstrained
            ? new DisplayPreservingStonecutterRecipe(COMMON_INFO, input, result, display)
            : new StonecutterRecipe(COMMON_INFO, input, result);
        return new ConvertedRecipe<>(
            RecipeTypes.STONECUTTING,
            new RecipeHolder<>(key, recipe),
            result.create(),
            fingerprint,
            Set.copyOf(inputCustomKeys)
        );
    }

    private static @Nullable ConvertedRecipe<SmithingRecipe> convertSmithing(
        ResourceKey<Recipe<?>> key,
        SmithingRecipeDisplay display,
        RecipeFingerprint fingerprint,
        ContextMap contextMap,
        HolderLookup.Provider registries
    ) {
        // Vanilla SmithingTrim recipes are already handled natively by JEI
        if (display.result() instanceof SlotDisplay.SmithingTrimDemoSlotDisplay) {
            return null;
        }
        ItemStackTemplate result = resolveResultTemplate(display.result(), contextMap);
        Ingredient base = toIngredient(display.base(), contextMap, registries);
        if (result == null || base == null) {
            return null;
        }

        // Distinguish truly empty optional slots from non-empty slots whose items/tags failed to resolve
        Optional<Ingredient> template;
        if (display.template() instanceof SlotDisplay.Empty) {
            template = Optional.empty();
        } else {
            Ingredient resolvedTemplate = toIngredient(display.template(), contextMap, registries);
            if (resolvedTemplate == null) {
                return null;
            }
            template = Optional.of(resolvedTemplate);
        }

        Optional<Ingredient> addition;
        if (display.addition() instanceof SlotDisplay.Empty) {
            addition = Optional.empty();
        } else {
            Ingredient resolvedAddition = toIngredient(display.addition(), contextMap, registries);
            if (resolvedAddition == null) {
                return null;
            }
            addition = Optional.of(resolvedAddition);
        }

        boolean componentConstrained = hasComponentConstraint(display.template())
            || hasComponentConstraint(display.base())
            || hasComponentConstraint(display.addition());
        Set<CustomItemKey> inputCustomKeys = new LinkedHashSet<>();
        if (componentConstrained) {
            collectInputCustomKeys(display.template(), contextMap, inputCustomKeys);
            collectInputCustomKeys(display.base(), contextMap, inputCustomKeys);
            collectInputCustomKeys(display.addition(), contextMap, inputCustomKeys);
        }

        SmithingTransformRecipe recipe = componentConstrained
            ? new DisplayPreservingSmithingTransformRecipe(COMMON_INFO, template, base, addition, result, display)
            : new SmithingTransformRecipe(COMMON_INFO, template, base, addition, result);
        return new ConvertedRecipe<>(
            RecipeTypes.SMITHING,
            new RecipeHolder<>(key, recipe),
            result.create(),
            fingerprint,
            Set.copyOf(inputCustomKeys)
        );
    }

    public static RecipeFingerprint.Kind detectCookingKind(SlotDisplay station, ContextMap contextMap) {
        try {
            for (ItemStack stack : station.resolveForStacks(contextMap)) {
                if (stack.is(Items.SMOKER)) {
                    return RecipeFingerprint.Kind.SMOKING;
                }
                if (stack.is(Items.BLAST_FURNACE)) {
                    return RecipeFingerprint.Kind.BLASTING;
                }
                if (stack.is(Items.CAMPFIRE) || stack.is(Items.SOUL_CAMPFIRE)) {
                    return RecipeFingerprint.Kind.CAMPFIRE_COOKING;
                }
            }
        } catch (Exception ignored) {
        }
        return RecipeFingerprint.Kind.SMELTING;
    }

    private static @Nullable ItemStackTemplate resolveResultTemplate(SlotDisplay slot, ContextMap contextMap) {
        if (isDynamicMultiResultDisplay(slot)) {
            return null;
        }
        if (slot instanceof SlotDisplay.ItemStackSlotDisplay stackSlot) {
            ItemStackTemplate template = stackSlot.stack();
            return template.count() > 0 && template.item().value() != Items.AIR ? template : null;
        }
        if (slot instanceof SlotDisplay.ItemSlotDisplay itemSlot) {
            Item item = itemSlot.item().value();
            return item != Items.AIR ? new ItemStackTemplate(item) : null;
        }
        try {
            List<ItemStack> stacks = slot.resolveForStacks(contextMap);
            ItemStack unique = ItemStack.EMPTY;
            for (ItemStack stack : stacks) {
                if (stack.isEmpty() || stack.getItem() == Items.AIR) {
                    continue;
                }
                if (unique.isEmpty()) {
                    unique = stack;
                } else if (unique.getCount() != stack.getCount() || !ItemStack.isSameItemSameComponents(unique, stack)) {
                    // Multi-output dynamic display (e.g. dyed armor / tipped arrows):
                    // cannot be faithfully represented as a single fixed ItemStackTemplate.
                    return null;
                }
            }
            return unique.isEmpty() ? null : ItemStackTemplate.fromNonEmptyStack(unique);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean hasComponentConstraint(SlotDisplay slot) {
        if (slot instanceof SlotDisplay.OnlyWithComponent) {
            return true;
        }
        if (slot instanceof SlotDisplay.ItemStackSlotDisplay stackSlot) {
            return !stackSlot.stack().components().isEmpty();
        }
        if (slot instanceof SlotDisplay.WithRemainder withRemainder) {
            return hasComponentConstraint(withRemainder.input());
        }
        if (slot instanceof SlotDisplay.Composite composite) {
            for (SlotDisplay child : composite.contents()) {
                if (hasComponentConstraint(child)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    private static void collectInputCustomKeys(SlotDisplay slot, ContextMap contextMap, Set<CustomItemKey> out) {
        if (slot instanceof SlotDisplay.Empty) {
            return;
        }
        if (slot instanceof SlotDisplay.ItemStackSlotDisplay stackSlot) {
            CustomItemKey key = CustomItemKey.fromStack(stackSlot.stack().create());
            if (key != null) {
                out.add(key);
            }
            return;
        }
        if (slot instanceof SlotDisplay.WithRemainder withRemainder) {
            collectInputCustomKeys(withRemainder.input(), contextMap, out);
            return;
        }
        if (slot instanceof SlotDisplay.Composite composite) {
            for (SlotDisplay child : composite.contents()) {
                collectInputCustomKeys(child, contextMap, out);
            }
            return;
        }
        if (hasComponentConstraint(slot)) {
            try {
                for (ItemStack stack : slot.resolveForStacks(contextMap)) {
                    CustomItemKey key = CustomItemKey.fromStack(stack);
                    if (key != null) {
                        out.add(key);
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static @Nullable Ingredient toIngredient(
        SlotDisplay slot,
        ContextMap contextMap,
        HolderLookup.Provider registries
    ) {
        if (slot instanceof SlotDisplay.Empty) {
            return null;
        }
        if (slot instanceof SlotDisplay.WithRemainder withRemainder) {
            return toIngredient(withRemainder.input(), contextMap, registries);
        }
        if (slot instanceof SlotDisplay.ItemSlotDisplay itemSlot) {
            Item item = itemSlot.item().value();
            return item == Items.AIR ? null : Ingredient.of(item);
        }
        if (slot instanceof SlotDisplay.ItemStackSlotDisplay stackSlot) {
            Item item = stackSlot.stack().item().value();
            return item == Items.AIR ? null : Ingredient.of(item);
        }
        if (slot instanceof SlotDisplay.TagSlotDisplay tagSlot) {
            Optional<HolderSet.Named<Item>> holderSet = registries.lookup(Registries.ITEM)
                .flatMap(lookup -> lookup.get(tagSlot.tag()));
            if (holderSet.isPresent() && holderSet.get().size() > 0) {
                return Ingredient.of(holderSet.get());
            }
        }
        try {
            List<ItemStack> stacks = slot.resolveForStacks(contextMap);
            Set<Item> items = new LinkedHashSet<>();
            for (ItemStack stack : stacks) {
                if (!stack.isEmpty() && stack.getItem() != Items.AIR) {
                    items.add(stack.getItem());
                }
            }
            if (items.isEmpty()) {
                return null;
            }
            return Ingredient.of(items.stream());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Preserves the server's original ShapedCraftingRecipeDisplay for JEI rendering and
     * focus lookup when inputs carry component constraints that vanilla Ingredient cannot express.
     * Marks placementInfo as NOT_PLACEABLE and matches() as false so plain base items are never
     * falsely treated as matching component-constrained inputs.
     */
    private static final class DisplayPreservingShapedRecipe extends ShapedRecipe {
        private final List<RecipeDisplay> preservedDisplay;

        private DisplayPreservingShapedRecipe(
            CommonInfo commonInfo,
            CraftingBookInfo bookInfo,
            ShapedRecipePattern pattern,
            ItemStackTemplate result,
            ShapedCraftingRecipeDisplay originalDisplay
        ) {
            super(commonInfo, bookInfo, pattern, result);
            this.preservedDisplay = List.of(originalDisplay);
        }

        @Override
        public List<RecipeDisplay> display() {
            return preservedDisplay;
        }

        @Override
        protected PlacementInfo createPlacementInfo() {
            return PlacementInfo.NOT_PLACEABLE;
        }

        @Override
        public boolean matches(CraftingInput input, Level level) {
            return false;
        }
    }

    private static final class DisplayPreservingShapelessRecipe extends ShapelessRecipe {
        private final List<RecipeDisplay> preservedDisplay;

        private DisplayPreservingShapelessRecipe(
            CommonInfo commonInfo,
            CraftingBookInfo bookInfo,
            ItemStackTemplate result,
            List<Ingredient> ingredients,
            ShapelessCraftingRecipeDisplay originalDisplay
        ) {
            super(commonInfo, bookInfo, result, ingredients);
            this.preservedDisplay = List.of(originalDisplay);
        }

        @Override
        public List<RecipeDisplay> display() {
            return preservedDisplay;
        }

        @Override
        protected PlacementInfo createPlacementInfo() {
            return PlacementInfo.NOT_PLACEABLE;
        }

        @Override
        public boolean matches(CraftingInput input, Level level) {
            return false;
        }
    }

    private static final class DisplayPreservingSmeltingRecipe extends SmeltingRecipe {
        private final List<RecipeDisplay> preservedDisplay;

        private DisplayPreservingSmeltingRecipe(
            CommonInfo commonInfo,
            CookingBookInfo bookInfo,
            Ingredient input,
            ItemStackTemplate result,
            float xp,
            int duration,
            FurnaceRecipeDisplay originalDisplay
        ) {
            super(commonInfo, bookInfo, input, result, xp, duration);
            this.preservedDisplay = List.of(originalDisplay);
        }

        @Override
        public List<RecipeDisplay> display() {
            return preservedDisplay;
        }

        @Override
        public PlacementInfo placementInfo() {
            return PlacementInfo.NOT_PLACEABLE;
        }

        @Override
        public boolean matches(SingleRecipeInput input, Level level) {
            return false;
        }
    }

    private static final class DisplayPreservingSmokingRecipe extends SmokingRecipe {
        private final List<RecipeDisplay> preservedDisplay;

        private DisplayPreservingSmokingRecipe(
            CommonInfo commonInfo,
            CookingBookInfo bookInfo,
            Ingredient input,
            ItemStackTemplate result,
            float xp,
            int duration,
            FurnaceRecipeDisplay originalDisplay
        ) {
            super(commonInfo, bookInfo, input, result, xp, duration);
            this.preservedDisplay = List.of(originalDisplay);
        }

        @Override
        public List<RecipeDisplay> display() {
            return preservedDisplay;
        }

        @Override
        public PlacementInfo placementInfo() {
            return PlacementInfo.NOT_PLACEABLE;
        }

        @Override
        public boolean matches(SingleRecipeInput input, Level level) {
            return false;
        }
    }

    private static final class DisplayPreservingBlastingRecipe extends BlastingRecipe {
        private final List<RecipeDisplay> preservedDisplay;

        private DisplayPreservingBlastingRecipe(
            CommonInfo commonInfo,
            CookingBookInfo bookInfo,
            Ingredient input,
            ItemStackTemplate result,
            float xp,
            int duration,
            FurnaceRecipeDisplay originalDisplay
        ) {
            super(commonInfo, bookInfo, input, result, xp, duration);
            this.preservedDisplay = List.of(originalDisplay);
        }

        @Override
        public List<RecipeDisplay> display() {
            return preservedDisplay;
        }

        @Override
        public PlacementInfo placementInfo() {
            return PlacementInfo.NOT_PLACEABLE;
        }

        @Override
        public boolean matches(SingleRecipeInput input, Level level) {
            return false;
        }
    }

    private static final class DisplayPreservingCampfireRecipe extends CampfireCookingRecipe {
        private final List<RecipeDisplay> preservedDisplay;

        private DisplayPreservingCampfireRecipe(
            CommonInfo commonInfo,
            CookingBookInfo bookInfo,
            Ingredient input,
            ItemStackTemplate result,
            float xp,
            int duration,
            FurnaceRecipeDisplay originalDisplay
        ) {
            super(commonInfo, bookInfo, input, result, xp, duration);
            this.preservedDisplay = List.of(originalDisplay);
        }

        @Override
        public List<RecipeDisplay> display() {
            return preservedDisplay;
        }

        @Override
        public PlacementInfo placementInfo() {
            return PlacementInfo.NOT_PLACEABLE;
        }

        @Override
        public boolean matches(SingleRecipeInput input, Level level) {
            return false;
        }
    }

    private static final class DisplayPreservingStonecutterRecipe extends StonecutterRecipe {
        private final List<RecipeDisplay> preservedDisplay;

        private DisplayPreservingStonecutterRecipe(
            CommonInfo commonInfo,
            Ingredient input,
            ItemStackTemplate result,
            StonecutterRecipeDisplay originalDisplay
        ) {
            super(commonInfo, input, result);
            this.preservedDisplay = List.of(originalDisplay);
        }

        @Override
        public List<RecipeDisplay> display() {
            return preservedDisplay;
        }

        @Override
        public PlacementInfo placementInfo() {
            return PlacementInfo.NOT_PLACEABLE;
        }

        @Override
        public boolean matches(SingleRecipeInput input, Level level) {
            return false;
        }
    }

    private static final class DisplayPreservingSmithingTransformRecipe extends SmithingTransformRecipe {
        private final List<RecipeDisplay> preservedDisplay;

        private DisplayPreservingSmithingTransformRecipe(
            CommonInfo commonInfo,
            Optional<Ingredient> template,
            Ingredient base,
            Optional<Ingredient> addition,
            ItemStackTemplate result,
            SmithingRecipeDisplay originalDisplay
        ) {
            super(commonInfo, template, base, addition, result);
            this.preservedDisplay = List.of(originalDisplay);
        }

        @Override
        public List<RecipeDisplay> display() {
            return preservedDisplay;
        }

        @Override
        public PlacementInfo placementInfo() {
            return PlacementInfo.NOT_PLACEABLE;
        }

        @Override
        public boolean matches(SmithingRecipeInput input, Level level) {
            return false;
        }
    }
}
