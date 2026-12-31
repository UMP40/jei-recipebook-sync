package io.github.jeirecipebooksync;

import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.ItemLore;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Stable identity key for server-customized items produced by datapack recipes
 * (including furniture/decor items distinguished by item_model, custom_model_data,
 * profile, entity_data, block_entity_data, block_state, custom_data, names, lore, etc.).
 *
 * Deliberately ignores:
 * - transient gameplay components (damage, enchantments, repair cost, empty lore, stack count)
 *   so worn/enchanted/damaged custom items still match their recipe and JEI ingredient entry;
 * - vanilla-only subtype items whose non-transient components are already handled natively by JEI
 *   (e.g. plain healing potions, enchanted books, vanilla paintings, vanilla firework stars)
 *   so their existing JEI UIDs and recipes are never altered.
 */
public record CustomItemKey(
    Item item,
    DataComponentPatch identityPatch
) {
    private static final Set<DataComponentType<?>> POTION_ONLY = Set.of(DataComponents.POTION_CONTENTS);
    private static final Set<DataComponentType<?>> SHIELD_ONLY = Set.of(DataComponents.BASE_COLOR, DataComponents.BANNER_PATTERNS);

    private static Set<DataComponentType<?>> vanillaSubtypeComponents(Item item) {
        if (item == Items.POTION
            || item == Items.SPLASH_POTION
            || item == Items.LINGERING_POTION
            || item == Items.TIPPED_ARROW) {
            return POTION_ONLY;
        }
        if (item == Items.ENCHANTED_BOOK) {
            return Set.of(DataComponents.STORED_ENCHANTMENTS);
        }
        if (item == Items.LIGHT) {
            return Set.of(DataComponents.BLOCK_STATE);
        }
        if (item == Items.PAINTING) {
            return Set.of(DataComponents.PAINTING_VARIANT);
        }
        if (item == Items.GOAT_HORN) {
            return Set.of(DataComponents.INSTRUMENT);
        }
        if (item == Items.FIREWORK_ROCKET) {
            return Set.of(DataComponents.FIREWORKS);
        }
        if (item == Items.FIREWORK_STAR) {
            return Set.of(DataComponents.FIREWORK_EXPLOSION);
        }
        if (item == Items.SUSPICIOUS_STEW) {
            return Set.of(DataComponents.SUSPICIOUS_STEW_EFFECTS);
        }
        if (item == Items.OMINOUS_BOTTLE) {
            return Set.of(DataComponents.OMINOUS_BOTTLE_AMPLIFIER);
        }
        if (item == Items.SHIELD) {
            return SHIELD_ONLY;
        }
        if (item == Items.DECORATED_POT) {
            return Set.of(DataComponents.POT_DECORATIONS);
        }
        return Set.of();
    }

    private static boolean isTransientComponent(DataComponentType<?> type) {
        return type == DataComponents.DAMAGE
            || type == DataComponents.ENCHANTMENTS
            || type == DataComponents.REPAIR_COST;
    }

    private static boolean hasOnlyVanillaSubtypeComponents(Item item, DataComponentPatch normalized) {
        Set<DataComponentType<?>> vanillaHandled = vanillaSubtypeComponents(item);
        if (vanillaHandled.isEmpty()) {
            return false;
        }
        for (Map.Entry<DataComponentType<?>, Optional<?>> entry : normalized.entrySet()) {
            if (entry.getValue().isEmpty() || !vanillaHandled.contains(entry.getKey())) {
                return false;
            }
            // JEI's PotionSubtypeInterpreter only inspects PotionContents.potion(),
            // ignoring customColor, customEffects, and customName.
            if (entry.getKey() == DataComponents.POTION_CONTENTS) {
                Object val = entry.getValue().get();
                if (!(val instanceof PotionContents contents)
                    || contents.potion().isEmpty()
                    || contents.customColor().isPresent()
                    || !contents.customEffects().isEmpty()
                    || contents.customName().isPresent()) {
                    return false;
                }
            }
        }
        return true;
    }

    public static @Nullable CustomItemKey fromStack(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        DataComponentPatch patch = stack.getComponentsPatch();
        if (patch.isEmpty()) {
            return null;
        }
        DataComponentPatch normalized = patch.forget(CustomItemKey::isTransientComponent);
        if (normalized.isEmpty()) {
            return null;
        }
        ItemLore lore = normalized.get(DataComponentMap.EMPTY, DataComponents.LORE);
        if (lore != null && lore.lines().isEmpty()) {
            normalized = normalized.forget(type -> type == DataComponents.LORE);
            if (normalized.isEmpty()) {
                return null;
            }
        }
        if (hasOnlyVanillaSubtypeComponents(stack.getItem(), normalized)) {
            return null;
        }
        return new CustomItemKey(stack.getItem(), normalized);
    }
}
