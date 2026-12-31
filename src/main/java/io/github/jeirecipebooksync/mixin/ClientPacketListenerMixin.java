package io.github.jeirecipebooksync.mixin;

import io.github.jeirecipebooksync.RecipeBookSyncManager;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundRecipeBookAddPacket;
import net.minecraft.network.protocol.game.ClientboundRecipeBookRemovePacket;
import net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Inject(method = "handleRecipeBookAdd", at = @At("TAIL"))
    private void jeiRecipeBookSync$onRecipeBookAdd(ClientboundRecipeBookAddPacket packet, CallbackInfo ci) {
        RecipeBookSyncManager.onRecipeBookAdd(packet);
    }

    @Inject(method = "handleRecipeBookRemove", at = @At("TAIL"))
    private void jeiRecipeBookSync$onRecipeBookRemove(ClientboundRecipeBookRemovePacket packet, CallbackInfo ci) {
        RecipeBookSyncManager.onRecipeBookRemove(packet);
    }

    @Inject(method = "handleUpdateRecipes", at = @At("TAIL"))
    private void jeiRecipeBookSync$onUpdateRecipes(ClientboundUpdateRecipesPacket packet, CallbackInfo ci) {
        RecipeBookSyncManager.onUpdateRecipes(packet);
    }
}
