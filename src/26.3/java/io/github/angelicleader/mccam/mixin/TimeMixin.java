package io.github.angelicleader.mccam.mixin;

import net.minecraft.client.ClientClockManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientClockManager.ClientClockInstance.class)
abstract class TimeMixin {
    @Inject(method = "totalTicks", at = @At("HEAD"), cancellable = true)
    private void mccamTime(CallbackInfoReturnable<Long> cir) {
        long time = io.github.angelicleader.mccam.McCam.time();
        if (time >= 0) cir.setReturnValue(time);
    }
}
