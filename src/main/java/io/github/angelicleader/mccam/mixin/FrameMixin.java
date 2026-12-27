package io.github.angelicleader.mccam.mixin;

import io.github.angelicleader.mccam.McCam;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class FrameMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void mccamBeforeFrame(boolean tick, CallbackInfo ci) {
        McCam.beforeFrame();
    }

    @Inject(method = "runTick", at = @At("RETURN"))
    private void mccamFrame(boolean tick, CallbackInfo ci) {
        McCam.captureFrame();
    }
}
