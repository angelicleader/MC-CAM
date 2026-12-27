package io.github.angelicleader.mccam.mixin;

import io.github.angelicleader.mccam.McCam;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Map;
import java.util.function.Consumer;

@Mixin(ClientChunkCache.class)
abstract class ChunkCacheMixin {
    @Shadow @Final ClientLevel level;

    @Inject(method = "replaceWithPacketData", at = @At("RETURN"))
    private void mccamChunkPacket(int x, int z, FriendlyByteBuf buf, Map<Heightmap.Types, long[]> heightmaps,
                                  Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> blockEntities,
                                  CallbackInfoReturnable<LevelChunk> cir) {
        if (cir.getReturnValue() != null) McCam.chunkLoaded(level, x, z);
    }
}
