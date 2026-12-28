package io.github.angelicleader.mccam;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.concurrent.CompletableFuture;

public final class McCam implements ClientModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("MC-CAM");
    private static volatile Recording recording;
    private static volatile ReplayExporter exporter;
    private static CompletableFuture<String> saving;

    static boolean active() { return recording != null; }
    static void setExporter(ReplayExporter value) { exporter = value; }

    public static long time() {
        long replayTime = ReplaySession.overrideTime();
        if (replayTime >= 0) return replayTime;
        if (!active()) return -1;
        return switch (Settings.Option.TIME.value) {
            case 1 -> 6000L;
            case 2 -> 12500L;
            case 3 -> 18000L;
            default -> -1;
        };
    }

    public static float rainLevel() {
        float replayRain = ReplaySession.overrideRain();
        if (replayRain >= 0f) return replayRain;
        if (!active() || Settings.Option.WEATHER.value == 0) return -1f;
        return Settings.Option.WEATHER.value == 1 ? 0f : 1f;
    }

    public static float thunderLevel() {
        float replayThunder = ReplaySession.overrideThunder();
        if (replayThunder >= 0f) return replayThunder;
        if (!active() || Settings.Option.WEATHER.value == 0) return -1f;
        return 0f;
    }

    public static void message(Component message) {
        Recording r=recording;
        if(r!=null)r.message(message);
    }

    public static void sampleFov(float degrees) {
        Recording r=recording;
        if(r!=null && degrees>0 && degrees<180) r.fov=degrees;
    }

    public static void sampleView(net.minecraft.world.phys.Vec3 pos,float yaw,float pitch) {
        Recording r=recording;
        if(r!=null) {r.eye=pos;r.yaw=yaw;r.pitch=pitch;}
    }

    public static void beforeFrame() {
        ReplayExporter ex = exporter;
        if (ex != null) ex.beforeFrame();
        ReplaySession rs = ReplaySession.current();
        if (rs != null) rs.beforeFrame();
    }

    public static void captureFrame() {
        ReplayExporter ex = exporter;
        if (ex != null) {
            ex.afterFrame();
            return;
        }
        Recording r = recording;
        if (r != null) r.capture();
    }

    public static void chunkLoaded(ClientLevel level, int cx, int cz) {
        Recording r = recording;
        if (r != null) r.chunkLoaded(level, cx, cz);
    }

    public static void changed(LevelChunk chunk, BlockPos pos, BlockState before, BlockState after) {
        Recording r = recording;
        if (r != null) r.block(chunk, pos, before, after);
    }

    @Override public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STARTED.register(mc -> mc.getSoundManager().addListener((sound, event, range) -> {
            Recording r = recording;
            if (r != null) r.sound(sound);
        }));
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            Recording r = recording;
            if (r != null) r.chunkLoaded(level, Platform.chunkX(chunk.getPos()), Platform.chunkZ(chunk.getPos()));
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            Recording r = recording;
            if (r != null) r.chunkUnloading(level, chunk);
        });
        try { Settings.load(); }
        catch (Exception ex) { LOG.warn("Cannot read MC-CAM settings", ex); }
        var shortcut = Platform.register();
        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            if (ReplaySession.active() || mc.player == null || Platform.screen(mc) != null) return;
            boolean open = shortcut.consumeClick();
            while (shortcut.consumeClick()) open = true;
            var social = mc.options.keySocialInteractions;
            if (shortcut.same(social)) while (social.consumeClick()) open = true;
            if (open) Platform.open(mc, new OptionsScreen());
        });
        ScreenEvents.AFTER_INIT.register((mc, screen, width, height) -> {
            if (screen instanceof TitleScreen title) {
                var replays = Button.builder(Component.literal("Повторы"), b ->
                        Platform.open(mc, new LibraryScreen(title)))
                        .bounds(width - 88, 6, 82, 20).build();
                Platform.add(screen, replays);
            } else if (screen instanceof PauseScreen pause && pause.showsPauseMenu() && mc.player != null && !ReplaySession.active()) {
                String label = active() ? "● Стоп запись" : saving != null ? "Сохранение…" : "Начать запись";
                var recBtn = Button.builder(Component.literal(label), b -> {
                    toggle(mc);
                    Platform.open(mc, null);
                }).bounds(width - 131, 6, 125, 20).build();
                recBtn.active = saving == null;
                Platform.add(screen, recBtn);
                if (!active()) {
                    var repBtn = Button.builder(Component.literal("Повторы"), b ->
                            Platform.open(mc, new LibraryScreen(pause)))
                            .bounds(width - 131, 29, 125, 20).build();
                    Platform.add(screen, repBtn);
                }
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
            ReplaySession rs = ReplaySession.current();
            if (rs != null) rs.close();
        });
        LOG.info("MC-CAM initialized");
    }

    static void toggle(Minecraft mc) {
        if (active()) { stop(); return; }
        if (saving != null || ReplaySession.active() || mc.player == null || mc.level == null) return;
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
