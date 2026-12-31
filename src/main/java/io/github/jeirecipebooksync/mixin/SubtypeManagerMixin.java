package io.github.jeirecipebooksync.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.jeirecipebooksync.CustomItemRegistry;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.IIngredientTypeWithSubtypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.library.ingredients.subtypes.SubtypeManager;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = SubtypeManager.class, remap = false)
public abstract class SubtypeManagerMixin {
    @WrapMethod(
        method = "getSubtypeData(Lmezz/jei/api/ingredients/IIngredientTypeWithSubtypes;Ljava/lang/Object;Lmezz/jei/api/ingredients/subtypes/UidContext;)Ljava/lang/Object;",
        remap = false
    )
    private <T> Object jeiRecipeBookSync$getSubtypeDataRaw(
        IIngredientTypeWithSubtypes<?, T> ingredientType,
        T ingredient,
        UidContext context,
        Operation<Object> original
    ) {
        Object result = original.call(ingredientType, ingredient, context);
        if (ingredientType == VanillaTypes.ITEM_STACK && ingredient instanceof ItemStack stack) {
            Object customKey = CustomItemRegistry.getSubtypeKey(stack);
            if (customKey != null) {
                return customKey;
            }
        }
        return result;
    }

    @WrapMethod(
        method = "getSubtypeData(Lmezz/jei/api/ingredients/IIngredientTypeWithSubtypes;Lmezz/jei/api/ingredients/ITypedIngredient;Lmezz/jei/api/ingredients/subtypes/UidContext;)Ljava/lang/Object;",
        remap = false
    )
    private <B, T> Object jeiRecipeBookSync$getSubtypeDataTyped(
        IIngredientTypeWithSubtypes<B, T> ingredientType,
        ITypedIngredient<T> typedIngredient,
        UidContext context,
        Operation<Object> original
    ) {
        Object result = original.call(ingredientType, typedIngredient, context);
        if (ingredientType == VanillaTypes.ITEM_STACK) {
            T ingredient = typedIngredient.getIngredient();
            if (ingredient instanceof ItemStack stack) {
                Object customKey = CustomItemRegistry.getSubtypeKey(stack);
                if (customKey != null) {
                    return customKey;
                }
            }
        }
        return result;
    }

    @WrapMethod(
        method = "hasSubtypes(Lmezz/jei/api/ingredients/IIngredientTypeWithSubtypes;Ljava/lang/Object;)Z",
        remap = false
    )
    private <T, B> boolean jeiRecipeBookSync$hasSubtypes(
        IIngredientTypeWithSubtypes<B, T> ingredientType,
        T ingredient,
        Operation<Boolean> original
    ) {
        if (original.call(ingredientType, ingredient)) {
            return true;
        }
        return ingredientType == VanillaTypes.ITEM_STACK
            && ingredient instanceof ItemStack stack
            && CustomItemRegistry.hasCustomVariants(stack.getItem());
    }
}
