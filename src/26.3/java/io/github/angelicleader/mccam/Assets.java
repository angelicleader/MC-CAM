package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.ClientAsset;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.Optional;
import java.util.function.Supplier;

final class Assets {
    static Identifier id(String path) { return Identifier.parse(path); }
    static Identifier skin(AbstractClientPlayer player) { return player.getSkin().body().texturePath(); }

    static Scene.Skin readSkin(AbstractClientPlayer player, Identifier path) {
        var mc = Minecraft.getInstance();
        boolean slim = player.getSkin().model() == PlayerModelType.SLIM;
        try {
            var resource = mc.getResourceManager().getResource(path);
            if (resource.isPresent()) {
                try (var stream = resource.get().open(); var image = NativeImage.read(stream)) {
                    return decodeSkin(image, slim);
                }
            }
            if (mc.getTextureManager().getTexture(path) instanceof DynamicTexture texture && texture.getPixels() != null)
                return decodeSkin(texture.getPixels(), slim);
        } catch (Exception e) {
            McCam.LOG.debug("Skin unavailable {}", path, e);
        }
        return null;
    }

    static Scene.Skin decodeSkin(NativeImage img, boolean slim) {
        int[] pixels = new int[4096];
        int w = img.getWidth(), h = img.getHeight();
        for (int i = 0; i < 4096; i++) {
            pixels[i] = img.getPixel((i % 64) * w / 64, (i / 64) * h / 64);
        }
        return new Scene.Skin(slim, pixels);
    }

    record RegisteredSkin(Identifier id, Supplier<PlayerSkin> supplier) {}

    static RegisteredSkin registerSkin(Minecraft mc, String key, Scene.Skin skin) {
        Identifier id = Identifier.fromNamespaceAndPath("mccam", "skin/" + key);
        NativeImage img = new NativeImage(64, 64, false);
        for (int i = 0; i < 4096; i++) img.setPixel(i & 63, i >>> 6, skin.pixels()[i]);
        DynamicTexture tex = new DynamicTexture(() -> "MC-CAM skin " + key, img);
        mc.getTextureManager().register(id, tex);
        ClientAsset.Texture body = new ClientAsset.ResourceTexture(id, id);
        PlayerModelType model = skin.slim() ? PlayerModelType.SLIM : PlayerModelType.WIDE;
        PlayerSkin ps = PlayerSkin.insecure(body, null, null, model);
        return new RegisteredSkin(id, () -> ps);
    }

    static void releaseSkin(Minecraft mc, Identifier id) {
        mc.getTextureManager().release(id);
    }

    static long dayTime(ClientLevel level) { return level.getDefaultClockTime(); }

    static String dimensionId(ClientLevel level) {
        return level.dimension().identifier().toString();
    }

    static String biomeId(Holder<Biome> holder) {
        return holder.unwrapKey().map(k -> k.identifier().toString()).orElse("minecraft:plains");
    }

    static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    static ItemStack itemStack(String id) {
        if (id == null || id.isEmpty()) return ItemStack.EMPTY;
        try {
            Item item = BuiltInRegistries.ITEM.getValue(Identifier.parse(id));
            if (item == null || item == Items.AIR) return ItemStack.EMPTY;
            return new ItemStack(item);
        } catch (Exception e) {
            return ItemStack.EMPTY;
        }
    }

    static String entityTypeId(Entity entity) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
    }

    static Entity createEntity(ClientLevel level, String id) {
        try {
            Optional<EntityType<?>> type = BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.parse(id));
            if (type.isEmpty()) return null;
            return type.get().create(level, EntitySpawnReason.LOAD);
        } catch (Exception e) {
            return null;
        }
    }

    static byte[] blockEntityTag(ClientLevel level, BlockEntity be) {
        try {
            CompoundTag tag = be.saveWithFullMetadata(level.registryAccess());
            if (tag == null || tag.isEmpty()) return null;
            var bos = new ByteArrayOutputStream();
            try (var dos = new DataOutputStream(bos)) {
                NbtIo.write(tag, dos);
            }
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    static CompoundTag readTag(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        try (var dis = new DataInputStream(new ByteArrayInputStream(bytes))) {
            return NbtIo.read(dis, NbtAccounter.create(1_048_576));
        } catch (Exception e) {
            return null;
        }
    }
}
