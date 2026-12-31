package io.github.jeirecipebooksync;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks custom-component items discovered from server-sent recipes.
 * Queried by SubtypeManagerMixin so JEI treats those server custom items as distinct
 * searchable ingredients with their own recipe lookups, without affecting ordinary
 * vanilla items or pre-existing JEI subtype items.
 */
public final class CustomItemRegistry {
    private static final Set<CustomItemKey> REGISTERED_KEYS = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<Item, Set<CustomItemKey>> KEYS_BY_ITEM = new ConcurrentHashMap<>();

    private CustomItemRegistry() {
    }

    /**
     * Registers a custom recipe output item if it carries custom identity components.
     *
     * @return true if this custom item key was newly registered
     */
    public static boolean register(ItemStack stack) {
        CustomItemKey key = CustomItemKey.fromStack(stack);
        return key != null && register(key);
    }

    public static boolean register(CustomItemKey key) {
        if (!REGISTERED_KEYS.add(key)) {
            return false;
        }
        KEYS_BY_ITEM.compute(key.item(), (item, set) -> {
            Set<CustomItemKey> target = set != null ? set : ConcurrentHashMap.newKeySet();
            target.add(key);
            return target;
        });
        return true;
    }

    public static boolean unregister(CustomItemKey key) {
        if (!REGISTERED_KEYS.remove(key)) {
            return false;
        }
        KEYS_BY_ITEM.computeIfPresent(key.item(), (item, set) -> {
            set.remove(key);
            return set.isEmpty() ? null : set;
        });
        return true;
    }

    public static boolean isRegistered(CustomItemKey key) {
        return REGISTERED_KEYS.contains(key);
    }

    public static @Nullable Object getSubtypeKey(ItemStack stack) {
        if (stack.isEmpty() || !KEYS_BY_ITEM.containsKey(stack.getItem())) {
            return null;
        }
        CustomItemKey key = CustomItemKey.fromStack(stack);
        if (key == null) {
            return null;
        }
        return REGISTERED_KEYS.contains(key) ? key : null;
    }

    public static boolean hasCustomVariants(Item item) {
        return KEYS_BY_ITEM.containsKey(item);
    }

    public static void clear() {
        REGISTERED_KEYS.clear();
        KEYS_BY_ITEM.clear();
    }
}
