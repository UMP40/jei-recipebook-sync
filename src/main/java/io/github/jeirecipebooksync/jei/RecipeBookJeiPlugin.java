package io.github.jeirecipebooksync.jei;

import io.github.jeirecipebooksync.JeiRecipeBookSyncClient;
import io.github.jeirecipebooksync.RecipeBookSyncManager;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.Identifier;

public final class RecipeBookJeiPlugin implements IModPlugin {
    private static final Identifier PLUGIN_UID =
        Identifier.fromNamespaceAndPath(JeiRecipeBookSyncClient.MOD_ID, "jei_plugin");

    @Override
    public Identifier getPluginUid() {
        return PLUGIN_UID;
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        RecipeBookSyncManager.onJeiRuntimeAvailable(jeiRuntime);
    }

    @Override
    public void onRuntimeUnavailable() {
        RecipeBookSyncManager.onJeiRuntimeUnavailable();
    }
}
