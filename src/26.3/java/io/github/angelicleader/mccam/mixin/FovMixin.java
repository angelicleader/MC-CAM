package io.github.angelicleader.mccam.mixin;

import io.github.angelicleader.mccam.ReplaySession;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
abstract class FovMixin {
    @Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
    private void mccamFov(CallbackInfoReturnable<Float> cir) {
        io.github.angelicleader.mccam.McCam.sampleFov(cir.getReturnValue());
        float fov = ReplaySession.overrideFov();
        if (fov > 0f) cir.setReturnValue(fov);
    }
}
