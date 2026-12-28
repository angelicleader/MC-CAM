package io.github.angelicleader.mccam;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import com.mojang.serialization.JsonOps;
import com.google.gson.JsonParser;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;
import java.nio.file.Path;
import java.util.*;
import static io.github.angelicleader.mccam.Scene.*;
import static io.github.angelicleader.mccam.Project.*;

/** Native GPU Minecraft replay session backed by a local ClientLevel, real chunks, lighting, block entities, and RemotePlayers. */
public final class ReplaySession implements AutoCloseable {
    private static volatile ReplaySession current;

    public static boolean active() { return current != null; }
    static ReplaySession current() { return current; }

    public static long overrideTime() {
        ReplaySession s = current;
        if (s == null) return -1L;
        return switch (s.project.time) {
            case 1 -> 6000L;
            case 2 -> 12500L;
            case 3 -> 18000L;
            default -> s.curDayTime;
        };
    }

    public static float overrideRain() {
        ReplaySession s = current;
        if (s == null) return -1f;
        return switch (s.project.weather) {
            case 1 -> 0f;
            case 2 -> 1f;
            default -> s.curRain;
        };
    }

    public static float overrideThunder() {
        ReplaySession s = current;
        if (s == null) return -1f;
        return s.project.weather == 0 ? s.curThunder : 0f;
    }

    public static float overrideFov() {
        ReplaySession s = current;
        if (s == null) return -1f;
        return s.fov;
    }

    public static boolean hideHand() {
        ReplaySession s = current;
        if (s == null) return false;
        return !s.project.follow || s.project.path || !s.project.hud;
    }

    final Minecraft mc;
    final Path sceneFile;
    final Scene scene;
    final Project project;
    final ClientLevel level;
    final ClientPacketListener listener;
    final LocalPlayer viewer;
    final MultiPlayerGameMode gameMode;
    final List<String> players;
    final List<BlockChoice> blockChoices = new ArrayList<>();

    private final List<BlockState> blockPalette;
    private final Map<String, BlockState> stateCache = new HashMap<>();
    private final Map<Cell, BlockState> modStates = new LinkedHashMap<>();
    private final List<Holder<Biome>> biomePalette;
    private final Set<Long> recordedChunks = new HashSet<>();
    private final Set<Long> installedChunks = new HashSet<>();
    private final List<Assets.RegisteredSkin> registeredSkins = new ArrayList<>();
    private final Map<String, PlayerInfo> playerInfos = new HashMap<>();
    private final Map<String,Component> labelCache=new HashMap<>();
    private final Map<String,ItemStack> itemCache=new HashMap<>();
    private boolean playerHud;
    private final Map<String, RemotePlayer> remotePlayers = new HashMap<>();
    private final Map<String, Integer> prevSwing = new HashMap<>();
    private final Map<Integer, Entity> spawnedEntities = new HashMap<>();
    private final PlayerTeam labelTeam;
    public static Scene.Lens lockedCamera() {
        ReplaySession s=current;
        return s==null?null:new Lens(s.ms,s.x,s.y,s.z,s.yaw,s.pitch,s.fov);
    }

    private final net.minecraft.client.CameraType savedPerspective;
    private final boolean savedFog, savedHideGui;
    private final int savedFov;
    private final int viewDistance;
    private int centerCx = Integer.MIN_VALUE, centerCz = Integer.MIN_VALUE;
    private int nextActorId = -2000;
    private long lastAppliedMs = Long.MIN_VALUE;
    private long curDayTime = 6000L;
    private float curRain = 0f, curThunder = 0f;
    private boolean closed;
    private boolean chunksDirty;

    double x, y, z;
    float yaw, pitch;
    float fov;
    long ms, output;
    List<Actor> actors = List.of();
    record BlockChoice(String name, String id, String state) {}

    private ReplaySession(Minecraft mc, Path sceneFile, Scene scene, Project project, RegistryAccess.Frozen registries) {
        this.mc = mc;
        this.sceneFile = sceneFile;
        this.scene = scene;
        this.project = project;
        this.savedFog = io.github.angelicleader.mccam.mixin.FogAccess.mccamEnabled();
        this.savedHideGui = Platform.hidden(mc);
        this.savedFov = mc.options.fov().get();
        this.savedPerspective=mc.options.getCameraType();
        this.players = List.copyOf(scene.names);
        this.fov = project.fov;

        for (Cell sec : scene.map.keySet()) recordedChunks.add(chunkKey(sec.x(), sec.z()));

        int maxSpan = 12;
        if (scene.hasChunkBounds) {
            int sx = (scene.maxChunkX - scene.minChunkX) / 2 + 2;
            int sz = (scene.maxChunkZ - scene.minChunkZ) / 2 + 2;
            maxSpan = Math.max(maxSpan, Math.max(sx, sz));
        }
        this.viewDistance = Math.clamp(Math.max(mc.options.renderDistance().get(), Math.min(maxSpan, 24)), 8, 32);

        this.blockPalette = new ArrayList<>(scene.palette.size());
        for (String key : scene.palette) blockPalette.add(parseState(key));
        rebuildModStates();
        this.biomePalette = Platform.resolveBiomes(registries, scene.biomePalette);

        // Build block catalog for Replay block editor popup.
        for (var block : BuiltInRegistries.BLOCK) {
            var def = block.defaultBlockState();
            if (def.isAir()) continue;
            String id = BuiltInRegistries.BLOCK.getKey(block).toString();
            blockChoices.add(new BlockChoice(block.getName().getString(), id, def.toString()));
        }
        blockChoices.sort(Comparator.comparing(BlockChoice::name));

        var world = Platform.createReplayLevel(mc, registries, scene.dimension, viewDistance);
        this.level = world.level();
        this.listener = world.listener();
        this.viewer = world.viewer();
        this.gameMode = world.gameMode();

        // Vanilla scoreboard team for toggling player nametags without extra mixins.
        Scoreboard sb = level.getScoreboard();
        PlayerTeam t = sb.getPlayerTeam("mccam_players");
        if (t == null) t = sb.addPlayerTeam("mccam_players");
        t.setNameTagVisibility(Team.Visibility.NEVER);
        this.labelTeam = t;

        // Register all recorded player skins as offline DynamicTextures + PlayerInfo entries.
        int skinIndex = 0;
        for (String name : players) {
            UUID uuid = resolveActorUuid(name);
            Assets.RegisteredSkin registered = null;
            Skin skin = scene.skins.get(name);
            if (skin != null && skin.pixels() != null && skin.pixels().length == 4096) {
                var reg = Assets.registerSkin(mc, "p" + (++skinIndex), skin);
                registeredSkins.add(reg);
                registered = reg;
            }
            PlayerInfo info = Platform.registerPlayerInfo(listener, uuid, name, registered == null ? null : registered.supplier());
            playerInfos.put(name, info);
        }

        // Determine initial camera position and timestamp.
        this.actors = scene.actors(0);
        if (project.camera != null) {
            this.ms = Math.clamp(project.camera.ms(), 0, scene.duration);
            setCamera(project.camera);
        } else if (!actors.isEmpty()) {
            Actor first = actors.getFirst();
            this.x = first.x();
            this.y = first.eyeY();
            this.z = first.z();
            this.yaw = first.yaw();
            this.pitch = first.pitch();
            this.fov = project.fov;
        } else if (scene.hasChunkBounds) {
            this.x = ((scene.minChunkX + scene.maxChunkX) * 0.5) * 16.0 + 8.0;
            this.y = 80.0;
            this.z = ((scene.minChunkZ + scene.maxChunkZ) * 0.5) * 16.0 + 8.0;
        }
    }

    static ReplaySession open(Minecraft mc, Path sceneFile, Scene scene, Project project) {
        if (current != null) current.close();
        if (mc.level != null) {
            Platform.clearLevel(mc);
        }
        try {
            RegistryAccess.Frozen registries = Platform.createReplayRegistries(mc);
            ReplaySession session = new ReplaySession(mc, sceneFile, scene, project, registries);
            current = session;
            mc.options.setCameraType(net.minecraft.client.CameraType.FIRST_PERSON);
            session.output = Math.clamp(project.cursor, 0L, scene.duration);
            session.applyAt(session.ms, true);
            if (project.camera == null && !project.follow && !project.path && !session.actors.isEmpty()) {
                session.orbitSelected();
                session.applyAt(session.ms, true);
            }
            return session;
        } catch (RuntimeException | Error failure) {
            try {
                if (current != null) current.close();
                else if (mc.level != null) Platform.clearLevel(mc);
            } catch (RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private UUID resolveActorUuid(String name) {
        for (Actor a : scene.actors(0)) {
            if (a.name().equals(name) && a.uuid() != null) {
                try { return UUID.fromString(a.uuid()); } catch (IllegalArgumentException ignored) {}
            }
        }
        return UUID.fromString(offlineUuid(name));
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xffffffffL);
    }

    BlockState parseState(String key) {
        if (key == null || key.isEmpty() || "air".equals(key)) return Blocks.AIR.defaultBlockState();
        BlockState cached = stateCache.get(key);
        if (cached != null) return cached;
        BlockState resolved = Blocks.AIR.defaultBlockState();
        if (key.startsWith("legacy:")) {
            try {
                int id = Integer.parseInt(key.substring(7));
                resolved = legacyFallback(MapColor.byId(id).col);
            } catch (Exception ignored) {
                resolved = Blocks.STONE.defaultBlockState();
            }
        } else {
            String blockId = key;
            String propsPart = null;
            if (key.startsWith("Block{")) {
                int end = key.indexOf('}');
                if (end > 6) {
                    blockId = key.substring(6, end);
                    int lb = key.indexOf('[', end);
                    int rb = key.lastIndexOf(']');
                    if (lb >= 0 && rb > lb) propsPart = key.substring(lb + 1, rb);
                }
            }
            try {
                var opt = BuiltInRegistries.BLOCK.getOptional(Assets.id(blockId));
                if (opt.isPresent()) {
                    BlockState state = opt.get().defaultBlockState();
                    if (propsPart != null && !propsPart.isEmpty()) {
                        var def = state.getBlock().getStateDefinition();
                        for (String pair : propsPart.split(",")) {
                            int eq = pair.indexOf('=');
                            if (eq <= 0) continue;
                            Property<?> prop = def.getProperty(pair.substring(0, eq));
                            if (prop != null) state = applyProperty(state, prop, pair.substring(eq + 1));
                        }
                    }
                    resolved = state;
                }
            } catch (Exception e) {
                McCam.LOG.debug("Cannot parse block state {}", key, e);
            }
        }
        stateCache.put(key, resolved);
        return resolved;
    }

    private static <T extends Comparable<T>> BlockState applyProperty(BlockState state, Property<T> prop, String value) {
        return prop.getValue(value).map(v -> state.setValue(prop, v)).orElse(state);
    }

    private static BlockState legacyFallback(int col) {
        int r = (col >> 16) & 255, g = (col >> 8) & 255, b = col & 255;
        if (g > r + 25 && g > b + 20) return Blocks.GRASS_BLOCK.defaultBlockState();
        if (b > r + 35 && b > g + 15) return Blocks.WATER.defaultBlockState();
        if (r > 180 && g > 160 && b < 130) return Blocks.SAND.defaultBlockState();
        if (r > 100 && g > 60 && b < 60 && r > g) return Blocks.DIRT.defaultBlockState();
        return Blocks.STONE.defaultBlockState();
    }

    private void rebuildModStates() {
        modStates.clear();
        for (var e : project.modifications.entrySet()) {
            modStates.put(e.getKey(), parseState(e.getValue()));
        }
    }

    void refreshEdits(Cell singlePos) {
        if (singlePos == null) {
            rebuildModStates();
            installedChunks.clear();
            chunksDirty = true;
            ensureChunksAroundCamera();
            return;
        }
        String raw = project.modifications.get(singlePos);
        BlockState st = raw != null ? parseState(raw) : rawSceneState(singlePos);
        if (raw != null) modStates.put(singlePos, st);
        else modStates.remove(singlePos);
        BlockPos bp = new BlockPos(singlePos.x(), singlePos.y(), singlePos.z());
        if (installedChunks.contains(chunkKey(singlePos.x() >> 4, singlePos.z() >> 4))) {
            level.setBlock(bp, st, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            Platform.markSectionDirty(mc, singlePos.x() >> 4, singlePos.y() >> 4, singlePos.z() >> 4);
        }
    }

    private BlockState rawSceneState(Cell pos) {
        int pid = scene.blockAt(pos.x(), pos.y(), pos.z());
        return pid > 0 && pid < blockPalette.size() ? blockPalette.get(pid) : Blocks.AIR.defaultBlockState();
    }

    void applyAt(long targetMs, boolean snap) {
        if (closed) return;
        this.ms = Math.clamp(targetMs, 0, scene.duration);
        boolean jumped = snap || Math.abs(this.ms - lastAppliedMs) > 300;
        lastAppliedMs = this.ms;

        // 1. Seek scene block & block entity deltas and push only changed blocks into the real ClientLevel.
        scene.seek(this.ms);
        if (!scene.dirtyBlocks.isEmpty()) {
            for (Cell pos : scene.dirtyBlocks) {
                if (modStates.containsKey(pos)) continue;
                if (!installedChunks.contains(chunkKey(pos.x() >> 4, pos.z() >> 4))) continue;
                BlockState st = rawSceneState(pos);
                BlockPos bp = new BlockPos(pos.x(), pos.y(), pos.z());
                level.setBlock(bp, st, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                Platform.markSectionDirty(mc, pos.x() >> 4, pos.y() >> 4, pos.z() >> 4);
            }
            scene.dirtyBlocks.clear();
            scene.dirty.clear();
        }
        if (!scene.dirtyBlockEntities.isEmpty()) {
            for (Cell pos : scene.dirtyBlockEntities) {
                if (!installedChunks.contains(chunkKey(pos.x() >> 4, pos.z() >> 4))) continue;
                BlockPos bp = new BlockPos(pos.x(), pos.y(), pos.z());
                Platform.installBlockEntity(level, bp, level.getBlockState(bp), scene.blockEntities.get(pos));
            }
            scene.dirtyBlockEntities.clear();
        }

        // 2. Apply recorded world time, weather, and fog overrides.
        WorldState ws = scene.worldState(this.ms);
        curDayTime = ws.dayTime();
        curRain = ws.rainLevel();
        curThunder = ws.thunderLevel();
        Platform.setWorldTime(level, overrideTime());
        Platform.setRain(level, overrideRain(), overrideThunder());
        io.github.angelicleader.mccam.mixin.FogAccess.mccamEnabled(project.fog);

        // 3. Apply camera state from path / followed player / freecam.
        actors = scene.actors(this.ms);
        fov = project.fov;
        if (project.path && !project.keys.isEmpty()) {
            setCamera(project.sample(output));
        } else if (project.follow && !actors.isEmpty()) {
            for (Actor a : actors) {
                if (a.name().equals(project.actor)) {
                    this.x = a.x();
                    this.y = a.eyeY();
                    this.z = a.z();
                    this.yaw = a.yaw();
                    this.pitch = a.pitch();
                    break;
                }
            }
        }

        Lens lens=scene.lensAt(this.ms);
        if(project.follow && !project.path && lens!=null && project.actor.equals(scene.framesOwner())) {
            x=lens.x(); y=lens.y(); z=lens.z();
            yaw=lens.yaw(); pitch=lens.pitch(); fov=lens.fov();
        }

        // 4. Sync viewer LocalPlayer (camera entity) + HUD visibility.
        viewer.setPose(Pose.STANDING);
        double vy = this.y - viewer.getEyeHeight(Pose.STANDING);
        viewer.setPos(this.x, vy, this.z);
        viewer.setYRot(this.yaw);
        viewer.setXRot(this.pitch);
        viewer.setYHeadRot(this.yaw);
        viewer.yBodyRot = this.yaw;
        viewer.xBob=viewer.xBobO=this.pitch;
        viewer.yBob=viewer.yBobO=this.yaw;
        Platform.setOldPosRot(viewer, this.x, vy, this.z, this.yaw, this.pitch);
        syncHud();
        Platform.hidden(mc, !project.hud);

        // 5. Stream recorded chunks into ClientChunkCache around camera.
        ensureChunksAroundCamera();

        // 6. Sync RemotePlayers (real models, skins, poses, walking, swinging, equipment, silhouettes, nametags).
        syncPlayers(jumped);

        // 7. Sync optional non-player entities.
        syncEntities(jumped);
    }

    private void ensureChunksAroundCamera() {
        int camCx = (int) Math.floor(this.x) >> 4;
        int camCz = (int) Math.floor(this.z) >> 4;
        if (chunksDirty || Math.abs(camCx - centerCx) > 2 || Math.abs(camCz - centerCz) > 2) {
            chunksDirty = false;
            centerCx = camCx;
            centerCz = camCz;
            level.getChunkSource().updateViewCenter(camCx, camCz);
            installedChunks.removeIf(packed -> {
                long v = packed;
                int cx = (int) (v >> 32), cz = (int) v;
                return Math.abs(cx - camCx) > viewDistance || Math.abs(cz - camCz) > viewDistance;
            });
            boolean loadedAny = false;
            for (long packed : recordedChunks) {
                int cx = (int) (packed >> 32), cz = (int) packed;
                if (Math.abs(cx - camCx) > viewDistance || Math.abs(cz - camCz) > viewDistance) continue;
                if (installedChunks.contains(packed)) continue;
                if (Platform.installChunk(mc, level, listener, cx, cz, scene, blockPalette, biomePalette, modStates)) {
                    installedChunks.add(packed);
                    loadedAny = true;
                }
            }
            if (loadedAny) {
                level.getChunkSource().getLightEngine().runLightUpdates();
                Platform.invalidateOcclusion(mc);
            }
        }
    }

    private void syncPlayers(boolean snap) {
        Set<String> present = new HashSet<>(actors.size() * 2);
        Scoreboard sb = level.getScoreboard();
        var visibility=project.names ? Team.Visibility.ALWAYS : Team.Visibility.NEVER;
        if(labelTeam.getNameTagVisibility()!=visibility) labelTeam.setNameTagVisibility(visibility);
        for (Actor a : actors) {
            String name = a.name();
            if (project.hidden.contains(name)) continue;
            if (project.follow && !project.path && name.equals(project.actor)) continue;
            present.add(name);
            RemotePlayer rp = remotePlayers.get(name);
            if (rp == null) {
                PlayerInfo info = playerInfos.get(name);
                if (info == null) continue;
                rp = new RemotePlayer(level, info.getProfile()) {
                    @Override public Component getDisplayName() {
                        var track=scene.labels.get(name);
                        var entry=track==null?null:track.floorEntry(ms);
                        if(entry==null)return super.getDisplayName();
                        return labelCache.computeIfAbsent(entry.getValue(),json->{
                            try {
                                var ops=level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
                                return ComponentSerialization.CODEC.parse(ops,JsonParser.parseString(json)).getOrThrow();
                            } catch(RuntimeException e){return Component.literal(name);}
                        });
                    }
                    // In a replay there is no server to send the glowing entity flag.
                    @Override public boolean isCurrentlyGlowing() {
                        return project.silhouettes.contains(name);
                    }
                };
                rp.setId(nextActorId--);
                rp.setPos(a.x(), a.y(), a.z());
                rp.setYRot(a.yaw());
                rp.setXRot(a.pitch());
                rp.setYHeadRot(a.headYaw());
                rp.setYBodyRot(a.body());
                Platform.setOldPosRot(rp, a.x(), a.y(), a.z(), a.yaw(), a.pitch());
                level.addEntity(rp);
                remotePlayers.put(name, rp);
                snap = true;
            }
            double dist = Math.hypot(a.x() - rp.getX(), a.z() - rp.getZ());
            if (snap || dist > 10.0 || Math.abs(a.y() - rp.getY()) > 10.0) {
                Platform.setOldPosRot(rp, a.x(), a.y(), a.z(), a.yaw(), a.pitch());
                rp.yHeadRotO = a.headYaw();
                rp.yBodyRotO = a.body();
                rp.walkAnimation.setSpeed(0f);
            } else {
                float moveSpeed = (float) Math.min(1.0, dist * 4.5);
                Platform.updateWalk(rp.walkAnimation, moveSpeed);
            }
            // Scene.actors already interpolates to the render timestamp. Do not interpolate a second time.
            Platform.setOldPosRot(rp,a.x(),a.y(),a.z(),a.yaw(),a.pitch());
            rp.yHeadRotO=a.headYaw();
            rp.yBodyRotO=a.body();
            rp.setPos(a.x(), a.y(), a.z());
            rp.setYRot(a.yaw());
            rp.setXRot(a.pitch());
            rp.setYHeadRot(a.headYaw());
            rp.setYBodyRot(a.body());
            rp.setOnGround(a.onGround());
            rp.setShiftKeyDown(a.crouch());
            rp.setSprinting(a.sprint());
            rp.setSwimming(a.swim());
            rp.setInvisible(a.invisible());
            rp.hurtTime = a.hurtTime();
            if (a.fallFlying()) rp.setPose(Pose.FALL_FLYING);
            else if (a.swim()) rp.setPose(Pose.SWIMMING);
            else if (a.crouch()) rp.setPose(Pose.CROUCHING);
            else rp.setPose(Pose.STANDING);

            // Swing arms on rising edge.
            int swingMask = (a.swingMain() ? 1 : 0) | (a.swingOff() ? 2 : 0);
            int prev = prevSwing.getOrDefault(name, 0);
            if ((swingMask & ~prev) != 0) Platform.setSwing(rp, (swingMask & 1) != 0, (swingMask & 2) != 0);
            prevSwing.put(name, swingMask);

            // Equipment & held items.
            setSlotIfChanged(rp, EquipmentSlot.MAINHAND, a.mainItem());
            setSlotIfChanged(rp, EquipmentSlot.OFFHAND, a.offItem());
            setSlotIfChanged(rp, EquipmentSlot.HEAD, a.helmet());
            setSlotIfChanged(rp, EquipmentSlot.CHEST, a.chest());
            setSlotIfChanged(rp, EquipmentSlot.LEGS, a.legs());
            setSlotIfChanged(rp, EquipmentSlot.FEET, a.boots());

            // Explicit visibility lets Minecraft render depth-aware names even with the HUD hidden.
            if(sb.getPlayersTeam(name)!=labelTeam) sb.addPlayerToTeam(name,labelTeam);
        }
        Iterator<Map.Entry<String, RemotePlayer>> it = remotePlayers.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            if (!present.contains(entry.getKey())) {
                level.removeEntity(entry.getValue().getId(), Entity.RemovalReason.DISCARDED);
                it.remove();
            }
        }
    }

    private ItemStack item(String ref) {
        if(ref==null || ref.isEmpty())return ItemStack.EMPTY;
        return itemCache.computeIfAbsent(ref,key->{
            var data=scene.stacks.get(key);
            if(data==null)return Assets.itemStack(key);
            try {
                var ops=level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
                return ItemStack.CODEC.parse(ops,JsonParser.parseString(data.json())).getOrThrow();
            } catch(RuntimeException e){return Assets.itemStack(data.base());}
        });
    }

    private void setSlotIfChanged(LivingEntity entity, EquipmentSlot slot, String itemId) {
        ItemStack next=item(itemId);
        if(!ItemStack.matches(entity.getItemBySlot(slot),next)) entity.setItemSlot(slot,next.copy());
    }

    final ReplayPacks packs=new ReplayPacks();
    private int armorPoints;

    static int armorPoints() { return current==null ? 0 : current.armorPoints; }

    private int equipmentArmor() {
        double[] points={0};
        for(var slot:EquipmentSlot.values()) {
            viewer.getItemBySlot(slot).forEachModifier(slot,(attribute,modifier)->{
                if(attribute.equals(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR))
                    points[0]+=modifier.amount();
            });
        }
        return Math.clamp((int)Math.floor(points[0]),0,30);
    }

    private void syncHud() {
        boolean enabled=project.follow && !project.path && project.hud;
        if(enabled!=playerHud) {
            playerHud=enabled;
            gameMode.setLocalMode(enabled?net.minecraft.world.level.GameType.SURVIVAL:net.minecraft.world.level.GameType.SPECTATOR);
            viewer.setInvisible(!enabled);
            viewer.noPhysics=true;
            viewer.setNoGravity(true);
        }
        if(!enabled)return;
        var state=scene.hud.floorEntry(ms);
        boolean own=project.actor.equals(scene.framesOwner()) && state!=null;
        Hud h=own?state.getValue():null;
        Platform.selected(viewer,own?h.selected():0);
        for(int i=0;i<9;i++) {
            var stack=own?item(h.slots().get(i)):ItemStack.EMPTY;
            if(!ItemStack.matches(viewer.getInventory().getItem(i),stack))viewer.getInventory().setItem(i,stack.copy());
        }
        if(own) {
            viewer.setHealth(Math.max(0.5f,h.health()));
            viewer.getFoodData().setFoodLevel(h.food());
            viewer.experienceLevel=h.xp(); viewer.experienceProgress=h.progress();
        }
        for(Actor a:actors) if(a.name().equals(project.actor)) {
            setSlotIfChanged(viewer,EquipmentSlot.MAINHAND,a.mainItem());
            setSlotIfChanged(viewer,EquipmentSlot.OFFHAND,a.offItem());
            setSlotIfChanged(viewer,EquipmentSlot.HEAD,a.helmet());
            setSlotIfChanged(viewer,EquipmentSlot.CHEST,a.chest());
            setSlotIfChanged(viewer,EquipmentSlot.LEGS,a.legs());
            setSlotIfChanged(viewer,EquipmentSlot.FEET,a.boots());
            break;
        }
        armorPoints=own && h.armor()>=0 ? h.armor() : equipmentArmor();
    }

    private void syncEntities(boolean snap) {
        if (!project.entities) {
            if (!spawnedEntities.isEmpty()) {
                for (Entity e : spawnedEntities.values()) level.removeEntity(e.getId(), Entity.RemovalReason.DISCARDED);
                spawnedEntities.clear();
            }
            return;
        }
        List<EntityData> list = scene.entities(this.ms);
        Set<Integer> present = new HashSet<>(list.size() * 2);
        for (EntityData d : list) {
            present.add(d.id());
            Entity e = spawnedEntities.get(d.id());
            if (e == null) {
                e = Assets.createEntity(level, d.type());
                if (e == null) continue;
                e.setId(-10000 - Math.abs(d.id() % 1_000_000));
                e.setNoGravity(true);
                e.noPhysics = true;
                e.setPos(d.x(), d.y(), d.z());
                e.setYRot(d.yaw());
                e.setXRot(d.pitch());
                Platform.setOldPosRot(e, d.x(), d.y(), d.z(), d.yaw(), d.pitch());
                level.addEntity(e);
                spawnedEntities.put(d.id(), e);
            } else if (snap || e.distanceToSqr(d.x(), d.y(), d.z()) > 100.0) {
                Platform.setOldPosRot(e, d.x(), d.y(), d.z(), d.yaw(), d.pitch());
            } else {
                e.xo = e.getX(); e.yo = e.getY(); e.zo = e.getZ();
                e.yRotO = e.getYRot(); e.xRotO = e.getXRot();
                if (e instanceof LivingEntity lv) {
                    lv.yHeadRotO = lv.getYHeadRot();
                    lv.yBodyRotO = lv.yBodyRot;
                    float dist = (float) Math.hypot(d.x() - e.getX(), d.z() - e.getZ());
                    Platform.updateWalk(lv.walkAnimation, Math.min(1.0f, dist * 4.0f));
                }
            }
            e.setPos(d.x(), d.y(), d.z());
            e.setYRot(d.yaw());
            e.setXRot(d.pitch());
            e.setOnGround(d.onGround());
            e.setInvisible(d.invisible());
            if (e instanceof LivingEntity lv) {
                lv.setYHeadRot(d.headYaw());
                lv.setYBodyRot(d.yaw());
                lv.hurtTime = d.hurtTime();
            }
        }
        Iterator<Map.Entry<Integer, Entity>> it = spawnedEntities.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            if (!present.contains(entry.getKey())) {
                level.removeEntity(entry.getValue().getId(), Entity.RemovalReason.DISCARDED);
                it.remove();
            }
        }
    }

    void setCamera(Key k) {
        this.x = k.x();
        this.y = k.y();
        this.z = k.z();
        this.yaw = k.yaw();
        this.pitch = k.pitch();
        this.fov = Math.clamp(k.fov(), 35, 110);
    }

    Key currentKey(long atMs) {
        return new Key(atMs, x, y, z, yaw, pitch, Math.round(fov));
    }

    void moveFreecam(double forward, double right, double up, double turnYaw, double turnPitch) {
        project.follow = false;
        project.path = false;
        yaw += (float) turnYaw;
        pitch = Math.clamp(pitch + (float) turnPitch, -89.9f, 89.9f);
        double a = Math.toRadians(yaw);
        x -= forward * Math.sin(a) + right * Math.cos(a);
        z += forward * Math.cos(a) - right * Math.sin(a);
        y += up;
    }

    void orbitSelected() {
        project.follow = false;
        project.path = false;
        if (actors.isEmpty()) return;
        Actor target = actors.stream().filter(a -> a.name().equals(project.actor)).findFirst().orElse(actors.getFirst());
        Vec3 eye = new Vec3(target.x(), target.eyeY(), target.z());
        for (double d : new double[]{3.6, 2.4, 1.4}) {
            for (int angleOffset : new int[]{150, 210, 120, 240, 90, 270, 30, -30}) {
                double angle = Math.toRadians(target.body() + angleOffset);
                Vec3 dest = eye.add(Math.sin(angle)*d, 0.28*d, -Math.cos(angle)*d);
                BlockHitResult hit = level.clip(new ClipContext(eye,dest,ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,viewer));
                if (hit.getType() != HitResult.Type.MISS) continue;
                x = dest.x; y = dest.y; z = dest.z;
                yaw = (float) Math.toDegrees(Math.atan2(x - target.x(), target.z() - z));
                pitch = 23f;
                return;
            }
        }
        project.follow = true;
    }

    record PickHit(Cell cell, Cell adjacent, BlockState state) {}

    PickHit pickAtScreen(double sx, double sy, int screenW, int screenH) {
        double aspect = (double) screenW / Math.max(1, screenH);
        double tanHalf = Math.tan(Math.toRadians(fov * 0.5));
        double ndcX = (2.0 * sx / Math.max(1, screenW) - 1.0) * tanHalf * aspect;
        double ndcY = (1.0 - 2.0 * sy / Math.max(1, screenH)) * tanHalf;
        double syaw = Math.sin(Math.toRadians(yaw)), cyaw = Math.cos(Math.toRadians(yaw));
        double sp = Math.sin(Math.toRadians(pitch)), cp = Math.cos(Math.toRadians(pitch));
        double front = cp + ndcY * sp;
        double dx = -syaw * front - ndcX * cyaw;
        double dy = -sp + ndcY * cp;
        double dz = cyaw * front - ndcX * syaw;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        Vec3 from = new Vec3(x, y, z);
        Vec3 to = from.add(dx / len * 64.0, dy / len * 64.0, dz / len * 64.0);
        BlockHitResult hit = level.clip(new ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, viewer));
        if (hit.getType() != HitResult.Type.BLOCK) return null;
        BlockPos bp = hit.getBlockPos();
        BlockPos adj = bp.relative(hit.getDirection());
        return new PickHit(new Cell(bp.getX(), bp.getY(), bp.getZ()),
                new Cell(adj.getX(), adj.getY(), adj.getZ()),
                level.getBlockState(bp));
    }

    /** Project a 3D world point to GUI screen coordinates (or null if behind camera). */
    int[] project(double px, double py, double pz, int screenW, int screenH) {
        double dx = px - x, dy = py - y, dz = pz - z;
        double syaw = Math.sin(Math.toRadians(yaw)), cyaw = Math.cos(Math.toRadians(yaw));
        double sp = Math.sin(Math.toRadians(pitch)), cp = Math.cos(Math.toRadians(pitch));
        double front = dz * cyaw - dx * syaw;
        double depth = front * cp - dy * sp;
        if (depth <= 0.1) return null;
        double focal = (screenH * 0.5) / Math.tan(Math.toRadians(fov * 0.5));
        int u = (int) Math.round(screenW * 0.5 - (dx * cyaw + dz * syaw) * focal / depth);
        int v = (int) Math.round(screenH * 0.5 - (dy * cp + front * sp) * focal / depth);
        return new int[]{u, v};
    }

    void beforeFrame() {
        if (closed) return;
        // Re-assert camera entity position right before rendering so Minecraft never drifts it.
        viewer.setPose(Pose.STANDING);
        double vy = this.y - viewer.getEyeHeight(Pose.STANDING);
        viewer.setPos(this.x, vy, this.z);
        viewer.setYRot(this.yaw);
        viewer.setXRot(this.pitch);
        viewer.setYHeadRot(this.yaw);
        viewer.yBodyRot = this.yaw;
        viewer.xBob=viewer.xBobO=this.pitch;
        viewer.yBob=viewer.yBobO=this.yaw;
        Platform.setOldPosRot(viewer, this.x, vy, this.z, this.yaw, this.pitch);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (current == this) current = null;
        for (var skin : registeredSkins) Assets.releaseSkin(mc, skin.id());
        registeredSkins.clear();
        io.github.angelicleader.mccam.mixin.FogAccess.mccamEnabled(savedFog);
        Platform.hidden(mc, savedHideGui);
        mc.options.setCameraType(savedPerspective);
        mc.options.fov().set(savedFov);
        packs.unmount(mc);
        if (mc.level == level) Platform.clearLevel(mc);
    }
}
