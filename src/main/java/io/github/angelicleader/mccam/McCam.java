package io.github.angelicleader.mccam;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.concurrent.CompletableFuture;

public final class McCam implements ClientModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("MC-CAM");
    private static volatile Recording recording;
    private static CompletableFuture<String> saving;

    static boolean active() { return recording != null; }
    public static int weather() { return active() ? Settings.Option.WEATHER.value : 0; }
    public static long time() {
        if (!active()) return -1;
        return switch (Settings.Option.TIME.value) {
            case 1 -> 6000L;
            case 2 -> 12500L;
            case 3 -> 18000L;
            default -> -1;
        };
    }

    public static void captureFrame() {
        Recording r=recording;
        if(r!=null) r.capture();
    }
    public static void changed(net.minecraft.world.level.chunk.LevelChunk chunk, net.minecraft.core.BlockPos pos,
                               net.minecraft.world.level.block.state.BlockState state) {
        Recording r=recording;
        if(r!=null) r.block(chunk,pos,state);
    }
    @Override public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STARTED.register(mc -> mc.getSoundManager().addListener((sound,event,range) -> {
            Recording r=recording;
            if(r!=null) r.sound(sound);
        }));
        try { Settings.load(); }
        catch (Exception ex) { LOG.warn("Cannot read MC-CAM settings", ex); }
        var shortcut = Platform.register();
        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            if (mc.player == null || Platform.screen(mc) != null) return;
            // P is also vanilla's social menu. Keep the user's bindings intact.
            boolean open = shortcut.consumeClick();
            while (shortcut.consumeClick()) open = true;
            var social = mc.options.keySocialInteractions;
            if (shortcut.same(social)) while (social.consumeClick()) open = true;
            if (open) Platform.open(mc, new OptionsScreen());
        });
        ScreenEvents.AFTER_INIT.register((mc, screen, width, height) -> {
            if (screen instanceof PauseScreen pause && pause.showsPauseMenu() && mc.player != null) {
                String label = active() ? "Остановить запись" : saving != null ? "Сохранение…" : "Начать запись";
                var button = Button.builder(Component.literal(label), b -> {
                    toggle(mc);
                    Platform.open(mc, null);
                }).bounds(width - 131, 6, 125, 20).build();
                button.active = saving == null;
                Platform.add(screen, button);
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (active()) {
                try { if (!recording.tick()) stop(); }
                catch (RuntimeException e) {
                    LOG.error("Capture interrupted", e);
                    stop();
                }
            }
            if (saving != null && saving.isDone()) {
                String result = saving.exceptionally(e -> "Ошибка · " + e.getMessage()).join();
                saving = null;
                LOG.info(result);
                Platform.notify(mc, result);
            }
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
            if (active()) stop();
            if (saving != null) saving.join();
        });
        LOG.info("MC-CAM initialized");
    }

    static void toggle(Minecraft mc) {
        if (active()) { stop(); return; }
        if (saving != null || mc.player == null || mc.level == null) return;
        try {
            recording = new Recording(mc);
            recording.apply();
        } catch (Exception e) {
            LOG.error("Cannot start recording", e);
            if (active()) stop();
            Platform.notify(mc, "MC-CAM · " + e.getMessage());
        }
    }

    private static void stop() {
        Recording current = recording;
        recording = null;
        saving = current.finish();
    }
}
