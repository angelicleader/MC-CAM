package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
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
        return KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.mccam.open", InputConstants.KEY_P, "key.categories.misc"));
    }
    static void add(Screen screen, Button button) { Screens.getButtons(screen).add(button); }
    static Screen screen(Minecraft mc) { return mc.screen; }
    static void open(Minecraft mc, Screen screen) { mc.setScreen(screen); }
    static void notify(Minecraft mc, String text) {
        mc.gui.setOverlayMessage(Component.literal(text), false);
    }
    static boolean hidden(Minecraft mc) { return mc.options.hideGui; }
    static void hidden(Minecraft mc, boolean value) { mc.options.hideGui = value; }
    static void capture(Minecraft mc, Consumer<NativeImage> consumer) {
        consumer.accept(Screenshot.takeScreenshot(mc.getMainRenderTarget()));
    }
}
