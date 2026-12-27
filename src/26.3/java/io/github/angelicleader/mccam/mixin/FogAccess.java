package io.github.angelicleader.mccam.mixin;

import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FogRenderer.class)
public interface FogAccess {
    @Accessor("fogEnabled") static boolean mccamEnabled() { throw new AssertionError(); }
    @Accessor("fogEnabled") static void mccamEnabled(boolean enabled) { throw new AssertionError(); }
}
