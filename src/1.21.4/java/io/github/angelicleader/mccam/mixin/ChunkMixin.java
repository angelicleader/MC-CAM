package io.github.angelicleader.mccam.mixin;

import io.github.angelicleader.mccam.McCam;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
abstract class ChunkMixin {
    @Inject(method="setBlockState", at=@At("RETURN"))
    private void mccamChange(BlockPos pos,BlockState value,boolean moving,CallbackInfoReturnable<BlockState> result) {
        if(result.getReturnValue()!=null) McCam.changed((LevelChunk)(Object)this,pos,value);
    }
}
