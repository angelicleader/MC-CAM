package io.github.angelicleader.mccam.mixin;

import io.github.angelicleader.mccam.McCam;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MessageSignature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChatComponent.class)
abstract class ChatMixin {
    @Inject(method="addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/GuiMessageTag;)V",at=@At("RETURN"))
    private void mccamChat(Component message,MessageSignature signature,net.minecraft.client.GuiMessageTag tag,CallbackInfo ci){
        McCam.message(message);
    }
}

