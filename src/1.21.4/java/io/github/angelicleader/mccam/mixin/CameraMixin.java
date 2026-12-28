package io.github.angelicleader.mccam.mixin;

import io.github.angelicleader.mccam.McCam;
import io.github.angelicleader.mccam.ReplaySession;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
abstract class CameraMixin {
    @Shadow protected abstract void setRotation(float yaw,float pitch);
    @Shadow protected abstract void setPosition(double x,double y,double z);

    // Override after vanilla ticks and interpolation, so even a paused frame is stationary.
    @Inject(method="setup",at=@At("RETURN"))
    private void mccamLock(CallbackInfo ci) {
        var lock=ReplaySession.lockedCamera();
        if(lock!=null) {
            setRotation(lock.yaw(),lock.pitch());
            setPosition(lock.x(),lock.y(),lock.z());
        } else {
            Camera c=(Camera)(Object)this;
            if(!c.isDetached()) McCam.sampleView(c.getPosition(),c.getYRot(),c.getXRot());
        }
    }
}

