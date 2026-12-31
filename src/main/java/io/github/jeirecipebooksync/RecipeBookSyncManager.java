package io.github.jeirecipebooksync;

import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.types.IRecipeHolderType;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.protocol.game.ClientboundRecipeBookAddPacket;
import net.minecraft.network.protocol.game.ClientboundRecipeBookRemovePacket;
import net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SelectableRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.item.crafting.display.RecipeDisplayId;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Coordinates server Recipe Book packets (unlocked vanilla Recipe Book entries) and
 * ClientboundUpdateRecipesPacket (full server Stonecutter recipe table, which Minecraft 26.2
 * transmits independently of Recipe Book unlocks) with JEI runtime registration.
 *
 * Key invariants within a single JEI runtime:
 * - Custom item identities registered in CustomItemRegistry remain stable for the duration of
 *   the JEI runtime (only cleared on JEI restart/disconnect or rollback of an unindexed failure),
 *   separating "searchable list visibility" from "subtype identity" so JEI's IngredientBlacklistInternal
 *   and RecipeIngredientRoleMap never drift out of sync.
 * - Component-constrained input items are also registered in CustomItemRegistry BEFORE recipes are
 *   added so consumer-before-producer packet ordering still indexes under the exact custom UID.
 * - When a newly activated custom identity supersedes a visible baseline recipe whose JEI index was
 *   built under the base item UID, the stale visible baseline holder is hidden and replaced with a
 *   re-indexed holder (without overriding other plugins' hidden baseline recipes).
 * - All state is reference-counted per SourceKey with diff-based reconciliation and rollback on JEI errors.
 *
 * All methods are expected to run on the Minecraft client main thread.
 */
public final class RecipeBookSyncManager {
    private enum SourceKind {
        RECIPE_BOOK,
        STONECUTTER
    }

    private record SourceKey(SourceKind kind, int id) {
    }

    private record BaselineRecipeRef(IRecipeHolderType<?> type, RecipeHolder<?> holder) {
    }

    private record DesiredBinding(
        @Nullable RecipeFingerprint recipeFingerprint,
        @Nullable RecipeDisplayConverter.ConvertedRecipe<?> candidateConversion,
        @Nullable CustomItemKey outputCustomKey,
        @Nullable ItemStack outputCustomRepresentative,
        Set<CustomItemKey> inputCustomKeys,
        List<BaselineRecipeRef> supersededBaselineRefs
    ) {
    }

    private record ActiveBinding(
        @Nullable RecipeFingerprint recipeFingerprint,
        @Nullable CustomItemKey outputCustomKey
    ) {
    }

    private static final class ManagedRecipe {
        final RecipeFingerprint fingerprint;
        final RecipeDisplayConverter.ConvertedRecipe<?> converted;
        final Set<SourceKey> sources = new HashSet<>();
        boolean addedToJei = false;
        boolean hiddenInJei = false;

        ManagedRecipe(RecipeFingerprint fingerprint, RecipeDisplayConverter.ConvertedRecipe<?> converted) {
            this.fingerprint = fingerprint;
            this.converted = converted;
        }
    }

    private static final class ManagedCustomItem {
        final CustomItemKey key;
        final ItemStack representative;
        final Set<SourceKey> sources = new HashSet<>();
        boolean activeInJei = false;

        ManagedCustomItem(CustomItemKey key, ItemStack representative) {
            this.key = key;
            this.representative = representative;
        }
    }

    // Raw server snapshots kept across JEI runtime restarts until disconnect
    private static final Map<RecipeDisplayId, RecipeDisplayEntry> SERVER_ENTRIES = new LinkedHashMap<>();
    private static @Nullable SelectableRecipe.SingleInputSet<StonecutterRecipe> latestStonecutterRecipes;

    // JEI-runtime-scoped state
    private static final Set<RecipeFingerprint> BASELINE_FINGERPRINTS = new HashSet<>();
    private static final Map<RecipeFingerprint, List<BaselineRecipeRef>> VISIBLE_BASELINE_BY_FP = new HashMap<>();
    private static final Set<RecipeHolder<?>> HIDDEN_BASELINE_HOLDERS = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Set<CustomItemKey> BASELINE_ITEM_KEYS = new HashSet<>();
    private static final Map<SourceKey, ActiveBinding> ACTIVE_SOURCES = new HashMap<>();
    private static final Map<RecipeFingerprint, ManagedRecipe> MANAGED_RECIPES = new LinkedHashMap<>();
    private static final Map<CustomItemKey, ManagedCustomItem> MANAGED_CUSTOM_ITEMS = new LinkedHashMap<>();
    private static boolean stonecutterSyncedCompletely = false;

    private static @Nullable IJeiRuntime jeiRuntime;

    private RecipeBookSyncManager() {
    }

    public static void onRecipeBookAdd(ClientboundRecipeBookAddPacket packet) {
        if (packet.replace()) {
            SERVER_ENTRIES.clear();
        }

        List<RecipeDisplayEntry> incoming = new ArrayList<>(packet.entries().size());
        for (ClientboundRecipeBookAddPacket.Entry entry : packet.entries()) {
            RecipeDisplayEntry contents = entry.contents();
            SERVER_ENTRIES.put(contents.id(), contents);
            incoming.add(contents);
        }

        if (jeiRuntime == null) {
            return;
        }

        if (packet.replace()) {
            syncRecipeBookEntries(SERVER_ENTRIES.values(), true);
        } else if (!incoming.isEmpty()) {
            syncRecipeBookEntries(incoming, false);
        }
    }

    public static void onRecipeBookRemove(ClientboundRecipeBookRemovePacket packet) {
        Set<SourceKey> toRemove = new LinkedHashSet<>();
        for (RecipeDisplayId id : packet.recipes()) {
            SERVER_ENTRIES.remove(id);
            toRemove.add(new SourceKey(SourceKind.RECIPE_BOOK, id.index()));
        }

        IJeiRuntime runtime = jeiRuntime;
        if (runtime != null && !toRemove.isEmpty()) {
            detachSources(runtime, toRemove);
        }
    }

    public static void onUpdateRecipes(ClientboundUpdateRecipesPacket packet) {
        SelectableRecipe.SingleInputSet<StonecutterRecipe> incoming = packet.stonecutterRecipes();
        boolean unchanged = Objects.equals(latestStonecutterRecipes, incoming);
        if (!unchanged) {
            stonecutterSyncedCompletely = false;
        }
        latestStonecutterRecipes = incoming;

        if (jeiRuntime == null) {
            return;
        }
        if (unchanged && stonecutterSyncedCompletely) {
            return;
        }
        syncStonecutterRecipes(incoming);
    }

    public static void onJeiRuntimeAvailable(IJeiRuntime runtime) {
        jeiRuntime = runtime;
        clearRuntimeState();

        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        ContextMap contextMap = SlotDisplayContext.fromLevel(level);
        indexBaselineItems(runtime.getIngredientManager());
        indexBaselineRecipes(runtime.getRecipeManager(), contextMap);

        if (!SERVER_ENTRIES.isEmpty()) {
            syncRecipeBookEntries(SERVER_ENTRIES.values(), true);
        }

        SelectableRecipe.SingleInputSet<StonecutterRecipe> stonecutterSet = latestStonecutterRecipes;
        if (stonecutterSet == null) {
            stonecutterSet = level.recipeAccess().stonecutterRecipes();
            latestStonecutterRecipes = stonecutterSet;
        }
        if (stonecutterSet != null && !stonecutterSet.isEmpty()) {
            syncStonecutterRecipes(stonecutterSet);
        }
    }

    public static void onJeiRuntimeUnavailable() {
        jeiRuntime = null;
        clearRuntimeState();
    }

    public static void onDisconnect() {
        SERVER_ENTRIES.clear();
        latestStonecutterRecipes = null;
        onJeiRuntimeUnavailable();
    }

    private static void clearRuntimeState() {
        ACTIVE_SOURCES.clear();
        MANAGED_RECIPES.clear();
        MANAGED_CUSTOM_ITEMS.clear();
        BASELINE_FINGERPRINTS.clear();
        VISIBLE_BASELINE_BY_FP.clear();
        HIDDEN_BASELINE_HOLDERS.clear();
        BASELINE_ITEM_KEYS.clear();
        stonecutterSyncedCompletely = false;
        CustomItemRegistry.clear();
    }

    private static void indexBaselineItems(IIngredientManager ingredientManager) {
        try {
            Collection<ItemStack> existing = ingredientManager.getAllIngredients(VanillaTypes.ITEM_STACK);
            if (existing == null) {
                return;
            }
            for (ItemStack stack : existing) {
                if (stack == null || stack.isEmpty()) {
                    continue;
                }
                CustomItemKey key = CustomItemKey.fromStack(stack);
                if (key != null) {
                    BASELINE_ITEM_KEYS.add(key);
                }
            }
        } catch (Exception e) {
            JeiRecipeBookSyncClient.LOGGER.warn("Failed to index baseline JEI item ingredients", e);
        }
    }

    private static void indexBaselineRecipes(IRecipeManager recipeManager, ContextMap contextMap) {
        indexCategory(recipeManager, RecipeTypes.CRAFTING, contextMap);
        indexCategory(recipeManager, RecipeTypes.SMELTING, contextMap);
        indexCategory(recipeManager, RecipeTypes.SMOKING, contextMap);
        indexCategory(recipeManager, RecipeTypes.BLASTING, contextMap);
        indexCategory(recipeManager, RecipeTypes.CAMPFIRE_COOKING, contextMap);
        indexCategory(recipeManager, RecipeTypes.STONECUTTING, contextMap);
        indexCategory(recipeManager, RecipeTypes.SMITHING, contextMap);
    }

    private static <R extends Recipe<?>> void indexCategory(
        IRecipeManager recipeManager,
        IRecipeHolderType<R> type,
        ContextMap contextMap
    ) {
        Set<RecipeHolder<?>> visibleHolders = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            recipeManager.createRecipeLookup(type)
                .get()
                .forEach(visibleHolders::add);
        } catch (Exception e) {
            JeiRecipeBookSyncClient.LOGGER.debug("Failed to query visible baseline JEI recipes for {}", type.getUid(), e);
        }

        try {
            // Include hidden baseline recipes so we preserve other plugins' intent to hide vanilla recipes.
            recipeManager.createRecipeLookup(type)
                .includeHidden()
                .get()
                .forEach(holder -> {
                    try {
                        List<RecipeFingerprint> fps = RecipeFingerprint.fromRecipeAll(holder.value(), contextMap);
                        boolean isVisible = visibleHolders.contains(holder);
                        for (RecipeFingerprint fp : fps) {
                            BASELINE_FINGERPRINTS.add(fp);
                            if (isVisible) {
                                VISIBLE_BASELINE_BY_FP
                                    .computeIfAbsent(fp, k -> new ArrayList<>())
                                    .add(new BaselineRecipeRef(type, holder));
                            }
                        }
                    } catch (Exception e) {
                        JeiRecipeBookSyncClient.LOGGER.debug("Failed to fingerprint baseline recipe {} in {}", holder.id(), type.getUid(), e);
                    }
                });
        } catch (Exception e) {
            JeiRecipeBookSyncClient.LOGGER.warn("Failed to index baseline JEI recipes for {}", type.getUid(), e);
        }
    }

    private static void syncRecipeBookEntries(Collection<RecipeDisplayEntry> entries, boolean replaceAllOfKind) {
        IJeiRuntime runtime = jeiRuntime;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (runtime == null || level == null) {
            return;
        }

        ContextMap contextMap = SlotDisplayContext.fromLevel(level);
        var registries = level.registryAccess();

        Set<SourceKey> coveredSources = new LinkedHashSet<>();
        Map<SourceKey, DesiredBinding> desired = new LinkedHashMap<>();
        int baselineCount = 0;
        int skippedCount = 0;

        for (RecipeDisplayEntry entry : entries) {
            SourceKey sourceKey = new SourceKey(SourceKind.RECIPE_BOOK, entry.id().index());
            coveredSources.add(sourceKey);

            RecipeDisplayConverter.ConvertedRecipe<?> converted;
            try {
                converted = RecipeDisplayConverter.convert(entry, contextMap, registries);
            } catch (Exception e) {
                JeiRecipeBookSyncClient.LOGGER.debug("Skipping RecipeBook entry {} due to conversion error", entry.id(), e);
                skippedCount++;
                continue;
            }
            if (converted == null) {
                skippedCount++;
                continue;
            }

            DesiredBinding binding = buildDesiredBinding(converted);
            if (binding == null) {
                baselineCount++;
            } else {
                if (BASELINE_FINGERPRINTS.contains(converted.fingerprint())) {
                    baselineCount++;
                }
                desired.put(sourceKey, binding);
            }
        }

        SyncStats stats = reconcileSources(runtime, SourceKind.RECIPE_BOOK, coveredSources, desired, replaceAllOfKind);
        if (stats.recipesSynced > 0 || stats.customItemsAdded > 0 || stats.recipesHidden > 0 || stats.customItemsRemoved > 0) {
            JeiRecipeBookSyncClient.LOGGER.info(
                "Recipe Book sync complete (received={}, baseline={}, skipped={}, recipesAdded={}, recipesHidden={}, customItemsAdded={}, customItemsRemoved={}).",
                entries.size(), baselineCount, skippedCount,
                stats.recipesSynced, stats.recipesHidden, stats.customItemsAdded, stats.customItemsRemoved
            );
        }
    }

    private static void syncStonecutterRecipes(@Nullable SelectableRecipe.SingleInputSet<StonecutterRecipe> stonecutterSet) {
        IJeiRuntime runtime = jeiRuntime;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (runtime == null || level == null) {
            return;
        }

        List<SelectableRecipe.SingleInputEntry<StonecutterRecipe>> entries =
            stonecutterSet != null ? stonecutterSet.entries() : List.of();
        ContextMap contextMap = SlotDisplayContext.fromLevel(level);

        Set<SourceKey> coveredSources = new LinkedHashSet<>();
        Map<SourceKey, DesiredBinding> desired = new LinkedHashMap<>();
        int baselineCount = 0;
        int skippedCount = 0;

        for (int i = 0; i < entries.size(); i++) {
            SourceKey sourceKey = new SourceKey(SourceKind.STONECUTTER, i);
            coveredSources.add(sourceKey);

            SelectableRecipe.SingleInputEntry<StonecutterRecipe> entry = entries.get(i);
            RecipeDisplayConverter.ConvertedRecipe<StonecutterRecipe> converted;
            try {
                converted = RecipeDisplayConverter.convertStonecutterEntry(i, entry, contextMap);
            } catch (Exception e) {
                JeiRecipeBookSyncClient.LOGGER.debug("Skipping stonecutter entry #{} due to conversion error", i, e);
                skippedCount++;
                continue;
            }
            if (converted == null) {
                skippedCount++;
                continue;
            }

            DesiredBinding binding = buildDesiredBinding(converted);
            if (binding == null) {
                baselineCount++;
            } else {
                if (BASELINE_FINGERPRINTS.contains(converted.fingerprint())) {
                    baselineCount++;
                }
                desired.put(sourceKey, binding);
            }
        }

        SyncStats stats = reconcileSources(runtime, SourceKind.STONECUTTER, coveredSources, desired, true);
        stonecutterSyncedCompletely = !stats.hadFailures;
        if (stats.recipesSynced > 0 || stats.customItemsAdded > 0 || stats.recipesHidden > 0 || stats.customItemsRemoved > 0) {
            JeiRecipeBookSyncClient.LOGGER.info(
                "Stonecutter sync complete (received={}, baseline={}, skipped={}, recipesAdded={}, recipesHidden={}, customItemsAdded={}, customItemsRemoved={}).",
                entries.size(), baselineCount, skippedCount,
                stats.recipesSynced, stats.recipesHidden, stats.customItemsAdded, stats.customItemsRemoved
            );
        }
    }

    private static @Nullable DesiredBinding buildDesiredBinding(RecipeDisplayConverter.ConvertedRecipe<?> converted) {
        RecipeFingerprint fp = converted.fingerprint();
        boolean isBaselineRecipe = BASELINE_FINGERPRINTS.contains(fp);

        CustomItemKey outputCustomKey = resolveManagedCustomItemKey(converted.outputStack());
        ItemStack outputRepresentative = outputCustomKey != null ? converted.outputStack().copyWithCount(1) : null;

        Set<CustomItemKey> inputCustomKeys = new LinkedHashSet<>();
        for (CustomItemKey inKey : converted.inputCustomKeys()) {
            if (!BASELINE_ITEM_KEYS.contains(inKey)) {
                inputCustomKeys.add(inKey);
            }
        }

        if (!isBaselineRecipe) {
            return new DesiredBinding(fp, converted, outputCustomKey, outputRepresentative, Set.copyOf(inputCustomKeys), List.of());
        }

        // Baseline recipe already exists in JEI.
        // If no new custom identity is introduced, we don't need to touch JEI at all.
        if (outputCustomKey == null && inputCustomKeys.isEmpty()) {
            return null;
        }

        // If this baseline recipe was visible and we are introducing a new custom identity for its output/input,
        // JEI indexed the baseline recipe under the plain base item UID before our custom key existed.
        // Supersede the visible baseline holder (hide old + add re-indexed copy) so reverse lookup works under
        // the new custom UID without creating duplicate recipe entries or unhiding hidden baseline recipes.
        List<BaselineRecipeRef> visibleBaseline = VISIBLE_BASELINE_BY_FP.get(fp);
        if (visibleBaseline != null && !visibleBaseline.isEmpty()) {
            return new DesiredBinding(
                fp,
                converted,
                outputCustomKey,
                outputRepresentative,
                Set.copyOf(inputCustomKeys),
                List.copyOf(visibleBaseline)
            );
        }

        // Baseline recipe was hidden by another plugin: preserve its hidden state, only manage custom output item if any
        if (outputCustomKey != null) {
            return new DesiredBinding(null, null, outputCustomKey, outputRepresentative, Set.of(), List.of());
        }
        return null;
    }

    private static @Nullable CustomItemKey resolveManagedCustomItemKey(ItemStack outputStack) {
        CustomItemKey key = CustomItemKey.fromStack(outputStack);
        if (key == null || BASELINE_ITEM_KEYS.contains(key)) {
            return null;
        }
        return key;
    }

    private record SyncStats(
        int recipesSynced,
        int recipesHidden,
        int customItemsAdded,
        int customItemsRemoved,
        boolean hadFailures
    ) {
    }

    /**
     * Reconciles a batch of desired source bindings against current active bindings using diffs.
     */
    private static SyncStats reconcileSources(
        IJeiRuntime runtime,
        SourceKind kind,
        Set<SourceKey> coveredSources,
        Map<SourceKey, DesiredBinding> desiredBySource,
        boolean replaceAllOfKind
    ) {
        boolean hadFailures = false;

        // 1. Identify which existing sources are being removed or modified
        Set<SourceKey> sourcesToDetach = new LinkedHashSet<>();
        if (replaceAllOfKind) {
            for (SourceKey existing : ACTIVE_SOURCES.keySet()) {
                if (existing.kind() == kind) {
                    DesiredBinding next = desiredBySource.get(existing);
                    ActiveBinding prev = ACTIVE_SOURCES.get(existing);
                    if (next == null || !matchesBinding(prev, next)) {
                        sourcesToDetach.add(existing);
                    }
                }
            }
        } else {
            for (SourceKey covered : coveredSources) {
                ActiveBinding prev = ACTIVE_SOURCES.get(covered);
                if (prev != null) {
                    DesiredBinding next = desiredBySource.get(covered);
                    if (next == null || !matchesBinding(prev, next)) {
                        sourcesToDetach.add(covered);
                    }
                }
            }
        }

        // 2. Identify sources that need to be attached (new or modified)
        Map<SourceKey, DesiredBinding> sourcesToAttach = new LinkedHashMap<>();
        for (Map.Entry<SourceKey, DesiredBinding> entry : desiredBySource.entrySet()) {
            SourceKey key = entry.getKey();
            ActiveBinding prev = ACTIVE_SOURCES.get(key);
            if (prev == null || sourcesToDetach.contains(key)) {
                sourcesToAttach.put(key, entry.getValue());
            }
        }

        // 3a. Register component-constrained INPUT identities in CustomItemRegistry BEFORE adding recipes
        //     so consumer-before-producer packet ordering indexes input foci under the custom UID.
        List<CustomItemKey> newlyRegisteredInputKeys = new ArrayList<>();
        for (DesiredBinding binding : sourcesToAttach.values()) {
            for (CustomItemKey inKey : binding.inputCustomKeys()) {
                if (CustomItemRegistry.register(inKey)) {
                    newlyRegisteredInputKeys.add(inKey);
                }
            }
        }

        // 3b. Determine which custom OUTPUT items need to be newly activated in JEI's searchable list
        Map<CustomItemKey, ManagedCustomItem> newlyActivatedItems = new LinkedHashMap<>();
        for (DesiredBinding binding : sourcesToAttach.values()) {
            CustomItemKey itemKey = binding.outputCustomKey();
            if (itemKey == null || newlyActivatedItems.containsKey(itemKey)) {
                continue;
            }
            ManagedCustomItem existing = MANAGED_CUSTOM_ITEMS.get(itemKey);
            if (existing == null || !existing.activeInJei) {
                ManagedCustomItem item = existing != null
                    ? existing
                    : new ManagedCustomItem(itemKey, binding.outputCustomRepresentative());
                newlyActivatedItems.put(itemKey, item);
            }
        }

        // Register output custom identities BEFORE addIngredientsAtRuntime so SubtypeManagerMixin recognizes them
        int customItemsAdded = 0;
        Set<CustomItemKey> failedCustomItems = new HashSet<>();
        Set<CustomItemKey> freshlyRegisteredOutputKeys = new HashSet<>();
        if (!newlyActivatedItems.isEmpty()) {
            List<ItemStack> stacksToAdd = new ArrayList<>(newlyActivatedItems.size());
            for (ManagedCustomItem item : newlyActivatedItems.values()) {
                if (CustomItemRegistry.register(item.key)) {
                    freshlyRegisteredOutputKeys.add(item.key);
                }
                stacksToAdd.add(item.representative);
            }
            try {
                runtime.getIngredientManager().addIngredientsAtRuntime(VanillaTypes.ITEM_STACK, stacksToAdd);
                for (ManagedCustomItem item : newlyActivatedItems.values()) {
                    item.activeInJei = true;
                    MANAGED_CUSTOM_ITEMS.put(item.key, item);
                }
                customItemsAdded = stacksToAdd.size();
            } catch (Exception e) {
                JeiRecipeBookSyncClient.LOGGER.warn("Failed to register custom server items in JEI ingredient list", e);
                // Safe to unregister because JEI never indexed/blacklisted these newly registered keys
                for (CustomItemKey key : freshlyRegisteredOutputKeys) {
                    CustomItemRegistry.unregister(key);
                }
                freshlyRegisteredOutputKeys.clear();
                failedCustomItems.addAll(newlyActivatedItems.keySet());
                hadFailures = true;
            }
        }

        // 4. Determine which recipes need to be newly added or unhidden in JEI
        Map<RecipeFingerprint, ManagedRecipe> recipesToAdd = new LinkedHashMap<>();
        Map<RecipeFingerprint, ManagedRecipe> recipesToUnhide = new LinkedHashMap<>();
        Map<RecipeFingerprint, List<BaselineRecipeRef>> baselineToSupersede = new LinkedHashMap<>();

        for (DesiredBinding binding : sourcesToAttach.values()) {
            if (binding.outputCustomKey() != null && failedCustomItems.contains(binding.outputCustomKey())) {
                continue;
            }
            RecipeFingerprint fp = binding.recipeFingerprint();
            if (fp == null || binding.candidateConversion() == null) {
                continue;
            }
            if (!binding.supersededBaselineRefs().isEmpty()) {
                baselineToSupersede.putIfAbsent(fp, binding.supersededBaselineRefs());
            }
            if (recipesToAdd.containsKey(fp) || recipesToUnhide.containsKey(fp)) {
                continue;
            }
            ManagedRecipe managed = MANAGED_RECIPES.get(fp);
            if (managed == null) {
                recipesToAdd.put(fp, new ManagedRecipe(fp, binding.candidateConversion()));
            } else if (!managed.addedToJei) {
                recipesToAdd.put(fp, managed);
            } else if (managed.hiddenInJei) {
                recipesToUnhide.put(fp, managed);
            }
        }

        IRecipeManager recipeManager = runtime.getRecipeManager();
        Set<RecipeFingerprint> failedRecipes = new HashSet<>();
        int recipesSynced = 0;

        if (!recipesToAdd.isEmpty()) {
            recipesSynced += applyRecipeBatch(recipeManager, recipesToAdd.values(), false, failedRecipes);
        }
        if (!recipesToUnhide.isEmpty()) {
            recipesSynced += applyRecipeBatch(recipeManager, recipesToUnhide.values(), true, failedRecipes);
        }
        if (!failedRecipes.isEmpty()) {
            hadFailures = true;
        }

        // Hide superseded visible baseline recipes ONLY after the re-indexed replacement succeeded
        if (!baselineToSupersede.isEmpty()) {
            for (Map.Entry<RecipeFingerprint, List<BaselineRecipeRef>> entry : baselineToSupersede.entrySet()) {
                if (failedRecipes.contains(entry.getKey())) {
                    continue;
                }
                hideBaselineRefs(recipeManager, entry.getValue());
            }
        }

        // Roll back any newly registered input-only keys whose recipes all failed
        if (!newlyRegisteredInputKeys.isEmpty() && !failedRecipes.isEmpty()) {
            Set<CustomItemKey> stillNeededInputKeys = new HashSet<>();
            for (DesiredBinding binding : sourcesToAttach.values()) {
                if (binding.recipeFingerprint() == null || !failedRecipes.contains(binding.recipeFingerprint())) {
                    stillNeededInputKeys.addAll(binding.inputCustomKeys());
                }
            }
            for (CustomItemKey inKey : newlyRegisteredInputKeys) {
                if (!stillNeededInputKeys.contains(inKey) && !MANAGED_CUSTOM_ITEMS.containsKey(inKey)) {
                    CustomItemRegistry.unregister(inKey);
                }
            }
        }

        // 5. Commit newly attached sources that succeeded
        for (Map.Entry<SourceKey, DesiredBinding> entry : sourcesToAttach.entrySet()) {
            SourceKey sourceKey = entry.getKey();
            DesiredBinding binding = entry.getValue();

            // Detach previous binding first if this is a same-ID replacement
            if (sourcesToDetach.remove(sourceKey)) {
                detachSingleSourceUnflushed(sourceKey);
            }

            RecipeFingerprint fp = binding.recipeFingerprint();
            CustomItemKey itemKey = binding.outputCustomKey();

            boolean recipeFailed = fp != null && failedRecipes.contains(fp);
            boolean itemFailed = itemKey != null && failedCustomItems.contains(itemKey);
            if (recipeFailed || itemFailed) {
                continue;
            }

            RecipeFingerprint committedFp = null;
            if (fp != null) {
                ManagedRecipe managed = MANAGED_RECIPES.get(fp);
                if (managed != null && managed.addedToJei && !managed.hiddenInJei) {
                    managed.sources.add(sourceKey);
                    committedFp = fp;
                }
            }

            CustomItemKey committedItem = null;
            if (itemKey != null) {
                ManagedCustomItem managedItem = MANAGED_CUSTOM_ITEMS.get(itemKey);
                if (managedItem != null && managedItem.activeInJei) {
                    managedItem.sources.add(sourceKey);
                    committedItem = itemKey;
                }
            }

            if (committedFp != null || committedItem != null) {
                ACTIVE_SOURCES.put(sourceKey, new ActiveBinding(committedFp, committedItem));
            }
        }

        // 6. Detach remaining removed sources
        for (SourceKey sourceKey : sourcesToDetach) {
            detachSingleSourceUnflushed(sourceKey);
        }

        // 7. Hide unreferenced recipes and remove unreferenced custom items
        //    (passing freshlyRegisteredOutputKeys so rollback of a failed recipe also unregisters its never-used key)
        CleanupStats cleanup = flushUnreferenced(runtime, freshlyRegisteredOutputKeys);
        if (cleanup.hadFailures) {
            hadFailures = true;
        }
        return new SyncStats(recipesSynced, cleanup.recipesHidden, customItemsAdded, cleanup.customItemsRemoved, hadFailures);
    }

    private static boolean matchesBinding(ActiveBinding active, DesiredBinding desired) {
        return Objects.equals(active.recipeFingerprint(), desired.recipeFingerprint())
            && Objects.equals(active.outputCustomKey(), desired.outputCustomKey());
    }

    private static void detachSources(IJeiRuntime runtime, Collection<SourceKey> sourceKeys) {
        for (SourceKey key : sourceKeys) {
            detachSingleSourceUnflushed(key);
        }
        // Always flush so any previously failed hide/remove operation is retried immediately
        flushUnreferenced(runtime, Set.of());
    }

    private static boolean detachSingleSourceUnflushed(SourceKey sourceKey) {
        ActiveBinding prev = ACTIVE_SOURCES.remove(sourceKey);
        if (prev == null) {
            return false;
        }
        if (prev.recipeFingerprint() != null) {
            ManagedRecipe managed = MANAGED_RECIPES.get(prev.recipeFingerprint());
            if (managed != null) {
                managed.sources.remove(sourceKey);
            }
        }
        if (prev.outputCustomKey() != null) {
            ManagedCustomItem managedItem = MANAGED_CUSTOM_ITEMS.get(prev.outputCustomKey());
            if (managedItem != null) {
                managedItem.sources.remove(sourceKey);
            }
        }
        return true;
    }

    private record CleanupStats(int recipesHidden, int customItemsRemoved, boolean hadFailures) {
    }

    private static CleanupStats flushUnreferenced(IJeiRuntime runtime, Set<CustomItemKey> rollbackUnregisterKeys) {
        boolean hadFailures = false;

        // Hide any active recipes that no longer have any source
        Map<IRecipeHolderType<?>, List<ManagedRecipe>> toHideByType = new LinkedHashMap<>();
        for (ManagedRecipe managed : MANAGED_RECIPES.values()) {
            if (managed.addedToJei && !managed.hiddenInJei && managed.sources.isEmpty()) {
                toHideByType.computeIfAbsent(managed.converted.jeiType(), k -> new ArrayList<>()).add(managed);
            }
        }

        int recipesHidden = 0;
        IRecipeManager recipeManager = runtime.getRecipeManager();
        for (Map.Entry<IRecipeHolderType<?>, List<ManagedRecipe>> group : toHideByType.entrySet()) {
            int hidden = hideGroupUnchecked(recipeManager, group.getKey(), group.getValue());
            recipesHidden += hidden;
            if (hidden < group.getValue().size()) {
                hadFailures = true;
            }
        }

        // Collect custom items that are still active in JEI but no longer have any source
        List<ManagedCustomItem> itemsToRemove = new ArrayList<>();
        for (ManagedCustomItem item : MANAGED_CUSTOM_ITEMS.values()) {
            if (item.activeInJei && item.sources.isEmpty()) {
                itemsToRemove.add(item);
            }
        }

        int customItemsRemoved = 0;
        if (!itemsToRemove.isEmpty()) {
            List<ItemStack> stacksToRemove = new ArrayList<>(itemsToRemove.size());
            for (ManagedCustomItem item : itemsToRemove) {
                stacksToRemove.add(item.representative);
            }
            // Keep CustomItemRegistry intact during removeIngredientsAtRuntime so JEI removes
            // the custom UID (never falling back to the plain base item).
            // Furthermore, keep already-established identities in CustomItemRegistry for the lifetime
            // of this JEI runtime so IngredientVisibility.isIngredientVisible() stays false for removed
            // custom items and consumer recipes referencing them remain queryable!
            // Only unregister keys that were freshly registered in this exact failing transaction (rollback).
            try {
                runtime.getIngredientManager().removeIngredientsAtRuntime(VanillaTypes.ITEM_STACK, stacksToRemove);
                customItemsRemoved = stacksToRemove.size();
                for (ManagedCustomItem item : itemsToRemove) {
                    item.activeInJei = false;
                    if (rollbackUnregisterKeys.contains(item.key)) {
                        CustomItemRegistry.unregister(item.key);
                        MANAGED_CUSTOM_ITEMS.remove(item.key);
                    }
                }
            } catch (Exception e) {
                // Keep item.activeInJei = true so subsequent calls retry removal cleanly
                JeiRecipeBookSyncClient.LOGGER.debug("Failed to remove unreferenced custom items from JEI; will retry", e);
                hadFailures = true;
            }
        }

        return new CleanupStats(recipesHidden, customItemsRemoved, hadFailures);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void hideBaselineRefs(IRecipeManager recipeManager, List<BaselineRecipeRef> refs) {
        Map<IRecipeHolderType<?>, List<RecipeHolder<?>>> byType = new LinkedHashMap<>();
        for (BaselineRecipeRef ref : refs) {
            if (HIDDEN_BASELINE_HOLDERS.contains(ref.holder())) {
                continue;
            }
            byType.computeIfAbsent(ref.type(), k -> new ArrayList<>()).add(ref.holder());
        }
        for (Map.Entry<IRecipeHolderType<?>, List<RecipeHolder<?>>> entry : byType.entrySet()) {
            try {
                recipeManager.hideRecipes((IRecipeHolderType) entry.getKey(), (Collection) entry.getValue());
                HIDDEN_BASELINE_HOLDERS.addAll(entry.getValue());
            } catch (Exception e) {
                JeiRecipeBookSyncClient.LOGGER.debug("Failed to hide superseded baseline recipes in {}", entry.getKey().getUid(), e);
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int applyRecipeBatch(
        IRecipeManager recipeManager,
        Collection<ManagedRecipe> batch,
        boolean unhide,
        Set<RecipeFingerprint> failedRecipes
    ) {
        Map<IRecipeHolderType<?>, List<ManagedRecipe>> grouped = new LinkedHashMap<>();
        for (ManagedRecipe managed : batch) {
            grouped.computeIfAbsent(managed.converted.jeiType(), k -> new ArrayList<>()).add(managed);
        }

        int totalSucceeded = 0;
        boolean verifyPresenceInJei = !unhide && !Proxy.isProxyClass(recipeManager.getClass());
        for (Map.Entry<IRecipeHolderType<?>, List<ManagedRecipe>> group : grouped.entrySet()) {
            IRecipeHolderType<?> type = group.getKey();
            List<ManagedRecipe> recipes = group.getValue();
            List<RecipeHolder<?>> holders = new ArrayList<>(recipes.size());
            for (ManagedRecipe managed : recipes) {
                holders.add(managed.converted.holder());
            }
            try {
                if (unhide) {
                    recipeManager.unhideRecipes((IRecipeHolderType) type, (Collection) holders);
                } else {
                    recipeManager.addRecipes((IRecipeHolderType) type, (List) holders);
                }

                Set<Object> confirmedInJei = null;
                if (verifyPresenceInJei) {
                    try {
                        Set<Object> lookupSet = Collections.newSetFromMap(new IdentityHashMap<>());
                        recipeManager.createRecipeLookup((IRecipeHolderType) type)
                            .includeHidden()
                            .get()
                            .forEach(lookupSet::add);
                        confirmedInJei = lookupSet;
                    } catch (Exception ignored) {
                        confirmedInJei = null;
                    }
                }

                for (ManagedRecipe managed : recipes) {
                    if (confirmedInJei != null && !confirmedInJei.contains(managed.converted.holder())) {
                        failedRecipes.add(managed.fingerprint);
                        continue;
                    }
                    managed.addedToJei = true;
                    managed.hiddenInJei = false;
                    MANAGED_RECIPES.put(managed.fingerprint, managed);
                    totalSucceeded++;
                }
            } catch (Exception e) {
                JeiRecipeBookSyncClient.LOGGER.warn(
                    "Failed to {} {} recipes in JEI category {}",
                    unhide ? "unhide" : "inject",
                    recipes.size(),
                    type.getUid(),
                    e
                );
                for (ManagedRecipe managed : recipes) {
                    failedRecipes.add(managed.fingerprint);
                }
            }
        }
        return totalSucceeded;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int hideGroupUnchecked(
        IRecipeManager recipeManager,
        IRecipeHolderType<?> type,
        List<ManagedRecipe> recipes
    ) {
        List<RecipeHolder<?>> holders = new ArrayList<>(recipes.size());
        for (ManagedRecipe managed : recipes) {
            holders.add(managed.converted.holder());
        }
        try {
            recipeManager.hideRecipes((IRecipeHolderType) type, (Collection) holders);
            for (ManagedRecipe managed : recipes) {
                managed.hiddenInJei = true;
            }
            return recipes.size();
        } catch (Exception e) {
            JeiRecipeBookSyncClient.LOGGER.debug("Failed to hide recipes in JEI category {}; will retry", type.getUid(), e);
            return 0;
        }
    }
}
