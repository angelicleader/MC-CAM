package io.github.angelicleader.mccam;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import java.io.IOException;
import net.minecraft.world.item.ItemStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import com.mojang.serialization.JsonOps;
import java.util.*;
import static io.github.angelicleader.mccam.Scene.*;

/** Continuously records loaded chunks (loads, reloads, unloads, block edits), lighting, biomes, block entities, players, and nearby entities. */
final class WorldSampler {
    private static final int MAX_ENTITIES = 256;

    private final ClientLevel level;
    private final AsyncWriter sink;
    private final int maxRadius; // <= 0 means ALL loaded chunks
    private final boolean recordEntities;
    private final Map<BlockState, Character> palette = new IdentityHashMap<>();
    private final Map<String, Character> biomePalette = new HashMap<>();
    private final Set<Long> seenChunks = new HashSet<>();
    private final Map<Cell, Long> sectionHashes = new HashMap<>();
    private final Map<Cell, Integer> beHashes = new HashMap<>();
    private final Set<Long> pendingSet = new LinkedHashSet<>();
    private final List<LevelChunk> sweepBuffer = new ArrayList<>();
    private int skinReads;
    private final Map<String, String> skins = new HashMap<>();
    private long lastSkin = -2000;
    private long lastWorldState = -2000;
    private long lastDayTime = Long.MIN_VALUE;
    private float lastRain = -1f, lastThunder = -1f;
    private int lastEntityTick = -10;
    private int tickCounter;

    WorldSampler(ClientLevel level, AsyncWriter sink, int radius, boolean recordEntities) {
        this.level = level;
        this.sink = sink;
        this.maxRadius = radius;
        this.recordEntities = recordEntities;
        biomePalette.put("minecraft:plains", (char) 0);
        try {
            sink.submit(w -> w.biomePalette("minecraft:plains"));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private char encode(BlockState state) throws IOException {
        if (state == null || state.isAir()) return 0;
        Character id = palette.get(state);
        if (id != null) return id;
        if (palette.size() >= 65535) throw new IOException("Слишком много уникальных состояний блоков");
        char value = (char) (palette.size() + 1);
        palette.put(state, value);
        String name = state.toString();
        sink.submit(w -> w.palette(name));
        return value;
    }

    private char encodeBiome(String biomeId) throws IOException {
        if (biomeId == null || biomeId.isEmpty()) return 0;
        Character id = biomePalette.get(biomeId);
        if (id != null) return id;
        if (biomePalette.size() >= 65535) return 0;
        char value = (char) biomePalette.size();
        biomePalette.put(biomeId, value);
        sink.submit(w -> w.biomePalette(biomeId));
        return value;
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xffffffffL);
    }

    private boolean inRadius(int cx, int cz, BlockPos center) {
        if (maxRadius <= 0) return true;
        int px = center.getX() >> 4, pz = center.getZ() >> 4;
        return Math.abs(cx - px) <= maxRadius && Math.abs(cz - pz) <= maxRadius;
    }

    /** Enqueue a chunk for capture on load or in-place reload. */
    void enqueue(int cx, int cz) {
        pendingSet.add(chunkKey(cx, cz));
    }

    /** Capture an unseen chunk immediately before it unloads so nothing disappears during fast travel. */
    void onUnload(long ms, LevelChunk chunk, BlockPos center) throws IOException {
        if (chunk == null || chunk.getLevel() != level) return;
        ChunkPos cp = chunk.getPos();
        long key = chunkKey(Platform.chunkX(cp), Platform.chunkZ(cp));
        pendingSet.remove(key);
        if (seenChunks.contains(key)) return;
        if (!inRadius(Platform.chunkX(cp), Platform.chunkZ(cp), center)) return;
        captureChunk(ms, chunk, null, null);
    }

    /** Immediately capture single block changes, ensuring the chunk base snapshot exists first. */
    void changed(long ms, LevelChunk chunk, BlockPos pos, BlockState before, BlockState after) throws IOException {
        ChunkPos cp = chunk.getPos();
        long key = chunkKey(Platform.chunkX(cp), Platform.chunkZ(cp));
        if (!seenChunks.contains(key)) {
            captureChunk(ms, chunk, pos, before);
        }
        Cell cell = new Cell(pos.getX(), pos.getY(), pos.getZ());
        char encoded = encode(after);
        sink.submit(w -> w.change(ms, cell, encoded));
        BlockEntity be = chunk.getBlockEntity(pos);
        if (be != null) {
            byte[] nbt = Assets.blockEntityTag(level, be);
            if (nbt != null) {
                int h = Arrays.hashCode(nbt);
                Integer prev = beHashes.put(cell, h);
                if (prev == null || prev != h) sink.submit(w -> w.blockEntity(ms, cell, nbt));
            }
        } else if (beHashes.remove(cell) != null) {
            sink.submit(w -> w.blockEntity(ms, cell, null));
        }
    }

    void beginScan(long ms, BlockPos center) throws IOException {
        sweepBuffer.clear();
        Platform.forEachLoadedChunk(level, c -> {
            if (inRadius(Platform.chunkX(c.getPos()), Platform.chunkZ(c.getPos()), center)) sweepBuffer.add(c);
        });
        int pcx = center.getX() >> 4, pcz = center.getZ() >> 4;
        sweepBuffer.sort(Comparator.comparingInt(c -> {
            int dx = Platform.chunkX(c.getPos()) - pcx;
            int dz = Platform.chunkZ(c.getPos()) - pcz;
            return dx * dx + dz * dz;
        }));
        // Any loads queued during warmup also appear in the sorted snapshot.
        pendingSet.clear();
        for (int i = 0; i < sweepBuffer.size(); i++) {
            LevelChunk c = sweepBuffer.get(i);
            long k = chunkKey(Platform.chunkX(c.getPos()), Platform.chunkZ(c.getPos()));
            if (i == 0) captureChunk(ms, c, null, null);
            else if (!seenChunks.contains(k)) pendingSet.add(k);
        }
        sweepBuffer.clear();
    }

    void scan(long ms, BlockPos center) throws IOException {
        int cx0=center.getX()>>4,cz0=center.getZ()>>4;
        if(maxRadius>0 && (cx0!=lastChunkX || cz0!=lastChunkZ)) {
            lastChunkX=cx0;lastChunkZ=cz0;
            Platform.forEachLoadedChunk(level,c->{
                int cx=Platform.chunkX(c.getPos()),cz=Platform.chunkZ(c.getPos());
                if(inRadius(cx,cz,center) && !seenChunks.contains(chunkKey(cx,cz))) enqueue(cx,cz);
            });
        }
        if (pendingSet.isEmpty()) return;
        long deadline = System.nanoTime() + 1_000_000L;
        Iterator<Long> it = pendingSet.iterator();
        while (it.hasNext() && System.nanoTime() < deadline) {
            long packed = it.next();
            it.remove();
            int cx = (int) (packed >> 32), cz = (int) packed;
            if (!inRadius(cx, cz, center)) continue;
            LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
            if (chunk != null) captureChunk(ms, chunk, null, null);
        }
    }

    private void captureChunk(long ms, LevelChunk chunk, BlockPos overridePos, BlockState overrideState) throws IOException {
        ChunkPos cp = chunk.getPos();
        int cx = Platform.chunkX(cp), cz = Platform.chunkZ(cp);
        seenChunks.add(chunkKey(cx, cz));
        var lightEngine = level.getChunkSource().getLightEngine();
        var skyListener = lightEngine.getLayerListener(LightLayer.SKY);
        var blkListener = lightEngine.getLayerListener(LightLayer.BLOCK);

        int count = chunk.getSections().length;
        for (int s = 0; s < count; s++) {
            var section = chunk.getSection(s);
            int sy = chunk.getSectionYFromSectionIndex(s);
            Cell secKey = new Cell(cx, sy, cz);
            boolean empty = section.hasOnlyAir() && (overridePos == null || (overridePos.getY() >> 4) != sy);
            Long prevHash = sectionHashes.get(secKey);

            if (empty) {
                if (prevHash != null && prevHash != 0L) {
                    sectionHashes.put(secKey, 0L);
                    char[] air = new char[4096];
                    sink.submit(w -> w.section(ms, secKey, air));
                } else if (prevHash == null) {
                    sectionHashes.put(secKey, 0L);
                }
                continue;
            }

            long hash = 1469598103934665603L;
            boolean hasOverride = overridePos != null && (overridePos.getY() >> 4) == sy;
            int ox = hasOverride ? (overridePos.getX() & 15) : -1;
            int oy = hasOverride ? (overridePos.getY() & 15) : -1;
            int oz = hasOverride ? (overridePos.getZ() & 15) : -1;
            char[] data = new char[4096];
            for (int y = 0; y < 16; y++) {
                int yBase = y << 8;
                for (int z = 0; z < 16; z++) {
                    int zBase = yBase | (z << 4);
                    for (int x = 0; x < 16; x++) {
                        BlockState st = (hasOverride && x == ox && y == oy && z == oz)
                                ? overrideState : section.getBlockState(x, y, z);
                        hash ^= System.identityHashCode(st);
                        hash *= 1099511628211L;
                        data[zBase | x] = encode(st);
                    }
                }
            }
            if (prevHash != null && prevHash == hash) continue;
            sectionHashes.put(secKey, hash);
            sink.submit(w -> w.section(ms, secKey, data));

            char[] biomes = new char[64];
            for (int qy = 0; qy < 4; qy++) {
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        var holder = section.getNoiseBiome(qx, qy, qz);
                        biomes[qx | (qz << 2) | (qy << 4)] = encodeBiome(Assets.biomeId(holder));
                    }
                }
            }
            sink.submit(w -> w.sectionBiomes(secKey, biomes));

            SectionPos sp = SectionPos.of(cx, sy, cz);
            DataLayer skyLayer = skyListener.getDataLayerData(sp);
            DataLayer blkLayer = blkListener.getDataLayerData(sp);
            byte[] skyBytes = (skyLayer != null && !skyLayer.isEmpty() && skyLayer.getData().length == 2048)
                    ? skyLayer.getData().clone() : null;
            byte[] blkBytes = (blkLayer != null && !blkLayer.isEmpty() && blkLayer.getData().length == 2048)
                    ? blkLayer.getData().clone() : null;
            if (skyBytes != null || blkBytes != null) {
                sink.submit(w -> w.sectionLight(secKey, skyBytes, blkBytes));
            }
        }

        for (var entry : chunk.getBlockEntities().entrySet()) {
            BlockPos bp = entry.getKey();
            BlockEntity be = entry.getValue();
            if (be == null) continue;
            byte[] nbt = Assets.blockEntityTag(level, be);
            if (nbt == null) continue;
            Cell cell = new Cell(bp.getX(), bp.getY(), bp.getZ());
            int h = Arrays.hashCode(nbt);
            Integer prev = beHashes.put(cell, h);
            if (prev == null || prev != h) sink.submit(w -> w.blockEntity(ms, cell, nbt));
        }
    }

    private record Seen(ItemStack stack,String key) {}
    private final Map<String,Seen[]> loadouts=new HashMap<>();
    private final Map<String,String> encoded=new HashMap<>();
    private final Map<String,Component> labels=new HashMap<>();
    private int lastChunkX=Integer.MIN_VALUE,lastChunkZ;
    private Hud previousHud;
    private List<Component> lastSidebar=List.of();

    private String textJson(Component component) {
        try {
            var ops=level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
            String json=ComponentSerialization.CODEC.encodeStart(ops,component).getOrThrow().toString();
            if(json.length()<21000)return json;
        }catch(RuntimeException ignored){}
        return new com.google.gson.JsonPrimitive(component.getString(2048)).toString();
    }

    void message(long ms,Component text) throws IOException {
        String json=textJson(text);
        sink.submit(w->w.message(ms,json));
    }

    private void scoreboard(long ms) throws IOException {
        var sb=level.getScoreboard();
        var objective=sb.getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR);
        List<Component> lines=new ArrayList<>();
        if(objective!=null) {
            lines.add(objective.getDisplayName().copy());
            var format=objective.numberFormatOrDefault(net.minecraft.network.chat.numbers.StyledFormat.SIDEBAR_DEFAULT);
            sb.listPlayerScores(objective).stream().filter(e->!e.isHidden())
                .sorted(Comparator.comparingInt(net.minecraft.world.scores.PlayerScoreEntry::value).reversed()
                        .thenComparing(net.minecraft.world.scores.PlayerScoreEntry::owner,String.CASE_INSENSITIVE_ORDER))
                .limit(15).forEach(entry->{
                    var line=net.minecraft.world.scores.PlayerTeam.formatNameForTeam(sb.getPlayersTeam(entry.owner()),entry.ownerName());
                    var score=entry.formatValue(format);
                    if(!score.getString().isBlank())line.append("  ").append(score);
                    lines.add(line);
                });
        }
        if(!lastSidebar.equals(lines)) {
            var encodedLines=lines.stream().map(this::textJson).toList();
            sink.submit(w->w.sidebar(ms,encodedLines));
            lastSidebar=lines;
        }
    }

    private String item(Seen[] slots,int index,ItemStack stack) throws IOException {
        if(stack.isEmpty()){slots[index]=null;return "";}
        Seen seen=slots[index];
        if(seen!=null && ItemStack.matches(stack,seen.stack))return seen.key;
        String base=Assets.itemId(stack), key=base;
        try {
            var ops=level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
            String json=ItemStack.CODEC.encodeStart(ops,stack).getOrThrow().toString();
            if(json.length()<21000) {
                String ref=encoded.get(json);
                if(ref==null) {
                    String token="#"+encoded.size();
                    sink.submit(w->w.stack(token,base,json));
                    encoded.put(json,token);
                    ref=token;
                }
                key=ref;
            }
        } catch(RuntimeException e) {McCam.LOG.debug("Cannot encode {}",base,e);}
        slots[index]=new Seen(stack.copy(),key);
        return key;
    }

    private void label(AbstractClientPlayer player,String name,long ms) throws IOException {
        Component display=player.getDisplayName();
        var connection=net.minecraft.client.Minecraft.getInstance().getConnection();
        var info=connection==null?null:connection.getPlayerInfo(player.getUUID());
        if(info!=null && info.getTabListDisplayName()!=null && display!=null && display.getString().equals(name))
            display=info.getTabListDisplayName();
        if(display==null || display.equals(labels.get(name)))return;
        labels.put(name,display.copy());
        try {
            var ops=level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
            String json=ComponentSerialization.CODEC.encodeStart(ops,display).getOrThrow().toString();
            if(json.length()<21000)sink.submit(w->w.label(ms,name,json));
        } catch(RuntimeException e) {McCam.LOG.debug("Cannot encode player label",e);}
    }

    private Actor actor(AbstractClientPlayer p, long ms) throws IOException {
        String name = p.getName().getString();
        var slots=loadouts.computeIfAbsent(name,k->new Seen[15]);
        if(tickCounter%5==1 || !labels.containsKey(name))label(p,name,ms);
        if (skinReads<2 && (ms - lastSkin >= 2000 || !skins.containsKey(name))) {
            skins.putIfAbsent(name,"");
            var id = Assets.skin(p);
            if (id != null && !id.toString().equals(skins.get(name))) {
                skinReads++;
                Skin skin = Assets.readSkin(p, id);
                if (skin != null) {
                    sink.submit(w -> w.skin(name, skin));
                    skins.put(name, id.toString());
                }
            }
        }
        int flags = 0;
        if (p.isCrouching()) flags |= FLAG_CROUCH;
        if (p.isSprinting()) flags |= FLAG_SPRINT;
        if (p.isSwimming()) flags |= FLAG_SWIM;
        if (p.isFallFlying()) flags |= FLAG_FALL_FLYING;
        if (p.isInvisible()) flags |= FLAG_INVISIBLE;
        if (p.onGround()) flags |= FLAG_ON_GROUND;
        int swing = Platform.swingHand(p);
        if (swing == 1) flags |= FLAG_SWING_MAIN;
        else if (swing == 2) flags |= FLAG_SWING_OFF;
        return new Actor(
                p.getUUID().toString(), name,
                p.getX(), p.getY(), p.getZ(),
                p.getYRot(), p.getXRot(), p.getYHeadRot(), p.yBodyRot,
                flags, p.hurtTime,
                item(slots,0,p.getMainHandItem()),
                item(slots,1,p.getOffhandItem()),
                item(slots,2,p.getItemBySlot(EquipmentSlot.HEAD)),
                item(slots,3,p.getItemBySlot(EquipmentSlot.CHEST)),
                item(slots,4,p.getItemBySlot(EquipmentSlot.LEGS)),
                item(slots,5,p.getItemBySlot(EquipmentSlot.FEET))
        );
    }

    void track(long ms, AbstractClientPlayer local) throws IOException {
        tickCounter++;
        skinReads=0;
        if(tickCounter%4==1 && Settings.Option.HUD.value==0)scoreboard(ms);
        // Record world time/weather dynamically.
        long dt = Assets.dayTime(level);
        float rain = level.getRainLevel(1f);
        float thunder = level.getThunderLevel(1f);
        if (ms - lastWorldState >= 1000 || Math.abs(dt - lastDayTime) > 25
                || Math.abs(rain - lastRain) > 0.02f || Math.abs(thunder - lastThunder) > 0.02f) {
            sink.submit(w -> w.worldState(ms, dt, rain, thunder));
            lastWorldState = ms;
            lastDayTime = dt;
            lastRain = rain;
            lastThunder = thunder;
        }

        // Record all players visible to the client.
        List<Actor> list = new ArrayList<>();
        list.add(actor(local, ms));
        Seen[] slots=loadouts.get(list.getFirst().name());
        var hotbar=new ArrayList<String>(9);
        for(int i=0;i<9;i++) hotbar.add(item(slots,6+i,local.getInventory().getItem(i)));
        Hud hud=new Hud(Platform.selected(local),local.getHealth(),local.getFoodData().getFoodLevel(),
                local.experienceLevel,local.experienceProgress,local.getArmorValue(),hotbar);
        if(!hud.equals(previousHud)) {
            sink.submit(w->w.hud(ms,hud));
            previousHud=hud;
        }
        for (var player : level.players()) {
            if (player != local) list.add(actor(player, ms));
        }
        if (ms - lastSkin >= 2000) lastSkin = ms;
        sink.submit(w -> w.frame(ms, list));

        if (recordEntities && tickCounter - lastEntityTick >= 4) {
            lastEntityTick = tickCounter;
            List<EntityData> entities = new ArrayList<>();
            double lx = local.getX(), ly = local.getY(), lz = local.getZ();
            List<Entity> candidates = new ArrayList<>();
            for (Entity e : level.entitiesForRendering()) {
                if (e == null || e instanceof Player || e.isRemoved()) continue;
                if (e.distanceToSqr(lx, ly, lz) <= 96.0 * 96.0) candidates.add(e);
            }
            if (candidates.size() > MAX_ENTITIES) {
                candidates.sort(Comparator.comparingDouble(e -> e.distanceToSqr(lx, ly, lz)));
                candidates = candidates.subList(0, MAX_ENTITIES);
            }
            for (Entity e : candidates) {
                String type = Assets.entityTypeId(e);
                if (type == null || type.isEmpty()) continue;
                int flags = (e.onGround() ? FLAG_ON_GROUND : 0) | (e.isInvisible() ? FLAG_INVISIBLE : 0);
                int hurt = e instanceof LivingEntity lv ? lv.hurtTime : 0;
                float head = e instanceof LivingEntity lv ? lv.getYHeadRot() : e.getYRot();
                entities.add(new EntityData(e.getId(), type,
                        e.getX(), e.getY(), e.getZ(),
                        e.getYRot(), e.getXRot(), head, flags, hurt));
            }
            sink.submit(w -> w.entityFrame(ms, entities));
        }
    }
}
