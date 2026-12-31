package io.github.jeirecipebooksync;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class JeiRecipeBookSyncClient implements ClientModInitializer {
    public static final String MOD_ID = "jei_recipebook_sync";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitializeClient() {
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
            client.execute(RecipeBookSyncManager::onDisconnect)
        );
        LOGGER.info("JEI RecipeBook Sync initialized (syncing server Recipe Book entries to JEI + JEI #4599 chat click fix).");
    }
}
