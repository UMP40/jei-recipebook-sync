package io.github.jeirecipebooksync.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import mezz.jei.common.chat.JeiChatItemLinkHover;
import mezz.jei.common.input.UserInput;
import mezz.jei.common.input.interaction.IInputInteraction;
import mezz.jei.gui.input.handlers.ChatCommands;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * Backports the fix for mezz/JustEnoughItems#4599 to JEI on Minecraft 26.2:
 * Do not let JEI's Left-Click "Show Recipes" binding consume mouse clicks on chat components
 * that have an explicit ClickEvent (e.g., server command buttons that also carry a show_item hover).
 */
@Mixin(value = ChatCommands.class, remap = false)
public abstract class ChatCommandsMixin {
    @Inject(
        method = "prepareChatLinkAction(Lnet/minecraft/client/gui/screens/Screen;Lmezz/jei/common/input/UserInput;Lmezz/jei/gui/input/handlers/ChatCommands$Action;)Ljava/util/Optional;",
        at = @At("HEAD"),
        cancellable = true,
        require = 0
    )
    private void jeiRecipeBookSync$allowExplicitChatClickEvents(
        Screen screen,
        UserInput input,
        @Coerce Object action,
        CallbackInfoReturnable<Optional<IInputInteraction>> cir
    ) {
        if (screen instanceof ChatScreen chat
            && input.ifMouseEvent((event, doubleClick) -> event.button() == InputConstants.MOUSE_BUTTON_LEFT)
            && JeiChatItemLinkHover.getHoveredStyle(chat, input.getMouseX(), input.getMouseY())
                .filter(style -> style.getClickEvent() != null)
                .isPresent()) {
            cir.setReturnValue(Optional.empty());
        }
    }
}
