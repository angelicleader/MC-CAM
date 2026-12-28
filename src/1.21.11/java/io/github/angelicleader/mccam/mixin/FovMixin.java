package io.github.angelicleader.mccam.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.angelicleader.mccam.ReplaySession;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
abstract class FovMixin {
    @Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
    private void mccamFov(Camera camera, float partialTick, boolean useFovSetting, CallbackInfoReturnable<Float> cir) {
        if (!useFovSetting) return;
        io.github.angelicleader.mccam.McCam.sampleFov(cir.getReturnValue());
        float fov = ReplaySession.overrideFov();
        if (fov > 0f) cir.setReturnValue(fov);
    }

    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void mccamHand(float partialTick, boolean sleeping, Matrix4f projection, CallbackInfo ci) {
        if (ReplaySession.hideHand()) ci.cancel();
    }

    @Inject(method = "bobView", at = @At("HEAD"), cancellable = true)
    private void mccamBobView(PoseStack poseStack, float partialTick, CallbackInfo ci) {
        if (ReplaySession.hideHand()) ci.cancel();
    }

    @Inject(method = "bobHurt", at = @At("HEAD"), cancellable = true)
    private void mccamBobHurt(PoseStack poseStack, float partialTick, CallbackInfo ci) {
        if (ReplaySession.hideHand()) ci.cancel();
    }
}
