package io.github.angelicleader.mccam.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import java.util.Map;
import java.util.UUID;

@Mixin(ClientPacketListener.class)
public interface PacketListenerAccess {
    @Accessor("playerInfoMap") Map<UUID, PlayerInfo> mccamPlayerInfo();
    @Accessor("level") void mccamSetLevel(ClientLevel level);
    @Accessor("levelData") void mccamSetLevelData(ClientLevel.ClientLevelData levelData);
    @Invoker("applyLightData") void mccamApplyLightData(int x, int z, ClientboundLightUpdatePacketData data, boolean trustEdges);
    @Invoker("enableChunkLight") void mccamEnableChunkLight(LevelChunk chunk, int x, int z);
}
