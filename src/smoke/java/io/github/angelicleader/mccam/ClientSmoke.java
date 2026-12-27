package io.github.angelicleader.mccam;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import java.nio.file.Files;
import java.util.Arrays;

/** Included only in the separate -Psmoke launch, after building the release jar. */
public final class ClientSmoke implements ClientModInitializer {
    private int phase, ticks;
    @Override public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            try { advance(mc); }
            catch (Exception e) { throw new IllegalStateException("Smoke phase " + phase, e); }
        });
    }

    private void next() {
        McCam.LOG.info("MC-CAM smoke phase {}", ++phase);
        ticks = 0;
    }

    private void press(Minecraft mc, String label) throws Exception {
        Button b = Platform.screen(mc).children().stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(btn -> btn.getMessage().getString().contains(label))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing button " + label));
        // Named development client. Vanilla added an input parameter to onPress after 1.21.4.
        var press = Arrays.stream(Button.class.getMethods()).filter(m -> m.getName().equals("onPress"))
                .findFirst().orElseThrow();
        press.invoke(b, new Object[press.getParameterCount()]);
        next();
    }

    private void snapshot(Minecraft mc,String name) {
        Platform.capture(mc,img->{
            try(img) { img.writeToFile(java.nio.file.Path.of(name+".png")); }
            catch(Exception e) { throw new RuntimeException(e); }
        });
    }

    private void advance(Minecraft mc) throws Exception {
        if (++ticks > 2000) throw new IllegalStateException("Timeout at phase " + phase + ", " + Platform.screen(mc));
        if (ticks % 200 == 0) McCam.LOG.info("Waiting at phase {} on {}", phase, Platform.screen(mc));
        switch (phase) {
            case 0 -> {
                if (ticks < 40 || !(Platform.screen(mc) instanceof TitleScreen title)) return;
                next();
                mc.createWorldOpenFlows().createFreshLevel("mccam-ci-" + System.currentTimeMillis(),
                        MinecraftServer.DEMO_SETTINGS, WorldOptions.DEMO_OPTIONS,
                        WorldPresets::createNormalWorldDimensions, title);
            }
            case 1 -> {
                if (mc.player == null || Platform.screen(mc) != null) return;
                KeyMapping.click(mc.options.keySocialInteractions.getDefaultKey());
                next();
            }
            case 2 -> {
                if (ticks < 8) return;
                if (!(Platform.screen(mc) instanceof OptionsScreen)) throw new IllegalStateException("P did not open settings");
                snapshot(mc,"options");
                Settings.Option.QUALITY.value = 0;
                Settings.Option.EXPORT.value = 0;
                Settings.Option.FOG.value = 1;
                Settings.Option.WEATHER.value = 1;
                Settings.Option.TIME.value = 1;
                Settings.Option.HUD.value = 1;
                Platform.open(mc, new PauseScreen(true));
                next();
            }
            case 3 -> press(mc, "Начать запись");
            case 4 -> {
                if(ticks==18 || ticks==40) mc.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                        net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK,1f));
                if (ticks < 70) return;
                if (!McCam.active() || !Platform.hidden(mc)) throw new IllegalStateException("Capture inactive");
                Platform.open(mc, new PauseScreen(true));
                next();
            }
            case 5 -> press(mc, "Остановить запись");
            case 6 -> {
                if (ticks < 10) return;
                try (var dirs = Files.list(Recording.LIBRARY)) {
                    if (dirs.noneMatch(p -> !p.getFileName().toString().startsWith(".")
                            && Files.isRegularFile(p.resolve("Game.mccam")) && Files.isRegularFile(p.resolve("Video.mkv")))) return;
                }
                if (McCam.active() || Platform.hidden(mc)) throw new IllegalStateException("Options not restored");
                Platform.open(mc, new OptionsScreen());
                next();
            }
            case 7 -> press(mc, "Открыть сцену");
            case 8 -> {
                if(ticks<12) return;
                snapshot(mc,"library");
                press(mc,"-");
            }
            case 9 -> {
                if (!(Platform.screen(mc) instanceof EditorScreen)) return;
                press(mc, "От лица");
            }
            case 10 -> {
                if (ticks < 10) return;
                press(mc, "Старт");
            }
            case 11 -> {
                if (ticks < 15) return;
                if (!(Platform.screen(mc) instanceof EditorScreen)) throw new IllegalStateException("Lost editor");
                var editor=(EditorScreen)Platform.screen(mc);
                editor.key(com.mojang.blaze3d.platform.InputConstants.KEY_M,true);
                editor.key(com.mojang.blaze3d.platform.InputConstants.KEY_K,true);
                press(mc,"Экспорт");
            }
            case 12 -> {
                if(ticks<12) return;
                snapshot(mc,"editor");
                press(mc,"Игроки");
            }
            case 13 -> {
                if(ticks<8)return;
                press(mc,"Силуэт");
            }
            case 14 -> {
                if(ticks<8)return;
                snapshot(mc,"players");
                press(mc,"Блоки");
            }
            case 15 -> {
                if(ticks<10)return;
                snapshot(mc,"blocks");
                var editor=(EditorScreen)Platform.screen(mc);
                int x=(int)(editor.width*.37), y=(int)(editor.height*.69);
                editor.click(x,y,com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT);
                editor.release(x,y,com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT);
                next();
            }
            case 16 -> {
                if(ticks<10 || !((EditorScreen)Platform.screen(mc)).exportFinished()) return;
                try(var dirs=Files.walk(Recording.LIBRARY)) {
                    if(dirs.noneMatch(p->p.getFileName().toString().startsWith("Export-"))) throw new java.io.IOException("No export");
                }
                Platform.screen(mc).onClose();
                next();
            }
            case 17 -> press(mc,"-");
            case 18 -> {
                if(!(Platform.screen(mc) instanceof EditorScreen) || ticks<8)return;
                McCam.LOG.info("MC-CAM smoke passed");
                next();
                mc.stop();
            }
        }
    }
}
