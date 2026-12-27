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
import java.util.*;
import static io.github.angelicleader.mccam.Scene.*;

/** Continuously records loaded chunks (loads, reloads, unloads, block edits), lighting, biomes, block entities, players, and nearby entities. */
final class WorldSampler {
    private static final int MAX_ENTITIES = 256;

    private final ClientLevel level;
    private final Writer sink;
    private final int maxRadius; // <= 0 means ALL loaded chunks
    private final boolean recordEntities;
    private final Map<BlockState, Character> palette = new IdentityHashMap<>();
    private final Map<String, Character> biomePalette = new HashMap<>();
    private final Set<Long> seenChunks = new HashSet<>();
    private final Map<Cell, Long> sectionHashes = new HashMap<>();
    private final Map<Cell, Integer> beHashes = new HashMap<>();
    private final Set<Long> pendingSet = new LinkedHashSet<>();
    private final List<LevelChunk> sweepBuffer = new ArrayList<>();
    private final Map<String, String> skins = new HashMap<>();
    private int sweepCursor;
    private long lastSkin = -2000;
    private long lastWorldState = -2000;
    private long lastDayTime = Long.MIN_VALUE;
    private float lastRain = -1f, lastThunder = -1f;
    private int lastEntityTick = -10;
    private int tickCounter;

    WorldSampler(ClientLevel level, Writer sink, int radius, boolean recordEntities) {
        this.level = level;
        this.sink = sink;
        this.maxRadius = radius;
        this.recordEntities = recordEntities;
        biomePalette.put("minecraft:plains", (char) 0);
        try {
            sink.biomePalette("minecraft:plains");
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
        sink.palette(state.toString());
        return value;
    }

    private char encodeBiome(String biomeId) throws IOException {
        if (biomeId == null || biomeId.isEmpty()) return 0;
        Character id = biomePalette.get(biomeId);
        if (id != null) return id;
        if (biomePalette.size() >= 65535) return 0;
        char value = (char) biomePalette.size();
        biomePalette.put(biomeId, value);
        sink.biomePalette(biomeId);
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

    /** Capture a chunk immediately before it unloads so nothing disappears during fast travel. */
    void onUnload(long ms, LevelChunk chunk, BlockPos center) throws IOException {
        if (chunk == null || chunk.getLevel() != level) return;
        ChunkPos cp = chunk.getPos();
        if (!inRadius(Platform.chunkX(cp), Platform.chunkZ(cp), center)) return;
        captureChunk(ms, chunk, null, null);
        pendingSet.remove(chunkKey(Platform.chunkX(cp), Platform.chunkZ(cp)));
    }

    /** Immediately capture single block changes, ensuring the chunk base snapshot exists first. */
    void changed(long ms, LevelChunk chunk, BlockPos pos, BlockState before, BlockState after) throws IOException {
        ChunkPos cp = chunk.getPos();
        long key = chunkKey(Platform.chunkX(cp), Platform.chunkZ(cp));
        if (!seenChunks.contains(key)) {
            captureChunk(ms, chunk, pos, before);
        }
        sink.change(ms, new Cell(pos.getX(), pos.getY(), pos.getZ()), encode(after));
        BlockEntity be = chunk.getBlockEntity(pos);
        Cell cell = new Cell(pos.getX(), pos.getY(), pos.getZ());
        if (be != null) {
            byte[] nbt = Assets.blockEntityTag(level, be);
            if (nbt != null) {
                int h = Arrays.hashCode(nbt);
                Integer prev = beHashes.put(cell, h);
                if (prev == null || prev != h) sink.blockEntity(ms, cell, nbt);
            }
        } else if (beHashes.remove(cell) != null) {
            sink.blockEntity(ms, cell, null);
        }
    }

    void scanAllImmediate(long ms, BlockPos center) throws IOException {
        sweepBuffer.clear();
        Platform.forEachLoadedChunk(level, c -> {
            if (inRadius(Platform.chunkX(c.getPos()), Platform.chunkZ(c.getPos()), center)) sweepBuffer.add(c);
        });
        sweepBuffer.sort(Comparator.comparingInt(c -> {
            int dx = Platform.chunkX(c.getPos()) - (center.getX() >> 4);
            int dz = Platform.chunkZ(c.getPos()) - (center.getZ() >> 4);
            return dx * dx + dz * dz;
        }));
        long deadline = System.nanoTime() + 18_000_000L;
        for (LevelChunk c : sweepBuffer) {
            captureChunk(ms, c, null, null);
            if (System.nanoTime() >= deadline) {
                pendingSet.add(chunkKey(Platform.chunkX(c.getPos()), Platform.chunkZ(c.getPos())));
            }
        }
        // Queue remaining chunks that exceeded the first-tick budget.
        for (LevelChunk c : sweepBuffer) {
            long k = chunkKey(Platform.chunkX(c.getPos()), Platform.chunkZ(c.getPos()));
            if (!seenChunks.contains(k)) pendingSet.add(k);
        }
        sweepBuffer.clear();
    }

    void scan(long ms, BlockPos center) throws IOException {
        long deadline = System.nanoTime() + 5_000_000L;

        // 1. Drain priority queue (newly loaded / reloaded chunks) first.
        if (!pendingSet.isEmpty()) {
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

        // 2. Continuously sweep all currently loaded chunks so no reload or edit is ever missed.
        if (System.nanoTime() >= deadline) return;
        if (sweepBuffer.isEmpty() || sweepCursor >= sweepBuffer.size()) {
            sweepBuffer.clear();
            Platform.forEachLoadedChunk(level, c -> {
                if (inRadius(Platform.chunkX(c.getPos()), Platform.chunkZ(c.getPos()), center)) sweepBuffer.add(c);
            });
            sweepCursor = 0;
        }
        while (sweepCursor < sweepBuffer.size() && System.nanoTime() < deadline) {
            LevelChunk chunk = sweepBuffer.get(sweepCursor++);
            if (chunk == null || chunk.getLevel() != level) continue;
            ChunkPos cp = chunk.getPos();
            LevelChunk live = level.getChunkSource().getChunk(Platform.chunkX(cp), Platform.chunkZ(cp), ChunkStatus.FULL, false);
            if (live == chunk) captureChunk(ms, chunk, null, null);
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
                    sink.section(ms, secKey, new char[4096]);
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
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState st = (hasOverride && x == ox && y == oy && z == oz)
                                ? overrideState : section.getBlockState(x, y, z);
                        hash ^= System.identityHashCode(st);
                        hash *= 1099511628211L;
                    }
                }
            }
            if (prevHash != null && prevHash == hash) continue;
            sectionHashes.put(secKey, hash);

            char[] data = new char[4096];
            for (int i = 0; i < 4096; i++) {
                int x = i & 15, z = (i >> 4) & 15, y = i >> 8;
                BlockState st = (hasOverride && x == ox && y == oy && z == oz)
                        ? overrideState : section.getBlockState(x, y, z);
                data[i] = encode(st);
            }
            sink.section(ms, secKey, data);

            // Biomes (4x4x4 quart grid per section).
            char[] biomes = new char[64];
            for (int qy = 0; qy < 4; qy++) {
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        var holder = section.getNoiseBiome(qx, qy, qz);
                        biomes[qx | (qz << 2) | (qy << 4)] = encodeBiome(Assets.biomeId(holder));
                    }
                }
            }
            sink.sectionBiomes(secKey, biomes);

            // Section lighting (sky & block nibbles).
            SectionPos sp = SectionPos.of(cx, sy, cz);
            DataLayer skyLayer = skyListener.getDataLayerData(sp);
            DataLayer blkLayer = blkListener.getDataLayerData(sp);
            byte[] skyBytes = (skyLayer != null && !skyLayer.isEmpty()) ? skyLayer.getData() : null;
            byte[] blkBytes = (blkLayer != null && !blkLayer.isEmpty()) ? blkLayer.getData() : null;
            if (skyBytes != null || blkBytes != null) {
                sink.sectionLight(secKey,
                        skyBytes != null && skyBytes.length == 2048 ? skyBytes : null,
                        blkBytes != null && blkBytes.length == 2048 ? blkBytes : null);
            }
        }

        // Capture block entities (chests, signs, banners, beds, skulls, shulkers, etc.).
        for (var entry : chunk.getBlockEntities().entrySet()) {
            BlockPos bp = entry.getKey();
            BlockEntity be = entry.getValue();
            if (be == null) continue;
            byte[] nbt = Assets.blockEntityTag(level, be);
            if (nbt == null) continue;
            Cell cell = new Cell(bp.getX(), bp.getY(), bp.getZ());
            int h = Arrays.hashCode(nbt);
            Integer prev = beHashes.put(cell, h);
            if (prev == null || prev != h) sink.blockEntity(ms, cell, nbt);
        }
    }

    private Actor actor(AbstractClientPlayer p, long ms) throws IOException {
        String name = p.getName().getString();
        if (ms - lastSkin >= 2000 || !skins.containsKey(name)) {
            var id = Assets.skin(p);
            if (id != null && !id.toString().equals(skins.get(name))) {
                Skin skin = Assets.readSkin(p, id);
                if (skin != null) {
                    sink.skin(name, skin);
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
                Assets.itemId(p.getMainHandItem()),
                Assets.itemId(p.getOffhandItem()),
                Assets.itemId(p.getItemBySlot(EquipmentSlot.HEAD)),
                Assets.itemId(p.getItemBySlot(EquipmentSlot.CHEST)),
                Assets.itemId(p.getItemBySlot(EquipmentSlot.LEGS)),
                Assets.itemId(p.getItemBySlot(EquipmentSlot.FEET))
        );
    }

    void track(long ms, AbstractClientPlayer local) throws IOException {
        tickCounter++;
        // Record world time/weather dynamically.
        long dt = Assets.dayTime(level);
        float rain = level.getRainLevel(1f);
        float thunder = level.getThunderLevel(1f);
        if (ms - lastWorldState >= 1000 || Math.abs(dt - lastDayTime) > 25
                || Math.abs(rain - lastRain) > 0.02f || Math.abs(thunder - lastThunder) > 0.02f) {
            sink.worldState(ms, dt, rain, thunder);
            lastWorldState = ms;
            lastDayTime = dt;
            lastRain = rain;
            lastThunder = thunder;
        }

        // Record all players visible to the client.
        List<Actor> list = new ArrayList<>();
        list.add(actor(local, ms));
        for (var player : level.players()) {
            if (player != local) list.add(actor(player, ms));
        }
        if (ms - lastSkin >= 2000) lastSkin = ms;
        sink.frame(ms, list);

        // Optionally record nearby non-player entities (mobs, animals, items, boats, etc.).
        if (recordEntities && tickCounter - lastEntityTick >= 2) {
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
            sink.entityFrame(ms, entities);
        }
    }
}
