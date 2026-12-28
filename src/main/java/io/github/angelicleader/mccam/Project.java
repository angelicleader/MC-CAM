package io.github.angelicleader.mccam;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static io.github.angelicleader.mccam.Scene.*;

/** Non-destructive sidecar. A failed write never replaces a previously saved edit. */
final class Project {
    long cursor;
    record Anchor(long ms, long source) {}
    List<Anchor> anchors = new ArrayList<>();
    record Pin(long ms, Cell pos, String label) {}
    record Key(long ms, double x, double y, double z, float yaw, float pitch, int fov) {}
    record Edit(Cell pos, String state) {}

    static final String AIR = "air";
    List<Pin> pins = new ArrayList<>();
    List<Key> keys = new ArrayList<>();
    List<Edit> blocks = new ArrayList<>();
    Set<String> hidden = new HashSet<>(), silhouettes = new HashSet<>();
    boolean names = true, markers = true, fog = true, sound = true, follow = false, path = false, hud = false;
    boolean entities = true, original;
    int weather, time, fov = 72;
    float speed = 1.0f;
    String actor = "", brush = "Block{minecraft:stone}";
    long in, out;
    Key camera;
    transient Map<Cell, String> modifications = new LinkedHashMap<>();
    transient Deque<Edit> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();

    static Project load(Path scene, Scene data) throws IOException {
        Path file = scene.resolveSibling("Project.json");
        Project p = new Project();
        p.time = data.time;
        p.weather = data.weather;
        p.fog = data.fog;
        if (!data.lens.isEmpty()) p.fov=Math.clamp(Math.round(data.lensAt(0).fov()),35,110);
        p.actor = data.names.isEmpty() ? "" : data.names.iterator().next();
        p.out = data.duration;
        if (Files.isRegularFile(file)) {
            try (var r = Files.newBufferedReader(file)) {
                p = JSON.fromJson(r, Project.class);
                if (p == null) throw new IOException("Пустой проект");
                if (p.pins == null) p.pins = new ArrayList<>();
                if (p.anchors == null) p.anchors = new ArrayList<>();
                if (p.keys == null) p.keys = new ArrayList<>();
                if (p.blocks == null) p.blocks = new ArrayList<>();
                if (p.hidden == null) p.hidden = new HashSet<>();
                if (p.silhouettes == null) p.silhouettes = new HashSet<>();
                if (p.modifications == null) p.modifications = new LinkedHashMap<>();
                if (p.undo == null) p.undo = new ArrayDeque<>();
                if (p.redo == null) p.redo = new ArrayDeque<>();
                if (p.brush == null || p.brush.isBlank()) p.brush = "Block{minecraft:stone}";
                for (Edit e : p.blocks) if (e != null && e.pos != null && e.state != null) p.modifications.put(e.pos, e.state);
                if (!data.names.isEmpty() && !data.names.contains(p.actor)) p.actor = data.names.iterator().next();
                p.fov = Math.clamp(p.fov, 35, 110);
                p.speed = !Float.isFinite(p.speed) ? 1.0f : Math.clamp(p.speed, 0.1f, 8.0f);
                p.in = Math.clamp(p.in, 0, data.duration);
                p.out = Math.clamp(p.out, p.in, data.duration);
                p.sort();
            } catch (RuntimeException e) {
                throw new IOException("Повреждён Project.json", e);
            }
        }
        if(data.media==null)p.original=false;
        return p;
    }

    void save(Path scene) throws IOException {
        Path file = scene.resolveSibling("Project.json");
        blocks.clear();
        modifications.forEach((key, value) -> blocks.add(new Edit(key, value)));
        Path temp = Files.createTempFile(scene.getParent(), ".project-", ".tmp");
        try {
            try (var w = Files.newBufferedWriter(temp)) { JSON.toJson(this, w); }
            try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    void edit(Cell pos, String state) {
        undo.push(new Edit(pos, modifications.put(pos, state)));
        redo.clear();
    }

    void undo(boolean forward) {
        var stack = forward ? redo : undo;
        if (stack.isEmpty()) return;
        Edit op = stack.pop();
        (forward ? undo : redo).push(new Edit(op.pos, modifications.get(op.pos)));
        if (op.state == null) modifications.remove(op.pos);
        else modifications.put(op.pos, op.state);
    }

    long source(long output,long end) {
        long a=0,b=0;
        for(var point:anchors) {
            if(output==point.ms) return point.source;
            if(output<point.ms) return b+Math.round((double)(output-a)*(point.source-b)/(point.ms-a));
            a=point.ms;b=point.source;
        }
        return end<=a?b:b+Math.round((double)(output-a)*(end-b)/(end-a));
    }
    boolean anchor(long t,long source) {
        for(var k:anchors) if((k.ms<t && k.source>source) || (k.ms>t && k.source<source)) return false;
        anchors.removeIf(k->k.ms==t);
        anchors.add(new Anchor(t,source));sort();return true;
    }
    List<Mixer.Sound> timedAudio(Scene data) {
        if(anchors.stream().allMatch(k->k.ms==k.source))return data.sounds;
        List<Mixer.Sound> events=new ArrayList<>();
        long a=0,b=0;
        int n=0;
        for(int i=0;i<=anchors.size();i++) {
            Anchor to=i<anchors.size()?anchors.get(i):new Anchor(data.duration,data.duration);
            while(n<data.sounds.size() && data.sounds.get(n).ms()<to.source) {
                var s=data.sounds.get(n++);
                if(to.source>b && to.ms>a && s.ms()>=b) {
                    long t=a+Math.round((double)(s.ms()-b)*(to.ms-a)/(to.source-b));
                    events.add(new Mixer.Sound(t,s.path(),s.pitch(),s.left(),s.right()));
                }
            }
            a=to.ms;b=to.source;
        }
        return events;
    }
    void sort() {
        anchors.sort(Comparator.comparingLong(Anchor::ms));
        keys.sort(Comparator.comparingLong(Key::ms));
        pins.sort(Comparator.comparingLong(Pin::ms));
    }

    void key(Key k) {
        keys.removeIf(old -> old.ms == k.ms);
        keys.add(k);
        sort();
    }

    /** ReplayMod-style smooth Catmull-Rom interpolation across keyframes (smoothstep for 2 keys). */
    Key sample(long ms) {
        if (keys.isEmpty()) return camera;
        if (keys.size() == 1 || ms <= keys.getFirst().ms) return keys.getFirst();
        if (ms >= keys.getLast().ms) return keys.getLast();
        int idx = 0;
        for (int i = 0; i < keys.size() - 1; i++) {
            if (ms <= keys.get(i + 1).ms) { idx = i; break; }
        }
        Key p1 = keys.get(idx);
        Key p2 = keys.get(idx + 1);
        double span = Math.max(1, p2.ms - p1.ms);
        double t = Math.clamp((ms - p1.ms) / span, 0.0, 1.0);
        if (keys.size() == 2) {
            double s = t * t * (3 - 2 * t);
            return new Key(ms,
                    p1.x + (p2.x - p1.x) * s,
                    p1.y + (p2.y - p1.y) * s,
                    p1.z + (p2.z - p1.z) * s,
                    Scene.angle(p1.yaw, p2.yaw, s),
                    Scene.angle(p1.pitch, p2.pitch, s),
                    (int) Math.round(p1.fov + (p2.fov - p1.fov) * s));
        }
        Key p0 = keys.get(Math.max(0, idx - 1));
        Key p3 = keys.get(Math.min(keys.size() - 1, idx + 2));
        double y0 = unwrapAngle(p1.yaw, p0.yaw);
        double y1 = p1.yaw;
        double y2 = unwrapAngle(y1, p2.yaw);
        double y3 = unwrapAngle(y2, p3.yaw);
        double x0 = unwrapAngle(p1.pitch, p0.pitch);
        double x1 = p1.pitch;
        double x2 = unwrapAngle(x1, p2.pitch);
        double x3 = unwrapAngle(x2, p3.pitch);
        return new Key(ms,
                catmull(p0.x, p1.x, p2.x, p3.x, t),
                catmull(p0.y, p1.y, p2.y, p3.y, t),
                catmull(p0.z, p1.z, p2.z, p3.z, t),
                (float) catmull(y0, y1, y2, y3, t),
                Math.clamp((float) catmull(x0, x1, x2, x3, t), -89.9f, 89.9f),
                Math.clamp((int) Math.round(catmull(p0.fov, p1.fov, p2.fov, p3.fov, t)), 35, 110));
    }

    private static double unwrapAngle(double ref, double target) {
        return ref + Math.IEEEremainder(target - ref, 360.0);
    }

    private static double catmull(double p0, double p1, double p2, double p3, double t) {
        double t2 = t * t, t3 = t2 * t;
        return 0.5 * ((2.0 * p1)
                + (-p0 + p2) * t
                + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2
                + (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3);
    }
}
