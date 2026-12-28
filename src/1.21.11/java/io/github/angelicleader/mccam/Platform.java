package io.github.angelicleader.mccam;

import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import io.github.angelicleader.mccam.mixin.PacketListenerAccess;
import io.github.angelicleader.mccam.mixin.PlayerInfoAccess;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.ClientRecipeBook;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ClientRegistryLayer;
import net.minecraft.client.multiplayer.CommonListenerCookie;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.ServerLinks;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.stats.StatsCounter;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.ticks.LevelChunkTicks;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class Platform {
    record ReplayWorld(ClientLevel level, ClientPacketListener listener, LocalPlayer viewer, MultiPlayerGameMode gameMode) {}

    static KeyMapping register() {
        return KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.mccam.open", InputConstants.KEY_P, KeyMapping.Category.MISC));
    }

    static void add(Screen screen, Button button) { Screens.getButtons(screen).add(button); }
    static Screen screen(Minecraft mc) { return mc.screen; }
    static void open(Minecraft mc, Screen screen) { mc.setScreen(screen); }
    static void notify(Minecraft mc, String text) { mc.gui.setOverlayMessage(Component.literal(text), false); }
    static boolean hidden(Minecraft mc) { return mc.options.hideGui; }
    static void hidden(Minecraft mc, boolean value) { mc.options.hideGui = value; }
    static final int RELATIVE=org.lwjgl.glfw.GLFW.GLFW_CURSOR_DISABLED;
    static int cursorMode(Minecraft mc) {
        return org.lwjgl.glfw.GLFW.glfwGetInputMode(window(mc),org.lwjgl.glfw.GLFW.GLFW_CURSOR);
    }
    static void cursor(Minecraft mc,int mode) {
        org.lwjgl.glfw.GLFW.glfwSetInputMode(window(mc),org.lwjgl.glfw.GLFW.GLFW_CURSOR,mode);
    }
    static boolean overlay(Minecraft mc) {return mc.getOverlay()!=null;}
    static long window(Minecraft mc) {return mc.getWindow().handle();}
    static boolean capturePixels(Minecraft mc,Recording owner,long ms) {
        var target=mc.getMainRenderTarget();
        var texture=target.getColorTexture();
        int w=target.width,h=target.height;
        if(texture==null || texture.getFormat().pixelSize()!=4 || w<=0 || h<=0)return false;
        try {
            var device=com.mojang.blaze3d.systems.RenderSystem.getDevice();
            var encoder=device.createCommandEncoder();
            var buffer=device.createBuffer(()->"MC-CAM readback",
                    com.mojang.blaze3d.buffers.GpuBuffer.USAGE_MAP_READ |
                    com.mojang.blaze3d.buffers.GpuBuffer.USAGE_COPY_DST,4L*w*h);
            try {
                encoder.copyTextureToBuffer(texture,buffer,0L,()->{
                    try(buffer;var mapped=encoder.mapBuffer(buffer,true,false)) {
                        owner.receivePixels(ms,w,h,mapped.data());
                    } catch(Exception e){owner.retryWithScreenshot(e);}
                },0);
            } catch(RuntimeException e) {
                buffer.close();
                throw e;
            }
        } catch(RuntimeException e){owner.retryWithScreenshot(e);}
        return true;
    }

    static void capture(Minecraft mc, Consumer<NativeImage> consumer) {
        Screenshot.takeScreenshot(mc.getMainRenderTarget(), consumer);
    }

    static void forEachLoadedChunk(ClientLevel level, Consumer<LevelChunk> consumer) {
        AtomicReferenceArray<LevelChunk> array = level.getChunkSource().storage.chunks;
        int len = array.length();
        for (int i = 0; i < len; i++) {
            LevelChunk chunk = array.get(i);
            if (chunk != null && !chunk.isEmpty()) consumer.accept(chunk);
        }
    }

    private static RegistryAccess.Frozen cachedRegistries;

    static RegistryAccess.Frozen createReplayRegistries(Minecraft mc) {
        if (cachedRegistries != null) return cachedRegistries;
        var layers = ClientRegistryLayer.createRegistryAccess();
        var staticAccess = layers.getAccessForLoading(ClientRegistryLayer.REMOTE);
        var vanilla = ServerPacksSource.createVanillaPackSource();
        try (var rm = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(vanilla))) {
            var tags = net.minecraft.tags.TagLoader.loadTagsForExistingRegistries(rm, staticAccess);
            var lookups = net.minecraft.tags.TagLoader.buildUpdatedLookups(staticAccess, tags);
            var loaded = RegistryDataLoader.load(rm, lookups, RegistryDataLoader.WORLDGEN_REGISTRIES);
            cachedRegistries = layers.replaceFrom(ClientRegistryLayer.REMOTE, loaded).compositeAccess();
            return cachedRegistries;
        }
    }

    static ReplayWorld createReplayLevel(Minecraft mc, RegistryAccess.Frozen registries, String dimensionId, int viewDistance) {
        Connection conn = new Connection(PacketFlow.CLIENTBOUND) {
            @Override public void send(Packet<?> packet) {}
            @Override public void send(Packet<?> packet, io.netty.channel.ChannelFutureListener listener) {}
            @Override public void send(Packet<?> packet, io.netty.channel.ChannelFutureListener listener, boolean flush) {}
            // The offline replay has no Netty channel. Never call Connection's channel close.
            private boolean connected = true;
            @Override public boolean isConnected() { return connected; }
            @Override public void disconnect(Component reason) { connected = false; }
            @Override public void disconnect(net.minecraft.network.DisconnectionDetails reason) { connected = false; }
            @Override public boolean isMemoryConnection() { return true; }
            @Override public void handleDisconnection() {}
        };
        var telemetry = mc.getTelemetryManager().createWorldSessionManager(false, null, null);
        var cookie = new CommonListenerCookie(
                new LevelLoadTracker(),
                mc.getGameProfile(),
                telemetry,
                registries,
                FeatureFlags.VANILLA_SET,
                "MC-CAM Replay",
                null, null,
                Map.of(), null, Map.of(),
                ServerLinks.EMPTY,
                Map.of(), false
        );
        ClientPacketListener listener = new ClientPacketListener(mc, conn, cookie);
        ResourceKey<Level> dimKey = resolveLevelKey(dimensionId);
        Holder<DimensionType> dimType = resolveDimensionType(registries, dimKey);
        var levelData = new ClientLevel.ClientLevelData(Difficulty.PEACEFUL, false, false);
        int dist = Math.clamp(viewDistance, 8, 32);
        ClientLevel level = new ClientLevel(listener, levelData, dimKey, dimType, dist, dist,
                mc.levelRenderer, false, 0L, 0);
        ((PacketListenerAccess) listener).mccamSetLevel(level);
        ((PacketListenerAccess) listener).mccamSetLevelData(levelData);
        mc.setLevel(level);
        LocalPlayer viewer = new LocalPlayer(mc, level, listener, new StatsCounter(), new ClientRecipeBook(), Input.EMPTY, false) {
            @Override public int getArmorValue() {return ReplaySession.armorPoints();}
            // The offline camera player is not ticked by the server, so its swap timer stays at zero.
            @Override public float getItemSwapScale(float partialTick) {return 1f;}
        };
        viewer.setId(-1000);
        viewer.noPhysics = true;
        viewer.setNoGravity(true);
        viewer.setInvisible(true);
        viewer.getAbilities().mayfly = true;
        viewer.getAbilities().flying = true;
        viewer.getAbilities().invulnerable = true;
        viewer.getAbilities().setFlyingSpeed(0.05f);
        mc.player = viewer;
        MultiPlayerGameMode gm = new MultiPlayerGameMode(mc, listener);
        gm.setLocalMode(GameType.SPECTATOR);
        mc.gameMode = gm;
        mc.setCameraEntity(viewer);
        return new ReplayWorld(level, listener, viewer, gm);
    }

    private static ResourceKey<Level> resolveLevelKey(String id) {
        if ("minecraft:the_nether".equals(id)) return Level.NETHER;
        if ("minecraft:the_end".equals(id)) return Level.END;
        return Level.OVERWORLD;
    }

    private static Holder<DimensionType> resolveDimensionType(RegistryAccess.Frozen registries, ResourceKey<Level> levelKey) {
        var reg = registries.lookupOrThrow(Registries.DIMENSION_TYPE);
        ResourceKey<DimensionType> typeKey = levelKey == Level.NETHER ? BuiltinDimensionTypes.NETHER
                : levelKey == Level.END ? BuiltinDimensionTypes.END : BuiltinDimensionTypes.OVERWORLD;
        return reg.get(typeKey).orElseGet(() -> reg.getOrThrow(BuiltinDimensionTypes.OVERWORLD));
    }

    static List<Holder<Biome>> resolveBiomes(RegistryAccess.Frozen registries, List<String> names) {
        var reg = registries.lookupOrThrow(Registries.BIOME);
        Holder<Biome> plains = reg.get(Biomes.PLAINS).orElseGet(() -> reg.listElements().findFirst().orElseThrow());
        List<Holder<Biome>> out = new ArrayList<>(Math.max(1, names.size()));
        for (String name : names) {
            try {
                var opt = reg.get(ResourceKey.create(Registries.BIOME, Identifier.parse(name)));
                out.add(opt.isPresent() ? opt.get() : plains);
            } catch (Exception e) {
                out.add(plains);
            }
        }
        if (out.isEmpty()) out.add(plains);
        return out;
    }

    private static final byte[] FULL_SKY_LIGHT = createFullLight();
    private static byte[] createFullLight() {
        byte[] a = new byte[2048];
        Arrays.fill(a, (byte) 0xFF);
        return a;
    }

    static boolean installChunk(Minecraft mc, ClientLevel level, ClientPacketListener listener, int cx, int cz,
                                Scene scene, List<BlockState> blockPalette, List<Holder<Biome>> biomePalette,
                                Map<Scene.Cell, BlockState> modMap) {
        var cache = level.getChunkSource();
        var storage = cache.storage;
        if (!storage.inRange(cx, cz)) return false;

        int sectionCount = level.getSectionsCount();
        PalettedContainerFactory factory = PalettedContainerFactory.create(level.registryAccess());
        LevelChunkSection[] sections = new LevelChunkSection[sectionCount];
        Holder<Biome> defaultBiome = biomePalette.getFirst();
        boolean anyBlocks = false;
        int highestSolidSy = Integer.MIN_VALUE;

        for (int s = 0; s < sectionCount; s++) {
            int sy = level.getSectionYFromSectionIndex(s);
            Scene.Cell secKey = new Scene.Cell(cx, sy, cz);
            char[] blocks = scene.map.get(secKey);
            char[] biomes = scene.sectionBiomes.get(secKey);
            PalettedContainer<BlockState> stateContainer = factory.createForBlockStates();
            PalettedContainer<Holder<Biome>> biomeContainer = factory.createForBiomes();

            if (blocks != null) {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            int idx = x | (z << 4) | (y << 8);
                            int pid = blocks[idx];
                            if (pid > 0 && pid < blockPalette.size()) {
                                BlockState st = blockPalette.get(pid);
                                if (st != null && !st.isAir()) {
                                    stateContainer.set(x, y, z, st);
                                    anyBlocks = true;
                                }
                            }
                        }
                    }
                }
            }
            if (biomes != null) {
                for (int qy = 0; qy < 4; qy++) {
                    for (int qz = 0; qz < 4; qz++) {
                        for (int qx = 0; qx < 4; qx++) {
                            int bid = biomes[qx | (qz << 2) | (qy << 4)];
                            Holder<Biome> bh = bid < biomePalette.size() ? biomePalette.get(bid) : defaultBiome;
                            biomeContainer.set(qx, qy, qz, bh);
                        }
                    }
                }
            }
            LevelChunkSection sec = new LevelChunkSection(stateContainer, biomeContainer);
            sec.recalcBlockCounts();
            if (!sec.hasOnlyAir()) highestSolidSy = sy;
            sections[s] = sec;
        }

        // Apply non-destructive project block edits for this chunk.
        if (modMap != null && !modMap.isEmpty()) {
            for (var e : modMap.entrySet()) {
                Scene.Cell c = e.getKey();
                if ((c.x() >> 4) != cx || (c.z() >> 4) != cz) continue;
                int si = level.getSectionIndex(c.y());
                if (si >= 0 && si < sectionCount) {
                    BlockState st = e.getValue() == null ? Blocks.AIR.defaultBlockState() : e.getValue();
                    sections[si].setBlockState(c.x() & 15, c.y() & 15, c.z() & 15, st, false);
                    if (!st.isAir()) {
                        anyBlocks = true;
                        int sy = level.getSectionYFromSectionIndex(si);
                        if (sy > highestSolidSy) highestSolidSy = sy;
                    }
                }
            }
        }

        if (!anyBlocks && !scene.hasChunkBounds) return false;

        // Route through vanilla replaceWithPacketData so Sodium/Iris ChunkTracker receives HAS_CHUNK_DATA (bit 1).
        var chunkBuf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        LevelChunk chunk;
        try {
            for (LevelChunkSection sec : sections) {
                sec.recalcBlockCounts();
                sec.write(chunkBuf);
            }
            chunk = cache.replaceWithPacketData(cx, cz, chunkBuf, Map.of(), out -> {});
        } finally {
            chunkBuf.release();
        }
        if (chunk == null) return false;
        chunk.setLoaded(true);

        // Route lighting through enableChunkLight + applyLightData so Sodium/Iris receives HAS_LIGHT_DATA (bit 2).
        var pAccess = (PacketListenerAccess) listener;
        pAccess.mccamEnableChunkLight(chunk, cx, cz);

        var lightEngine = cache.getLightEngine();
        boolean hasAnyRecordedLight = false;
        for (int s = 0; s < sectionCount; s++) {
            int sy = level.getSectionYFromSectionIndex(s);
            Scene.Cell secKey = new Scene.Cell(cx, sy, cz);
            if (scene.skyLight.containsKey(secKey) || scene.blockLight.containsKey(secKey)) {
                hasAnyRecordedLight = true;
                break;
            }
        }
        int lightCount = lightEngine.getLightSectionCount();
        int minLightY = lightEngine.getMinLightSection();
        BitSet skyMask = new BitSet(lightCount), emptySkyMask = new BitSet(lightCount);
        BitSet blockMask = new BitSet(lightCount), emptyBlockMask = new BitSet(lightCount);
        List<byte[]> skyUpdates = new ArrayList<>();
        List<byte[]> blockUpdates = new ArrayList<>();
        for (int i = 0; i < lightCount; i++) {
            int sy = minLightY + i;
            Scene.Cell secKey = new Scene.Cell(cx, sy, cz);
            byte[] sky = scene.skyLight.get(secKey);
            if (sky != null) {
                skyMask.set(i);
                skyUpdates.add(sky);
            } else if (!hasAnyRecordedLight || sy > highestSolidSy) {
                skyMask.set(i);
                skyUpdates.add(FULL_SKY_LIGHT);
            } else {
                emptySkyMask.set(i);
            }
            byte[] blk = scene.blockLight.get(secKey);
            if (blk != null) {
                blockMask.set(i);
                blockUpdates.add(blk);
            } else {
                emptyBlockMask.set(i);
            }
        }
        var lightBuf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try {
            lightBuf.writeBitSet(skyMask);
            lightBuf.writeBitSet(blockMask);
            lightBuf.writeBitSet(emptySkyMask);
            lightBuf.writeBitSet(emptyBlockMask);
            lightBuf.writeCollection(skyUpdates, (b, arr) -> b.writeByteArray(arr));
            lightBuf.writeCollection(blockUpdates, (b, arr) -> b.writeByteArray(arr));
            var lightData = new net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData(lightBuf, cx, cz);
            pAccess.mccamApplyLightData(cx, cz, lightData, false);
        } finally {
            lightBuf.release();
        }
        chunk.setLightCorrect(true);

        // Install recorded block entities in this chunk.
        for (var e : scene.blockEntities.entrySet()) {
            Scene.Cell pos = e.getKey();
            if ((pos.x() >> 4) != cx || (pos.z() >> 4) != cz) continue;
            BlockPos bp = new BlockPos(pos.x(), pos.y(), pos.z());
            installBlockEntity(level, bp, chunk.getBlockState(bp), e.getValue());
        }

        ChunkPos cp = new ChunkPos(cx, cz);
        mc.levelRenderer.onChunkReadyToRender(cp);
        for (int s = 0; s < sectionCount; s++) {
            if (!sections[s].hasOnlyAir()) {
                mc.levelRenderer.setSectionDirty(cx, level.getSectionYFromSectionIndex(s), cz);
            }
        }
        return true;
    }

    static void installBlockEntity(ClientLevel level, BlockPos pos, BlockState state, byte[] nbtBytes) {
        if (nbtBytes == null || nbtBytes.length == 0) {
            level.removeBlockEntity(pos);
            return;
        }
        CompoundTag tag = Assets.readTag(nbtBytes);
        if (tag == null) return;
        try {
            BlockEntity be = BlockEntity.loadStatic(pos, state, tag, level.registryAccess());
            if (be != null) level.setBlockEntity(be);
        } catch (Exception e) {
            McCam.LOG.debug("Skipped block entity at {}", pos, e);
        }
    }

    static void setWorldTime(ClientLevel level, long dayTime) {
        level.getLevelData().setDayTime(dayTime);
    }

    static void setRain(ClientLevel level, float rain, float thunder) {
        level.setRainLevel(rain);
        level.setThunderLevel(thunder);
    }

    static void markSectionDirty(Minecraft mc, int cx, int sy, int cz) {
        mc.levelRenderer.setSectionDirtyWithNeighbors(cx, sy, cz);
    }

    static void markAllDirty(Minecraft mc) {
        mc.levelRenderer.needsUpdate();
        mc.levelRenderer.allChanged();
    }

    static void invalidateOcclusion(Minecraft mc) {
        mc.levelRenderer.needsUpdate();
    }

    static void clearLevel(Minecraft mc) {
        mc.disconnectFromWorld(Component.literal("MC-CAM"));
    }

    static PlayerInfo registerPlayerInfo(ClientPacketListener listener, UUID uuid, String name, Supplier<PlayerSkin> skinSupplier) {
        GameProfile profile = new GameProfile(uuid, name);
        PlayerInfo info = new PlayerInfo(profile, false);
        if (skinSupplier != null) ((PlayerInfoAccess) info).mccamSkinLookup(skinSupplier);
        ((PacketListenerAccess) listener).mccamPlayerInfo().put(uuid, info);
        return info;
    }

    static int selected(net.minecraft.client.player.AbstractClientPlayer player) {
        return player.getInventory().getSelectedSlot();
    }
    static void selected(LocalPlayer player,int slot) {
        player.getInventory().setSelectedSlot(slot);
    }

    static void setOldPosRot(Entity e, double x, double y, double z, float yaw, float pitch) {
        e.xo = x; e.yo = y; e.zo = z;
        e.xOld = x; e.yOld = y; e.zOld = z;
        e.yRotO = yaw; e.xRotO = pitch;
        if (e instanceof LivingEntity lv) {
            lv.yHeadRotO = yaw;
            lv.yBodyRotO = yaw;
        }
    }

    static void setSwing(LivingEntity e, boolean main, boolean off) {
        if (main) e.swing(InteractionHand.MAIN_HAND);
        else if (off) e.swing(InteractionHand.OFF_HAND);
    }

    static void openFolder(Path dir) {
        try {
            net.minecraft.util.Util.getPlatform().openPath(dir);
        } catch (Exception e) {
            McCam.LOG.warn("Cannot open folder {}", dir, e);
        }
    }

    static int chunkX(ChunkPos cp) { return cp.x; }
    static int chunkZ(ChunkPos cp) { return cp.z; }
    static int swingHand(net.minecraft.client.player.AbstractClientPlayer p) {
        if (!p.swinging) return 0;
        return p.swingingArm == InteractionHand.OFF_HAND ? 2 : 1;
    }
    static int renderHeight(Minecraft mc) { return mc.getMainRenderTarget().height; }
    static void setVsync(Minecraft mc, boolean on) { mc.getWindow().updateVsync(on); }
    static void setTitle(Minecraft mc, String title) { mc.getWindow().setTitle(title); }
    static void updateWalk(net.minecraft.world.entity.WalkAnimationState anim, float speed) { anim.update(speed, 0.4f, 1.0f); }
    static boolean ctrlDown(Minecraft mc) {
        long win = mc.getWindow().handle();
        return org.lwjgl.glfw.GLFW.glfwGetKey(win, org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_CONTROL) == org.lwjgl.glfw.GLFW.GLFW_PRESS
                || org.lwjgl.glfw.GLFW.glfwGetKey(win, org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT_CONTROL) == org.lwjgl.glfw.GLFW.GLFW_PRESS;
    }
}
