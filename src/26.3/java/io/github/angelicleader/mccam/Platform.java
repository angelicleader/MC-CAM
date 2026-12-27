package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.function.Consumer;

final class Platform {
    static KeyMapping register() {
        return KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.mccam.open", InputConstants.KEY_P, KeyMapping.Category.MISC));
    }
    static void add(Screen screen, Button button) { Screens.getWidgets(screen).add(button); }
    static Screen screen(Minecraft mc) { return mc.gui.screen(); }
    static void open(Minecraft mc, Screen screen) { mc.gui.setScreen(screen); }
    static void notify(Minecraft mc, String text) {
        mc.gui.hud.setOverlayMessage(Component.literal(text), false);
    }
    static boolean hidden(Minecraft mc) { return mc.gui.hud.isHidden(); }
    static void hidden(Minecraft mc, boolean value) { if (hidden(mc) != value) mc.gui.hud.toggle(); }
    static void capture(Minecraft mc, Consumer<NativeImage> consumer) {
        Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), consumer);
    }
}
