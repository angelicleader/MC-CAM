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
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import java.nio.file.Files;
import java.util.Arrays;

/** Included only in the separate -Psmoke launch, after building the release jar. */
public final class ClientSmoke implements ClientModInitializer {
    private int phase, ticks, editorTicks;
    private static final java.util.UUID PACK_ID=java.util.UUID.fromString("6f90bffc-e453-486c-a1da-0678020448f6");
    private boolean sentPack;
    private static boolean packLoaded(Minecraft mc) {
        return mc.getResourceManager().getResource(Assets.id("mccam:fixture.txt")).isPresent();
    }

    private static void installPack(Minecraft mc) throws Exception {
        var root=net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("downloads").resolve(PACK_ID.toString());
        var file=Files.createDirectories(root).resolve("1234567890abcdef1234567890abcdef12345678");
        try(var zip=new java.util.zip.ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("pack.mcmeta"));
            zip.write("""
                {"pack":{"pack_format":46,"min_format":46,"max_format":99,"supported_formats":[46,99],"description":"MC-CAM CI"}}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new java.util.zip.ZipEntry("assets/mccam/fixture.txt"));
            zip.write(1);
            zip.closeEntry();
            zip.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/items/totem_of_undying.json"));
            zip.write("""
                {"model":{"type":"minecraft:model","model":"minecraft:item/emerald"}}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        mc.getDownloadedPackSource().configureForLocalWorld();
        mc.getDownloadedPackSource().pushLocalPack(PACK_ID,file);
    }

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
        var press = Arrays.stream(Button.class.getMethods()).filter(m -> m.getName().equals("onPress"))
                .findFirst().orElseThrow();
        press.invoke(b, new Object[press.getParameterCount()]);
        next();
    }

    private void snapshot(Minecraft mc, String name) {
        Platform.capture(mc, img -> {
            try (img) { img.writeToFile(java.nio.file.Path.of(name + ".png")); }
            catch (Exception e) { throw new RuntimeException(e); }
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
                if(!sentPack){installPack(mc);sentPack=true;return;}
                if(Platform.overlay(mc) || !packLoaded(mc))return;
                KeyMapping.click(mc.options.keySocialInteractions.getDefaultKey());
                next();
            }
            case 2 -> {
                if (ticks < 8) return;
                if (!(Platform.screen(mc) instanceof OptionsScreen)) throw new IllegalStateException("P did not open settings");
                snapshot(mc, "options");
                mc.options.fov().set(94);
                Settings.Option.QUALITY.value = 1; // 480p/24 Video.mkv for CI check
                Settings.Option.EXPORT.value = 0;  // 480p/24 fast export
                Settings.Option.FOG.value = 1;
                Settings.Option.WEATHER.value = 1;
                Settings.Option.TIME.value = 1;
                Settings.Option.HUD.value = 0;
                Platform.open(mc, new PauseScreen(true));
                next();
            }
            case 3 -> press(mc, "Начать запись");
            case 4 -> {
                if(ticks==10) {
                    var item=new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.TOTEM_OF_UNDYING);
                    item.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,net.minecraft.network.chat.Component.literal("Test totem"));
                    mc.player.getInventory().setItem(Platform.selected(mc.player),item);
                    var ops=mc.level.registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
                    var armor=com.google.gson.JsonParser.parseString("""
                            {"id":"minecraft:leather_chestplate","count":1,"components":{"minecraft:dyed_color":45055}}
                            """);
                    mc.player.setItemSlot(EquipmentSlot.CHEST,ItemStack.CODEC.parse(ops,armor).getOrThrow());
                    mc.player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR).setBaseValue(12);
                    var board=mc.level.getScoreboard();
                    var team=board.addPlayerTeam("testVIP");
                    team.setPlayerPrefix(Component.literal("[VIP] ").withStyle(net.minecraft.ChatFormatting.GOLD));
                    team.setPlayerSuffix(Component.literal(" [Test]").withStyle(net.minecraft.ChatFormatting.AQUA));
                    board.addPlayerToTeam(mc.player.getName().getString(),team);
                    var objective=board.addObjective("test",net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                            net.minecraft.network.chat.Component.literal("MC-CAM Test"),
                            net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER,false,null);
                    board.setDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR,objective);
                    McCam.message(net.minecraft.network.chat.Component.literal("MC-CAM chat test"));
                }
                if (ticks == 18 || ticks == 40) mc.getSoundManager().play(
                        net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                                ticks==18 ? net.minecraft.sounds.SoundEvents.PLAYER_ATTACK_STRONG
                                          : net.minecraft.sounds.SoundEvents.PLAYER_ATTACK_WEAK, 1f));
                if (ticks < 70) return;
                if (!McCam.active()) throw new IllegalStateException("Capture inactive");
                Platform.open(mc, new PauseScreen(true));
                next();
            }
            case 5 -> press(mc, "Стоп запись");
            case 6 -> {
                if (ticks < 10) return;
                try (var dirs = Files.list(Recording.LIBRARY)) {
                    if (dirs.noneMatch(p -> !p.getFileName().toString().startsWith(".")
                            && Files.isRegularFile(p.resolve("Game.mccam"))
                            && Files.isRegularFile(p.resolve("Video.mkv")))) return;
                }
                if (McCam.active()) throw new IllegalStateException("Recording did not stop");
                Platform.open(mc, new OptionsScreen());
                next();
            }
            case 7 -> press(mc, "Открыть запись");
            case 8 -> {
                if (ticks < 12) return;
                snapshot(mc, "library");
                press(mc, "Загрузить");
            }
            case 9 -> {
                if(ticks>400 && !(Platform.screen(mc) instanceof ReplayScreen))
                    throw new IllegalStateException("Could not open replay: "+Platform.screen(mc));
                if (!(Platform.screen(mc) instanceof ReplayScreen replay))return;
                var rs=replay.session();
                if(rs.scene.packRefs.size()!=1)throw new AssertionError("Server resource pack not recorded");
                if(Platform.overlay(mc) || !packLoaded(mc))return;
                editorTicks++;
                if(editorTicks==40) {
                    var data=rs.scene;
                    var model=mc.getResourceManager().getResource(Assets.id("minecraft:items/totem_of_undying.json")).orElseThrow();
                    if(!model.sourcePackId().startsWith("server/"))throw new AssertionError("Wrong totem pack "+model.sourcePackId());
                    if(data.media==null || !data.media.hasAudio() || data.hud.isEmpty() || data.lens.isEmpty()
                            || data.sidebar.isEmpty() || data.messages.isEmpty() || data.labels.isEmpty()
                            || data.stacks.values().stream().noneMatch(i->i.json().contains("Test totem")))
                        throw new AssertionError("Missing video, audio, HUD, label, camera, scoreboard, chat or item");
                    snapshot(mc,"replay");
                    if(data.labels.values().stream().flatMap(labels->labels.values().stream())
                            .noneMatch(label->label.contains("[VIP]") && label.contains("[Test]")))
                        throw new AssertionError("Missing prefix or suffix");
                    if(data.sounds.stream().noneMatch(s->s.path().contains("attack")))
                        throw new AssertionError("Missing attack sound");
                    rs.applyAt(1700,true);
                }
                if(editorTicks==47) {
                    snapshot(mc,"equipment");
                    int mode=Platform.cursorMode(mc);
                    float startYaw=rs.yaw;
                    if(!replay.click(155,99,0) || Platform.cursorMode(mc)!=Platform.RELATIVE)
                        throw new AssertionError("Cursor not captured");
                    replay.drag(4155,99,0,4000,0);
                    replay.release(4155,99,0);
                    if(Math.abs(rs.yaw-startYaw)<720 || Platform.cursorMode(mc)!=mode)
                        throw new AssertionError("Unbounded camera drag or cursor restoration failed");
                    replay.key(com.mojang.blaze3d.platform.InputConstants.KEY_F,true);
                }
                if(editorTicks==58) {
                    if(rs.fov<90 || rs.fov>100)throw new AssertionError("FOV "+rs.fov);
                    if(!mc.player.getMainHandItem().getHoverName().getString().contains("Test totem"))
                        throw new AssertionError("Hand missing");
                    var dye=mc.player.getItemBySlot(EquipmentSlot.CHEST).get(DataComponents.DYED_COLOR);
                    if(dye==null || dye.rgb()!=45055)throw new AssertionError("Missing armor color");
                    if(mc.player.getArmorValue()<12)throw new AssertionError("Missing HUD armor points");
                    snapshot(mc,"first-person");
                    replay.key(com.mojang.blaze3d.platform.InputConstants.KEY_V,true);
                }
                if(editorTicks<83)return;
                snapshot(mc,"original");
                replay.key(com.mojang.blaze3d.platform.InputConstants.KEY_V,true);
                replay.key(com.mojang.blaze3d.platform.InputConstants.KEY_F,true);
                rs.project.hud=false;
                rs.applyAt(0,true);
                if (rs.players.isEmpty()) throw new AssertionError("Expected recorded player");
                for (boolean visible : new boolean[]{true, false, false, true, true}) {
                    rs.project.names = visible;
                    rs.applyAt(rs.ms, true);
                    var team = mc.level.getScoreboard().getPlayersTeam(rs.players.getFirst());
                    if (team==null || visible != (team.getNameTagVisibility()==net.minecraft.world.scores.Team.Visibility.ALWAYS)) throw new AssertionError("Incorrect nametag team");
                }
                replay.key(com.mojang.blaze3d.platform.InputConstants.KEY_M, true);
                replay.key(com.mojang.blaze3d.platform.InputConstants.KEY_K, true);
                replay.key(com.mojang.blaze3d.platform.InputConstants.KEY_T, true);
                // The path, source and speed controls must respond to actual pointer events.
                replay.click(116,16,com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                replay.release(116,16,com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                if (rs.project.speed != 8f) throw new AssertionError("Speed slider failed");
                replay.click(75,16,com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                replay.release(75,16,com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                int keyX = 173;
                replay.click(keyX, 50, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                replay.release(keyX, 50, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                if (rs.output <= 0 || rs.output >= rs.scene.duration || rs.ms != rs.output)
                    throw new AssertionError("Path did not seek");
                long output = rs.output;
                replay.click(126, 16, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                replay.release(126, 16, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                if (rs.ms != 0 || rs.output != output) throw new AssertionError("Timelines linked unexpectedly");
                replay.click(99, 51, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                replay.drag(keyX, 51, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT, keyX-99, 0);
                replay.release(keyX, 51, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                if (rs.project.keys.getFirst().ms() != output) throw new AssertionError("Camera key drag failed");
                replay.click(99, 44, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                replay.release(99, 44, com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT);
                press(mc, "Инструменты");
            }
            case 10 -> {
                if (ticks < 10) return;
                press(mc, "Игроки");
            }
            case 11 -> {
                if (ticks < 8) return;
                press(mc, "Обводка");
            }
            case 12 -> {
                if (ticks < 8) return;
                snapshot(mc, "players");
                press(mc, "Блоки");
            }
            case 13 -> {
                if (ticks < 10) return;
                snapshot(mc, "blocks");
                var replay = (ReplayScreen) Platform.screen(mc);
                var rs = replay.session();
                var base = new Scene.Cell((int) Math.floor(rs.x), (int) Math.floor(rs.y) - 1, (int) Math.floor(rs.z));
                rs.project.edit(base, "Block{minecraft:stone}");
                rs.refreshEdits(base);
                press(mc,"Экспорт");
            }
            case 14 -> {
                if(ticks<7)return;
                snapshot(mc,"render");
                press(mc,"Начать рендер");
            }
            case 15 -> {
                if (ticks < 15 || !((ReplayScreen) Platform.screen(mc)).exportFinished()) return;
                try (var dirs = Files.walk(Recording.LIBRARY)) {
                    if (dirs.noneMatch(p -> p.getFileName().toString().startsWith("Export-")))
                        throw new java.io.IOException("No export");
                }
                press(mc,"Выход");
            }
            case 16 -> {
                if (!(Platform.screen(mc) instanceof LibraryScreen) || ticks < 8 || Platform.overlay(mc) || packLoaded(mc)) return;
                press(mc, "Загрузить");
            }
            case 17 -> {
                if (!(Platform.screen(mc) instanceof ReplayScreen) || ticks < 15) return;
                var rs = ((ReplayScreen)Platform.screen(mc)).session();
                if(Platform.overlay(mc) || !packLoaded(mc))return;
                if (rs.project.keys.size()!=1 || rs.project.anchors.size()!=1 || rs.project.silhouettes.isEmpty())
                    throw new AssertionError("Lost edits after reopen");
                press(mc,"Видео · V");
            }
            case 18 -> {
                if(ticks<8)return;
                press(mc,"Экспорт");
            }
            case 19 -> press(mc,"Начать рендер");
            case 20 -> {
                if(ticks<10 || !((ReplayScreen)Platform.screen(mc)).exportFinished())return;
                try(var dirs=Files.walk(Recording.LIBRARY)) {
                    if(dirs.noneMatch(p->p.getFileName().toString().startsWith("Original-")))
                        throw new AssertionError("Original export missing");
                }
                Platform.screen(mc).onClose();
                if (mc.level != null || ReplaySession.active()) throw new AssertionError("Replay still active");
                McCam.LOG.info("MC-CAM smoke passed");
                next();
                mc.stop();
            }
        }
    }
}
