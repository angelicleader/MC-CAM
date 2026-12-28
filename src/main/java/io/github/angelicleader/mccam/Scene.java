package io.github.angelicleader.mccam;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Append-only replay capture (v5, with backwards-compatible v1–v4 reading). */
public final class Scene {
    static final int MAGIC_V1 = 0x4d434301;
    static final int MAGIC_V2 = 0x4d434302;
    static final int MAGIC_V3 = 0x4d434303;
    static final int MAGIC_V4 = 0x4d434304;
    static final int MAGIC = 0x4d434305;
    public record Lens(long ms, double x, double y, double z, float yaw, float pitch, float fov) {}
    record Hud(int selected, float health, int food, int xp, float progress, int armor, List<String> slots) {}
    record StackData(String base, String json) {}
    final NavigableMap<Long,List<String>> sidebar=new TreeMap<>();
    final NavigableMap<Long,List<String>> messages=new TreeMap<>();
    SourceMedia media;
    boolean oldMix;
    final List<String> packRefs=new ArrayList<>();
    final Map<String,StackData> stacks = new HashMap<>();
    final Map<String,NavigableMap<Long,String>> labels = new HashMap<>();
    final NavigableMap<Long,Hud> hud = new TreeMap<>();
    final NavigableMap<Long,Lens> lens = new TreeMap<>();

    String framesOwner() {return frames.isEmpty()?"":frames.getFirst().actors.getFirst().name;}
    Lens lensAt(long ms) {
        if (lens.isEmpty()) return null;
        var left = lens.floorEntry(ms);
        var right = lens.higherEntry(ms);
        if (left == null) return lens.firstEntry().getValue();
        Lens a = left.getValue();
        if (right == null || a.ms == ms) return a;
        Lens b = right.getValue();
        double dx=b.x-a.x,dy=b.y-a.y,dz=b.z-a.z;
        if (dx*dx+dy*dy+dz*dz>100 || b.ms-a.ms>500) return a;
        float t=(float)(ms-a.ms)/(b.ms-a.ms);
        return new Lens(ms,a.x+dx*t,a.y+dy*t,a.z+dz*t,angle(a.yaw,b.yaw,t),
                a.pitch+(b.pitch-a.pitch)*t,a.fov+(b.fov-a.fov)*t);
    }

    static final int FLAG_CROUCH = 1;
    static final int FLAG_SPRINT = 2;
    static final int FLAG_SWIM = 4;
    static final int FLAG_FALL_FLYING = 8;
    static final int FLAG_INVISIBLE = 16;
    static final int FLAG_ON_GROUND = 32;
    static final int FLAG_SWING_MAIN = 64;
    static final int FLAG_SWING_OFF = 128;

    record Cell(int x, int y, int z) {
        Cell section() { return new Cell(x >> 4, y >> 4, z >> 4); }
        int index() { return (x & 15) | ((z & 15) << 4) | ((y & 15) << 8); }
        Cell offset(int dx, int dy, int dz) { return new Cell(x + dx, y + dy, z + dz); }
    }

    record Actor(
            String uuid, String name,
            double x, double y, double z,
            float yaw, float pitch, float headYaw, float body,
            int flags, int hurtTime,
            String mainItem, String offItem,
            String helmet, String chest, String legs, String boots
    ) {
        Actor(String name, double x, double y, double z, float yaw, float pitch) {
            this(offlineUuid(name), name, x, y, z, yaw, pitch, yaw, yaw, FLAG_ON_GROUND, 0,
                    "", "", "", "", "", "");
        }
        Actor(String name, double x, double y, double z, float yaw, float pitch, float body, boolean crouch) {
            this(offlineUuid(name), name, x, y, z, yaw, pitch, yaw, body,
                    (crouch ? FLAG_CROUCH : 0) | FLAG_ON_GROUND, 0, "", "", "", "", "", "");
        }
        boolean crouch() { return (flags & FLAG_CROUCH) != 0; }
        boolean sprint() { return (flags & FLAG_SPRINT) != 0; }
        boolean swim() { return (flags & FLAG_SWIM) != 0; }
        boolean fallFlying() { return (flags & FLAG_FALL_FLYING) != 0; }
        boolean invisible() { return (flags & FLAG_INVISIBLE) != 0; }
        boolean onGround() { return (flags & FLAG_ON_GROUND) != 0; }
        boolean swingMain() { return (flags & FLAG_SWING_MAIN) != 0; }
        boolean swingOff() { return (flags & FLAG_SWING_OFF) != 0; }
        double eyeY() { return y + (crouch() ? 1.27 : 1.62); }
    }

    record EntityData(
            int id, String type,
            double x, double y, double z,
            float yaw, float pitch, float headYaw,
            int flags, int hurtTime
    ) {
        boolean onGround() { return (flags & FLAG_ON_GROUND) != 0; }
        boolean invisible() { return (flags & FLAG_INVISIBLE) != 0; }
    }

    record Skin(boolean slim, int[] pixels) {}
    record Frame(long ms, List<Actor> actors) {}
    record EntityFrame(long ms, List<EntityData> entities) {}
    record WorldState(long ms, long dayTime, float rainLevel, float thunderLevel) {}
    record Change(long ms, Cell section, int index, char before, char after) {
        Cell blockPos() {
            return new Cell((section.x << 4) | (index & 15),
                    (section.y << 4) | ((index >>> 8) & 15),
                    (section.z << 4) | ((index >>> 4) & 15));
        }
    }
    record BeEvent(long ms, Cell pos, byte[] before, byte[] after) {}

    final Map<Cell, char[]> map = new HashMap<>();
    final Map<Cell, char[]> sectionBiomes = new HashMap<>();
    final Map<Cell, byte[]> skyLight = new HashMap<>();
    final Map<Cell, byte[]> blockLight = new HashMap<>();
    final Map<Cell, byte[]> blockEntities = new HashMap<>();
    final List<String> palette = new ArrayList<>(List.of("air"));
    final List<String> biomePalette = new ArrayList<>(List.of("minecraft:plains"));
    final Map<String, Skin> skins = new HashMap<>();
    final List<Mixer.Sound> sounds = new ArrayList<>();
    final Set<String> names = new LinkedHashSet<>();
    final List<Change> changes = new ArrayList<>();
    final List<BeEvent> beEvents = new ArrayList<>();
    private final List<Frame> frames = new ArrayList<>();
    private final List<EntityFrame> entityFrames = new ArrayList<>();
    private final List<WorldState> worldStates = new ArrayList<>();
    final Set<Cell> dirty = new HashSet<>();
    final List<Cell> dirtyBlocks = new ArrayList<>();
    final List<Cell> dirtyBlockEntities = new ArrayList<>();
    private int cursor, beCursor;
    long duration;
    int time, weather;
    boolean fog, legacy;
    String dimension = "minecraft:overworld";
    int minY = -64, height = 384;
    int minChunkX = Integer.MAX_VALUE, maxChunkX = Integer.MIN_VALUE;
    int minChunkZ = Integer.MAX_VALUE, maxChunkZ = Integer.MIN_VALUE;
    boolean hasChunkBounds;

    static String offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    int chunkCount() {
        var chunks = new HashSet<Long>();
        for (Cell c : map.keySet()) chunks.add(((long) c.x << 32) | (c.z & 0xffffffffL));
        return chunks.size();
    }

    private void recordBounds(int cx, int cz) {
        if (cx < minChunkX) minChunkX = cx;
        if (cx > maxChunkX) maxChunkX = cx;
        if (cz < minChunkZ) minChunkZ = cz;
        if (cz > maxChunkZ) maxChunkZ = cz;
        hasChunkBounds = true;
    }

    /** Dispatches Scene.Writer calls onto a background thread in strict FIFO order so recording never stalls the render thread. */
    static final class AsyncWriter {
        private final Writer writer;
        private final java.util.concurrent.ExecutorService executor =
                java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "MC-CAM writer");
                    t.setDaemon(true);
                    return t;
                });
        private volatile IOException error;

        AsyncWriter(Writer writer) { this.writer = writer; }

        void submit(WriterTask task) throws IOException {
            IOException e = error;
            if (e != null) throw e;
            executor.execute(() -> {
                try { task.run(writer); }
                catch (IOException ex) { error = ex; }
                catch (RuntimeException ex) {error=new IOException("Scene encoding failed",ex);}
            });
        }

        void finishAndClose(long ms) throws IOException {
            executor.execute(() -> {
                try { writer.finish(ms); }
                catch (IOException ex) { error = ex; }
                finally {
                    try { writer.close(); }
                    catch (IOException ex) { if (error == null) error = ex; }
                }
            });
            executor.shutdown();
            try {
                if(!executor.awaitTermination(60,java.util.concurrent.TimeUnit.SECONDS))
                    throw new IOException("Запись не успела завершиться");
            } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new IOException(ie); }
            if (error != null) throw error;
        }

        void abort() {
            executor.shutdownNow();
            try { writer.close(); } catch (IOException ignored) {}
        }

        @FunctionalInterface
        interface WriterTask { void run(Writer w) throws IOException; }
    }

    static final class Writer implements Closeable {
        private final DataOutputStream out;
        private boolean closed;

        Writer(Path file, int time, int weather, boolean fog) throws IOException {
            this(file, time, weather, fog, "minecraft:overworld", -64, 384);
        }

        Writer(Path file, int time, int weather, boolean fog, String dimension, int minY, int height) throws IOException {
            out = new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(file)), 65536));
            out.writeInt(MAGIC);
            out.writeByte(time);
            out.writeByte(weather);
            out.writeBoolean(fog);
            out.writeUTF(dimension == null ? "minecraft:overworld" : dimension);
            out.writeInt(minY);
            out.writeInt(height);
        }

        void pack(String ref) throws IOException {
            out.writeByte(19);
            out.writeUTF(ref);
        }

        void sidebar(long ms,List<String> lines) throws IOException {
            out.writeByte(17); out.writeLong(ms); out.writeByte(lines.size());
            for(String line:lines)out.writeUTF(line);
        }
        void message(long ms,String json) throws IOException {
            out.writeByte(18); out.writeLong(ms); out.writeUTF(json);
        }
        void lens(Lens p) throws IOException {
            out.writeByte(13); out.writeLong(p.ms);
            out.writeDouble(p.x); out.writeDouble(p.y); out.writeDouble(p.z);
            out.writeFloat(p.yaw); out.writeFloat(p.pitch); out.writeFloat(p.fov);
        }
        void stack(String key,String base,String json) throws IOException {
            out.writeByte(14); out.writeUTF(key); out.writeUTF(base); out.writeUTF(json);
        }
        void label(long ms,String name,String json) throws IOException {
            out.writeByte(15); out.writeLong(ms); out.writeUTF(name); out.writeUTF(json);
        }
        void hud(long ms,Hud h) throws IOException {
            out.writeByte(16); out.writeLong(ms);
            out.writeByte(h.selected); out.writeFloat(h.health); out.writeByte(h.food);
            out.writeInt(h.xp); out.writeFloat(h.progress); out.writeByte(Math.clamp(h.armor,0,30));
            for(String item:h.slots) out.writeUTF(item);
        }

        synchronized void palette(String state) throws IOException {
            if (closed) return;
            out.writeByte(1);
            out.writeUTF(state);
        }

        synchronized void biomePalette(String biomeId) throws IOException {
            if (closed) return;
            out.writeByte(7);
            out.writeUTF(biomeId);
        }

        private void position(int type, long ms, Cell key) throws IOException {
            out.writeByte(type);
            out.writeLong(ms);
            out.writeInt(key.x);
            out.writeInt(key.y);
            out.writeInt(key.z);
        }

        synchronized void section(long ms, Cell key, char[] blocks) throws IOException {
            if (closed) return;
            position(2, ms, key);
            for (int i = 0; i < 4096;) {
                int j = i + 1;
                while (j < 4096 && blocks[j] == blocks[i]) j++;
                out.writeShort(j - i);
                out.writeChar(blocks[i]);
                i = j;
            }
        }

        synchronized void sectionBiomes(Cell key, char[] biomes) throws IOException {
            if (closed) return;
            out.writeByte(8);
            out.writeInt(key.x);
            out.writeInt(key.y);
            out.writeInt(key.z);
            for (int i = 0; i < 64;) {
                int j = i + 1;
                while (j < 64 && biomes[j] == biomes[i]) j++;
                out.writeByte(j - i);
                out.writeChar(biomes[i]);
                i = j;
            }
        }

        synchronized void sectionLight(Cell key, byte[] sky, byte[] block) throws IOException {
            if (closed) return;
            int mask = (sky != null ? 1 : 0) | (block != null ? 2 : 0);
            if (mask == 0) return;
            out.writeByte(9);
            out.writeInt(key.x);
            out.writeInt(key.y);
            out.writeInt(key.z);
            out.writeByte(mask);
            if (sky != null) out.write(sky, 0, 2048);
            if (block != null) out.write(block, 0, 2048);
        }

        synchronized void blockEntity(long ms, Cell pos, byte[] nbt) throws IOException {
            if (closed) return;
            position(10, ms, pos);
            if (nbt == null) {
                out.writeInt(0);
            } else {
                out.writeInt(nbt.length);
                out.write(nbt);
            }
        }

        synchronized void change(long ms, Cell key, char value) throws IOException {
            if (closed) return;
            position(3, ms, key);
            out.writeChar(value);
        }

        synchronized void frame(long ms, List<Actor> actors) throws IOException {
            if (closed) return;
            out.writeByte(4);
            out.writeLong(ms);
            out.writeInt(actors.size());
            for (Actor p : actors) {
                out.writeUTF(p.uuid == null ? "" : p.uuid);
                out.writeUTF(p.name);
                out.writeDouble(p.x);
                out.writeDouble(p.y);
                out.writeDouble(p.z);
                out.writeFloat(p.yaw);
                out.writeFloat(p.pitch);
                out.writeFloat(p.headYaw);
                out.writeFloat(p.body);
                out.writeByte(p.flags);
                out.writeByte(Math.clamp(p.hurtTime, 0, 127));
                out.writeUTF(p.mainItem == null ? "" : p.mainItem);
                out.writeUTF(p.offItem == null ? "" : p.offItem);
                out.writeUTF(p.helmet == null ? "" : p.helmet);
                out.writeUTF(p.chest == null ? "" : p.chest);
                out.writeUTF(p.legs == null ? "" : p.legs);
                out.writeUTF(p.boots == null ? "" : p.boots);
            }
        }

        synchronized void entityFrame(long ms, List<EntityData> entities) throws IOException {
            if (closed) return;
            out.writeByte(12);
            out.writeLong(ms);
            out.writeInt(entities.size());
            for (EntityData e : entities) {
                out.writeInt(e.id);
                out.writeUTF(e.type);
                out.writeDouble(e.x);
                out.writeDouble(e.y);
                out.writeDouble(e.z);
                out.writeFloat(e.yaw);
                out.writeFloat(e.pitch);
                out.writeFloat(e.headYaw);
                out.writeByte(e.flags);
                out.writeByte(Math.clamp(e.hurtTime, 0, 127));
            }
        }

        synchronized void worldState(long ms, long dayTime, float rainLevel, float thunderLevel) throws IOException {
            if (closed) return;
            out.writeByte(11);
            out.writeLong(ms);
            out.writeLong(dayTime);
            out.writeFloat(rainLevel);
            out.writeFloat(thunderLevel);
        }

        synchronized void skin(String name, Skin skin) throws IOException {
            if (closed) return;
            out.writeByte(5);
            out.writeUTF(name);
            out.writeBoolean(skin.slim);
            for (int color : skin.pixels) out.writeInt(color);
        }

        synchronized void sound(Mixer.Sound s) throws IOException {
            if (closed) return;
            out.writeByte(6);
            out.writeLong(s.ms());
            out.writeUTF(s.path());
            out.writeFloat(s.pitch());
            out.writeFloat(s.left());
            out.writeFloat(s.right());
        }

        synchronized void finish(long ms) throws IOException {
            if (closed) return;
            out.writeByte(0);
            out.writeLong(ms);
            out.flush();
        }

        @Override public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            out.close();
        }
    }

    void frame(long ms, List<Actor> actors) {
        frames.add(new Frame(ms, List.copyOf(actors)));
        for (Actor actor : actors) names.add(actor.name);
        if (ms > duration) duration = ms;
    }

    void section(long ms, Cell key, char[] data) {
        recordBounds(key.x, key.z);
        char[] old = map.putIfAbsent(key, data);
        if (old == null) return;
        for (int i = 0; i < 4096; i++) {
            if (old[i] != data[i]) change(ms, key, i, data[i]);
        }
    }

    private void change(long ms, Cell key, int i, char value) {
        recordBounds(key.x, key.z);
        char[] data = map.computeIfAbsent(key, k -> new char[4096]);
        if (data[i] == value) return;
        changes.add(new Change(ms, key, i, data[i], value));
        data[i] = value;
        cursor++;
    }

    private void putBlockEntity(long ms, Cell pos, byte[] nbt) {
        byte[] before = blockEntities.get(pos);
        if (Arrays.equals(before, nbt)) return;
        if (ms <= 0 || before == null) {
            if (nbt != null) blockEntities.put(pos, nbt);
            else blockEntities.remove(pos);
            return;
        }
        beEvents.add(new BeEvent(ms, pos, before, nbt));
        if (nbt != null) blockEntities.put(pos, nbt);
        else blockEntities.remove(pos);
        beCursor++;
    }

    void seek(long ms) {
        dirtyBlocks.clear();
        dirtyBlockEntities.clear();
        while (cursor > 0 && changes.get(cursor - 1).ms > ms) {
            Change c = changes.get(--cursor);
            map.get(c.section)[c.index] = c.before;
            dirty.add(c.section);
            dirtyBlocks.add(c.blockPos());
        }
        while (cursor < changes.size() && changes.get(cursor).ms <= ms) {
            Change c = changes.get(cursor++);
            map.get(c.section)[c.index] = c.after;
            dirty.add(c.section);
            dirtyBlocks.add(c.blockPos());
        }
        while (beCursor > 0 && beEvents.get(beCursor - 1).ms > ms) {
            BeEvent e = beEvents.get(--beCursor);
            if (e.before != null) blockEntities.put(e.pos, e.before);
            else blockEntities.remove(e.pos);
            dirtyBlockEntities.add(e.pos);
        }
        while (beCursor < beEvents.size() && beEvents.get(beCursor).ms <= ms) {
            BeEvent e = beEvents.get(beCursor++);
            if (e.after != null) blockEntities.put(e.pos, e.after);
            else blockEntities.remove(e.pos);
            dirtyBlockEntities.add(e.pos);
        }
    }

    int blockAt(int bx, int by, int bz) {
        char[] sec = map.get(new Cell(bx >> 4, by >> 4, bz >> 4));
        return sec == null ? 0 : sec[(bx & 15) | ((bz & 15) << 4) | ((by & 15) << 8)];
    }

    WorldState worldState(long ms) {
        if (worldStates.isEmpty()) {
            long defaultTime = switch (time) {
                case 1 -> 6000L;
                case 2 -> 12500L;
                case 3 -> 18000L;
                default -> 6000L;
            };
            float defaultRain = weather == 2 ? 1f : 0f;
            return new WorldState(ms, defaultTime, defaultRain, 0f);
        }
        int lo = 0, hi = worldStates.size();
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (worldStates.get(mid).ms <= ms) lo = mid;
            else hi = mid;
        }
        WorldState a = worldStates.get(lo);
        if (hi == worldStates.size() || ms <= a.ms) return a;
        WorldState b = worldStates.get(hi);
        double t = (double) (ms - a.ms) / (b.ms - a.ms);
        long dt = Math.abs(b.dayTime - a.dayTime) < 12000
                ? Math.round(a.dayTime + (b.dayTime - a.dayTime) * t)
                : a.dayTime;
        return new WorldState(ms, dt,
                (float) (a.rainLevel + (b.rainLevel - a.rainLevel) * t),
                (float) (a.thunderLevel + (b.thunderLevel - a.thunderLevel) * t));
    }

    List<Actor> actors(long ms) {
        if (frames.isEmpty()) return List.of();
        int lo = 0, hi = frames.size();
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (frames.get(mid).ms <= ms) lo = mid;
            else hi = mid;
        }
        Frame a = frames.get(lo);
        if (hi == frames.size() || ms <= a.ms) return a.actors;
        Frame b = frames.get(hi);
        double t = (double) (ms - a.ms) / (b.ms - a.ms);
        List<Actor> result = new ArrayList<>(a.actors.size());
        var lookup = new HashMap<String, Actor>(b.actors.size() * 2);
        for (Actor p : b.actors) lookup.put(p.name, p);
        for (Actor p : a.actors) {
            Actor q = lookup.getOrDefault(p.name, p);
            double dx = q.x - p.x, dy = q.y - p.y, dz = q.z - p.z;
            if (dx * dx + dy * dy + dz * dz > 100) {
                result.add(p);
                continue;
            }
            result.add(new Actor(
                    p.uuid, p.name,
                    p.x + t * dx, p.y + t * dy, p.z + t * dz,
                    angle(p.yaw, q.yaw, t), angle(p.pitch, q.pitch, t),
                    angle(p.headYaw, q.headYaw, t), angle(p.body, q.body, t),
                    p.flags, p.hurtTime,
                    p.mainItem, p.offItem, p.helmet, p.chest, p.legs, p.boots
            ));
        }
        return result;
    }

    List<EntityData> entities(long ms) {
        if (entityFrames.isEmpty()) return List.of();
        int lo = 0, hi = entityFrames.size();
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (entityFrames.get(mid).ms <= ms) lo = mid;
            else hi = mid;
        }
        EntityFrame a = entityFrames.get(lo);
        if (Math.abs(ms - a.ms) > 1500 && lo + 1 >= entityFrames.size()) return List.of();
        if (hi == entityFrames.size() || ms <= a.ms) return a.entities;
        EntityFrame b = entityFrames.get(hi);
        if (b.ms - a.ms > 2000) return a.entities;
        double t = (double) (ms - a.ms) / (b.ms - a.ms);
        var lookup = new HashMap<Integer, EntityData>(b.entities.size() * 2);
        for (EntityData e : b.entities) lookup.put(e.id, e);
        List<EntityData> out = new ArrayList<>(a.entities.size());
        for (EntityData e : a.entities) {
            EntityData q = lookup.get(e.id);
            if (q == null) {
                out.add(e);
                continue;
            }
            double dx = q.x - e.x, dy = q.y - e.y, dz = q.z - e.z;
            if (dx * dx + dy * dy + dz * dz > 100) {
                out.add(e);
                continue;
            }
            out.add(new EntityData(e.id, e.type,
                    e.x + t * dx, e.y + t * dy, e.z + t * dz,
                    angle(e.yaw, q.yaw, t), angle(e.pitch, q.pitch, t),
                    angle(e.headYaw, q.headYaw, t), e.flags, e.hurtTime));
        }
        return out;
    }

    static float angle(float a, float b, double t) {
        return (float) (a + Math.IEEEremainder(b - a, 360) * t);
    }

    private static int check(int value, int min, int max) throws IOException {
        if (value < min || value > max) throw new IOException("Повреждённая сцена");
        return value;
    }

    private static Cell cell(DataInputStream in) throws IOException {
        return new Cell(in.readInt(), in.readInt(), in.readInt());
    }

    private void readFrameV12(DataInputStream in, long ms) throws IOException {
        int count = check(in.readInt(), 1, 65536);
        if (ms < duration) throw new IOException("Нарушена шкала времени");
        var actors = new ArrayList<Actor>(count);
        for (int i = 0; i < count; i++) {
            String name = in.readUTF();
            double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
            float yaw = in.readFloat(), pitch = in.readFloat(), body = legacy ? yaw : in.readFloat();
            if (name.length() > 128 || !Double.isFinite(x + y + z) || !Float.isFinite(yaw + pitch + body))
                throw new IOException("Ошибка трека");
            boolean crouch = !legacy && in.readBoolean();
            // v1/v2 stored eyeY instead of feet Y.
            double feetY = y - (crouch ? 1.27 : 1.62);
            actors.add(new Actor(name, x, feetY, z, yaw, pitch, body, crouch));
        }
        frame(ms, actors);
    }

    private void readFrameV3(DataInputStream in, long ms) throws IOException {
        int count = check(in.readInt(), 1, 65536);
        if (ms < duration) throw new IOException("Нарушена шкала времени");
        var actors = new ArrayList<Actor>(count);
        for (int i = 0; i < count; i++) {
            String uuid = in.readUTF();
            String name = in.readUTF();
            double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
            float yaw = in.readFloat(), pitch = in.readFloat(), headYaw = in.readFloat(), body = in.readFloat();
            int flags = in.readUnsignedByte();
            int hurt = in.readUnsignedByte();
            String mainItem = in.readUTF(), offItem = in.readUTF();
            String helmet = in.readUTF(), chest = in.readUTF(), legs = in.readUTF(), boots = in.readUTF();
            if (name.length() > 128 || uuid.length() > 64
                    || !Double.isFinite(x + y + z) || !Float.isFinite(yaw + pitch + headYaw + body))
                throw new IOException("Ошибка трека");
            if (uuid.isEmpty()) uuid = offlineUuid(name);
            actors.add(new Actor(uuid, name, x, y, z, yaw, pitch, headYaw, body, flags, hurt,
                    mainItem, offItem, helmet, chest, legs, boots));
        }
        frame(ms, actors);
    }

    private void readEntityFrame(DataInputStream in, long ms) throws IOException {
        int count = check(in.readInt(), 0, 4096);
        var list = new ArrayList<EntityData>(count);
        for (int i = 0; i < count; i++) {
            int id = in.readInt();
            String type = in.readUTF();
            double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
            float yaw = in.readFloat(), pitch = in.readFloat(), headYaw = in.readFloat();
            int flags = in.readUnsignedByte();
            int hurt = in.readUnsignedByte();
            if (type.length() > 128 || !Double.isFinite(x + y + z) || !Float.isFinite(yaw + pitch + headYaw))
                throw new IOException("Ошибка сущности");
            list.add(new EntityData(id, type, x, y, z, yaw, pitch, headYaw, flags, hurt));
        }
        entityFrames.add(new EntityFrame(ms, list));
    }

    private long readOld(DataInputStream in) throws IOException {
        legacy = true;
        int end = check(in.readInt(), 0, 1800000);
        time = check(in.readInt(), 0, 3);
        weather = check(in.readInt(), 0, 2);
        fog = in.readBoolean();
        for (int i = 1; i < 64; i++) palette.add("legacy:" + i);
        for (int pass = 0; pass < 2; pass++) {
            int count = check(in.readInt(), 0, 12288);
            for (int i = 0; i < count; i++) {
                long t = pass == 0 ? 0 : in.readInt();
                Cell pos = cell(in);
                char[] values = new char[4096];
                for (int j = 0; j < 4096; j++) values[j] = (char) (in.readUnsignedByte() & 63);
                section(t, pos, values);
            }
        }
        int n = check(in.readInt(), 1, 40000);
        for (int i = 0; i < n; i++) readFrameV12(in, in.readInt());
        return end;
    }

    private long readStream(DataInputStream in, boolean v3, boolean v5) throws IOException {
        time = check(in.readUnsignedByte(), 0, 3);
        weather = check(in.readUnsignedByte(), 0, 2);
        fog = in.readBoolean();
        if (v3) {
            dimension = in.readUTF();
            minY = check(in.readInt(), -2048, 2048);
            height = check(in.readInt(), 16, 4096);
            biomePalette.clear();
        }
        long budget = Math.max(256L * 1024 * 1024, Runtime.getRuntime().maxMemory() * 3 / 4);
        while (true) {
            if (budget < 0) throw new IOException("Недостаточно памяти для просмотра. Выделите игре больше памяти.");
            switch (in.readUnsignedByte()) {
                case 0 -> { return in.readLong(); }
                case 1 -> {
                    String state = in.readUTF();
                    palette.add(state);
                    budget -= 64 + state.length() * 2L;
                }
                case 2 -> {
                    long ms = in.readLong();
                    Cell key = cell(in);
                    char[] data = new char[4096];
                    for (int i = 0; i < 4096;) {
                        int n = check(in.readUnsignedShort(), 1, 4096 - i);
                        char id = (char) check(in.readChar(), 0, palette.size() - 1);
                        Arrays.fill(data, i, i + n, id);
                        i += n;
                    }
                    int before = changes.size();
                    if (!map.containsKey(key)) budget -= 8400;
                    section(ms, key, data);
                    budget -= (changes.size() - before) * 48L;
                }
                case 3 -> {
                    long ms = in.readLong();
                    Cell pos = cell(in);
                    char id = (char) check(in.readChar(), 0, palette.size() - 1);
                    Cell section = pos.section();
                    if (!map.containsKey(section)) budget -= 8400;
                    change(ms, section, pos.index(), id);
                    budget -= 64;
                }
                case 4 -> {
                    long ms = in.readLong();
                    if (v3) readFrameV3(in, ms);
                    else readFrameV12(in, ms);
                    budget -= 64 + frames.getLast().actors.size() * 220L;
                }
                case 5 -> {
                    String name = in.readUTF();
                    boolean slim = in.readBoolean();
                    int[] colors = new int[4096];
                    for (int i = 0; i < 4096; i++) colors[i] = in.readInt();
                    skins.put(name, new Skin(slim, colors));
                    budget -= 16600;
                }
                case 6 -> {
                    long ms = in.readLong();
                    String path = in.readUTF();
                    float pitch = in.readFloat(), l = in.readFloat(), r = in.readFloat();
                    if (path.length() > 512 || !Float.isFinite(pitch + l + r) || pitch <= 0 || pitch > 4)
                        throw new IOException("Ошибка звука");
                    sounds.add(new Mixer.Sound(ms, path, pitch, l, r));
                    budget -= 230 + path.length() * 2L;
                }
                case 7 -> {
                    String biome = in.readUTF();
                    biomePalette.add(biome);
                    budget -= 64 + biome.length() * 2L;
                }
                case 8 -> {
                    Cell key = cell(in);
                    char[] biomes = new char[64];
                    for (int i = 0; i < 64;) {
                        int n = check(in.readUnsignedByte(), 1, 64 - i);
                        char id = (char) check(in.readChar(), 0, Math.max(0, biomePalette.size() - 1));
                        Arrays.fill(biomes, i, i + n, id);
                        i += n;
                    }
                    sectionBiomes.put(key, biomes);
                    budget -= 192;
                }
                case 9 -> {
                    Cell key = cell(in);
                    int mask = in.readUnsignedByte();
                    if ((mask & 1) != 0) {
                        byte[] sky = in.readNBytes(2048);
                        if (sky.length != 2048) throw new EOFException();
                        skyLight.put(key, sky);
                        budget -= 2080;
                    }
                    if ((mask & 2) != 0) {
                        byte[] blk = in.readNBytes(2048);
                        if (blk.length != 2048) throw new EOFException();
                        blockLight.put(key, blk);
                        budget -= 2080;
                    }
                }
                case 10 -> {
                    long ms = in.readLong();
                    Cell pos = cell(in);
                    int len = check(in.readInt(), 0, 1_048_576);
                    byte[] nbt = len == 0 ? null : in.readNBytes(len);
                    if (nbt != null && nbt.length != len) throw new EOFException();
                    putBlockEntity(ms, pos, nbt);
                    budget -= 64 + len;
                }
                case 11 -> {
                    long ms = in.readLong();
                    long dayTime = in.readLong();
                    float rain = in.readFloat(), thunder = in.readFloat();
                    if (!Float.isFinite(rain + thunder)) throw new IOException("Ошибка состояния мира");
                    worldStates.add(new WorldState(ms, dayTime, rain, thunder));
                    budget -= 48;
                }
                case 12 -> {
                    long ms = in.readLong();
                    readEntityFrame(in, ms);
                    budget -= 64 + entityFrames.getLast().entities.size() * 112L;
                }
                case 13 -> {
                    Lens p=new Lens(in.readLong(),in.readDouble(),in.readDouble(),in.readDouble(),
                            in.readFloat(),in.readFloat(),in.readFloat());
                    if (p.ms<0 || !Double.isFinite(p.x+p.y+p.z+p.yaw+p.pitch+p.fov)
                            || Math.abs(p.x)>3.1e7 || Math.abs(p.z)>3.1e7 || Math.abs(p.y)>3.1e7
                            || p.fov<=0 || p.fov>=180) throw new IOException("Некорректная камера");
                    lens.put(p.ms,p);
                    budget-=128;
                }
                case 14 -> {
                    String key=in.readUTF(),base=in.readUTF(),json=in.readUTF();
                    if(!key.startsWith("#") || key.length()>16 || base.length()>512)
                        throw new IOException("Некорректный предмет");
                    stacks.put(key,new StackData(base,json));
                    budget-=256L+json.length()*2L;
                }
                case 15 -> {
                    long ms=in.readLong();
                    String name=in.readUTF(), label=in.readUTF();
                    labels.computeIfAbsent(name,k->new TreeMap<>()).put(ms,label);
                    budget-=200L+2L*(name.length()+label.length());
                }
                case 16 -> {
                    long ms=in.readLong();
                    int slot=check(in.readUnsignedByte(),0,8);
                    float hp=in.readFloat();
                    int food=in.readUnsignedByte(),xp=in.readInt();
                    float progress=in.readFloat();
                    int armor=v5?check(in.readUnsignedByte(),0,30):-1;
                    if(!Float.isFinite(hp+progress))throw new IOException("Некорректный HUD");
                    List<String> slots=new ArrayList<>(9);
                    for(int i=0;i<9;i++){
                        String id=in.readUTF();slots.add(id);budget-=2L*id.length();
                    }
                    hud.put(ms,new Hud(slot,hp,food,xp,progress,armor,slots));
                    budget-=640;
                }
                case 17 -> {
                    long ms=in.readLong();
                    int count=check(in.readUnsignedByte(),0,16);
                    List<String> rows=new ArrayList<>(count);
                    for(int i=0;i<count;i++) {
                        String line=in.readUTF();rows.add(line);budget-=2L*line.length()+80;
                    }
                    sidebar.put(ms,rows);budget-=120;
                }
                case 18 -> {
                    long ms=in.readLong();
                    String json=in.readUTF();
                    messages.computeIfAbsent(ms,k->new ArrayList<>()).add(json);
                    budget-=240+2L*json.length();
                }
                case 19 -> {
                    String ref=in.readUTF();
                    if(!v5 || ref.length()>80 || packRefs.size()>=32)throw new IOException("Invalid resource pack reference");
                    packRefs.add(ref);
                }
                default -> throw new IOException("Неизвестный тип записи");
            }
        }
    }

    /** Reads only summary metadata quickly for the Replay library screen. */
    record Summary(long duration, int players, String dimension) {}

    static Scene read(Path file) throws IOException {
        Scene s = new Scene();
        try (var in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file), 65536)))) {
            int version = in.readInt();
            if (version != MAGIC && version != MAGIC_V4 && version != MAGIC_V3 && version != MAGIC_V2 && version != MAGIC_V1)
                throw new IOException("Неизвестный формат Game.mccam");
            s.oldMix=version!=MAGIC && version!=MAGIC_V4;
            long end = switch (version) {
                case MAGIC, MAGIC_V4, MAGIC_V3 -> s.readStream(in, true, version==MAGIC);
                case MAGIC_V2 -> s.readStream(in, false, false);
                default -> s.readOld(in);
            };
            if (end < s.duration || s.frames.isEmpty() || in.read() != -1)
                throw new IOException("Повреждённая сцена");
            s.duration = end;
            if (s.biomePalette.isEmpty()) s.biomePalette.add("minecraft:plains");
            s.seek(0);
        }
        return s;
    }
}
