package io.github.angelicleader.mccam.mixin;

import io.github.angelicleader.mccam.McCam;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(Minecraft.class)
abstract class FrameMixin {
    @Inject(method="runTick", at=@At("RETURN"))
    private void mccamFrame(boolean tick, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        McCam.captureFrame();
    }
}
