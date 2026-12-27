package io.github.angelicleader.mccam;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** The first observation of each section forms a reachable base map. Later changes are reversible. */
final class Scene {
    private static final int MAGIC = 0x4d434301;
    static final int MAX_MS = 30 * 60 * 1000;
    private static final int MAX_SECTIONS = 12288, MAX_FRAMES = 40000, MAX_ACTORS = 200000;
    record Cell(int x, int y, int z) {}
    record Actor(String name, double x, double y, double z, float yaw, float pitch) {}
    record Frame(int ms, List<Actor> actors) {}
    private record Change(int ms, Cell key, byte[] before, byte[] after) {}
    private final Map<Cell, byte[]> base = new HashMap<>();
    private final Map<Cell, byte[]> live = new HashMap<>();
    private final List<Change> changes = new ArrayList<>();
    private final List<Frame> frames = new ArrayList<>();
    final Set<String> names = new LinkedHashSet<>();
    private int actorCount, cursor;
    int duration;
    int time, weather;
    boolean fog;

    boolean full() {
        return base.size() + changes.size() >= MAX_SECTIONS || frames.size() >= MAX_FRAMES
                || actorCount + 128 > MAX_ACTORS;
    }

    void frame(int ms, List<Actor> actors) {
        frames.add(new Frame(ms, List.copyOf(actors)));
        for (Actor actor : actors) names.add(actor.name);
        actorCount += actors.size();
        duration = ms;
    }

    void section(int ms, Cell key, byte[] data) {
        byte[] before = live.get(key);
        if (Arrays.equals(before, data)) return;
        if (before == null) base.put(key, data);
        else changes.add(new Change(ms, key, before, data));
        live.put(key, data);
        cursor = changes.size();
    }

    void seek(int ms) {
        while (cursor > 0 && changes.get(cursor - 1).ms > ms) {
            Change c = changes.get(--cursor);
            live.put(c.key, c.before);
        }
        while (cursor < changes.size() && changes.get(cursor).ms <= ms) {
            Change c = changes.get(cursor++);
            live.put(c.key, c.after);
        }
    }

    byte[] sectionAt(int x, int y, int z) {
        return live.get(new Cell(x, y, z));
    }

    List<Actor> actors(int ms) {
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
        List<Actor> result = new ArrayList<>();
        for (Actor p : a.actors) {
            Actor q = p;
            for (Actor next : b.actors) if (p.name.equals(next.name)) { q = next; break; }
            double dx = q.x - p.x, dy = q.y - p.y, dz = q.z - p.z;
            if (dx * dx + dy * dy + dz * dz > 100) { result.add(p); continue; }
            result.add(new Actor(p.name, p.x + t * dx, p.y + t * dy, p.z + t * dz,
                    (float) (p.yaw + Math.IEEEremainder(q.yaw - p.yaw, 360) * t),
                    (float) (p.pitch + (q.pitch - p.pitch) * t)));
        }
        return result;
    }

    void write(Path file) throws IOException {
        try (var out = new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(file))))) {
            out.writeInt(MAGIC);
            out.writeInt(duration);
            out.writeInt(time);
            out.writeInt(weather);
            out.writeBoolean(fog);
            out.writeInt(base.size());
            for (var entry : base.entrySet()) writeSection(out, entry.getKey(), entry.getValue());
            out.writeInt(changes.size());
            for (Change c : changes) {
                out.writeInt(c.ms);
                writeSection(out, c.key, c.after);
            }
            out.writeInt(frames.size());
            for (Frame f : frames) {
                out.writeInt(f.ms);
                out.writeInt(f.actors.size());
                for (Actor a : f.actors) {
                    out.writeUTF(a.name);
                    out.writeDouble(a.x); out.writeDouble(a.y); out.writeDouble(a.z);
                    out.writeFloat(a.yaw); out.writeFloat(a.pitch);
                }
            }
        }
    }

    private static void writeSection(DataOutputStream out, Cell key, byte[] data) throws IOException {
        out.writeInt(key.x); out.writeInt(key.y); out.writeInt(key.z);
        out.write(data);
    }

    private static int bounded(int v, int min, int max) throws IOException {
        if (v < min || v > max) throw new IOException("Повреждённая сцена");
        return v;
    }

    static Scene read(Path file) throws IOException {
        Scene s = new Scene();
        try (var in = new DataInputStream(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(file))))) {
            if (in.readInt() != MAGIC) throw new IOException("Неизвестный формат Game.mccam");
            int end = bounded(in.readInt(), 0, MAX_MS);
            s.time = bounded(in.readInt(), 0, 3);
            s.weather = bounded(in.readInt(), 0, 2);
            s.fog = in.readBoolean();
            int baseCount = bounded(in.readInt(), 0, MAX_SECTIONS);
            for (int pass = 0; pass <= 1; pass++) {
                int count = pass == 0 ? baseCount : bounded(in.readInt(), 0, MAX_SECTIONS - baseCount);
                int ms = 0;
                for (int i = 0; i < count; i++) {
                    if (pass == 1) ms = bounded(in.readInt(), ms, end);
                    Cell key = new Cell(in.readInt(), in.readInt(), in.readInt());
                    if (s.live.containsKey(key) != (pass == 1)) throw new IOException("Ошибка секции");
                    byte[] data = new byte[4096];
                    in.readFully(data);
                    s.section(ms, key, data);
                }
            }
            int frames = bounded(in.readInt(), 1, MAX_FRAMES);
            for (int i = 0; i < frames; i++) {
                int ms = bounded(in.readInt(), s.duration, end);
                int count = bounded(in.readInt(), 1, Math.min(128, MAX_ACTORS - s.actorCount));
                var actors = new ArrayList<Actor>();
                for (int j = 0; j < count; j++) {
                    Actor a = new Actor(in.readUTF(), in.readDouble(), in.readDouble(), in.readDouble(),
                            in.readFloat(), in.readFloat());
                    if (a.name.length() > 64 || !Double.isFinite(a.x + a.y + a.z)
                            || !Float.isFinite(a.pitch + a.yaw)) throw new IOException("Ошибка трека");
                    actors.add(a);
                }
                s.frame(ms, actors);
            }
            if (in.read() != -1) throw new IOException("Лишние данные в сцене");
            s.duration = end;
            s.seek(0);
        }
        return s;
    }
}
