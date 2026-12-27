package io.github.angelicleader.mccam;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Append-only capture. Playback holds one base map and sparse, reversible block changes. */
final class Scene {
    private static final int MAGIC = 0x4d434302;
    record Cell(int x, int y, int z) {
        Cell section() { return new Cell(x >> 4, y >> 4, z >> 4); }
        int index() { return (x & 15) | ((z & 15) << 4) | ((y & 15) << 8); }
        Cell offset(int dx,int dy,int dz) { return new Cell(x+dx,y+dy,z+dz); }
    }
    record Actor(String name, double x, double y, double z, float yaw, float pitch, float body, boolean crouch) {
        Actor(String name,double x,double y,double z,float yaw,float pitch) {
            this(name,x,y,z,yaw,pitch,yaw,false);
        }
    }
    record Skin(boolean slim, int[] pixels) {}
    record Frame(long ms, List<Actor> actors) {}
    private record Change(long ms, Cell section, int index, char before, char after) {}
    final Map<Cell,char[]> map = new HashMap<>();
    final List<String> palette = new ArrayList<>(List.of("air"));
    final Map<String,Skin> skins = new HashMap<>();
    final List<Mixer.Sound> sounds = new ArrayList<>();
    final Set<String> names = new LinkedHashSet<>();
    private final List<Change> changes = new ArrayList<>();
    private final List<Frame> frames = new ArrayList<>();
    final Set<Cell> dirty = new HashSet<>();
    private int cursor;
    long duration;
    int time, weather;
    boolean fog, legacy;

    static final class Writer implements Closeable {
        private final DataOutputStream out;
        Writer(Path file, int time, int weather, boolean fog) throws IOException {
            out = new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(file)), 65536));
            out.writeInt(MAGIC); out.writeByte(time); out.writeByte(weather); out.writeBoolean(fog);
        }
        void palette(String state) throws IOException { out.writeByte(1); out.writeUTF(state); }
        private void position(int type, long ms, Cell key) throws IOException {
            out.writeByte(type); out.writeLong(ms);
            out.writeInt(key.x); out.writeInt(key.y); out.writeInt(key.z);
        }
        void section(long ms,Cell key,char[] blocks) throws IOException {
            position(2,ms,key);
            for (int i=0; i<4096;) {
                int j = i + 1;
                while (j < 4096 && blocks[j] == blocks[i]) j++;
                out.writeShort(j - i); out.writeChar(blocks[i]); i = j;
            }
        }
        void change(long ms,Cell key,char value) throws IOException {
            position(3,ms,key); out.writeChar(value);
        }
        void frame(long ms,List<Actor> actors) throws IOException {
            out.writeByte(4); out.writeLong(ms); out.writeInt(actors.size());
            for (Actor p : actors) {
                out.writeUTF(p.name);
                out.writeDouble(p.x); out.writeDouble(p.y); out.writeDouble(p.z);
                out.writeFloat(p.yaw); out.writeFloat(p.pitch); out.writeFloat(p.body); out.writeBoolean(p.crouch);
            }
        }
        void skin(String name,Skin skin) throws IOException {
            out.writeByte(5); out.writeUTF(name); out.writeBoolean(skin.slim);
            for (int color : skin.pixels) out.writeInt(color);
        }
        void sound(Mixer.Sound s) throws IOException {
            out.writeByte(6); out.writeLong(s.ms()); out.writeUTF(s.path());
            out.writeFloat(s.pitch()); out.writeFloat(s.left()); out.writeFloat(s.right());
        }
        void finish(long ms) throws IOException { out.writeByte(0); out.writeLong(ms); }
        @Override public void close() throws IOException { out.close(); }
    }

    void frame(long ms, List<Actor> actors) {
        frames.add(new Frame(ms, List.copyOf(actors)));
        for (Actor actor : actors) names.add(actor.name);
        duration = ms;
    }
    void section(long ms, Cell key, char[] data) {
        char[] old = map.putIfAbsent(key,data);
        if (old == null) return;
        for (int i = 0; i < 4096; i++) if (old[i] != data[i]) change(ms,key,i,data[i]);
    }
    private void change(long ms,Cell key,int i,char value) {
        char[] data = map.computeIfAbsent(key, k -> new char[4096]);
        if (data[i] == value) return;
        changes.add(new Change(ms,key,i,data[i],value));
        data[i] = value;
        cursor++;
    }
    void seek(long ms) {
        while (cursor > 0 && changes.get(cursor - 1).ms > ms) {
            Change c = changes.get(--cursor);
            map.get(c.section)[c.index] = c.before; dirty.add(c.section);
        }
        while (cursor < changes.size() && changes.get(cursor).ms <= ms) {
            Change c = changes.get(cursor++);
            map.get(c.section)[c.index] = c.after; dirty.add(c.section);
        }
    }

    List<Actor> actors(long ms) {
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
        var lookup = new HashMap<String,Actor>();
        for (Actor p : b.actors) lookup.put(p.name,p);
        for (Actor p : a.actors) {
            Actor q = lookup.getOrDefault(p.name,p);
            double dx = q.x - p.x, dy = q.y - p.y, dz = q.z - p.z;
            if (dx * dx + dy * dy + dz * dz > 100) { result.add(p); continue; }
            result.add(new Actor(p.name, p.x + t * dx, p.y + t * dy, p.z + t * dz,
                    angle(p.yaw,q.yaw,t), angle(p.pitch,q.pitch,t), angle(p.body,q.body,t), p.crouch));
        }
        return result;
    }
    static float angle(float a,float b,double t) { return (float)(a + Math.IEEEremainder(b - a,360) * t); }
    private static int check(int value, int min, int max) throws IOException {
        if (value < min || value > max) throw new IOException("Повреждённая сцена");
        return value;
    }
    private static Cell cell(DataInputStream in) throws IOException {
        return new Cell(in.readInt(),in.readInt(),in.readInt());
    }
    private void readFrame(DataInputStream in,long ms) throws IOException {
        int count = check(in.readInt(),1,65536);
        if (ms < duration) throw new IOException("Нарушена шкала времени");
        var actors = new ArrayList<Actor>();
        for (int i=0;i<count;i++) {
            String name = in.readUTF();
            double x=in.readDouble(),y=in.readDouble(),z=in.readDouble();
            float yaw=in.readFloat(),pitch=in.readFloat(),body=legacy ? yaw : in.readFloat();
            if (name.length()>128 || !Double.isFinite(x+y+z) || !Float.isFinite(yaw+pitch+body))
                throw new IOException("Ошибка трека");
            actors.add(new Actor(name,x,y,z,yaw,pitch,body,!legacy && in.readBoolean()));
        }
        frame(ms,actors);
    }
    private long readOld(DataInputStream in) throws IOException {
        legacy = true;
        int end=check(in.readInt(),0,1800000);
        time=check(in.readInt(),0,3); weather=check(in.readInt(),0,2); fog=in.readBoolean();
        for (int i=1;i<64;i++) palette.add("legacy:" + i);
        for (int pass=0;pass<2;pass++) {
            int count=check(in.readInt(),0,12288);
            for (int i=0;i<count;i++) {
                long t=pass==0?0:in.readInt();
                Cell pos=cell(in);
                char[] values=new char[4096];
                for(int j=0;j<4096;j++) values[j]=(char)(in.readUnsignedByte() & 63);
                section(t,pos,values);
            }
        }
        int n=check(in.readInt(),1,40000);
        for (int i=0;i<n;i++) readFrame(in,in.readInt());
        return end;
    }
    private long readStream(DataInputStream in) throws IOException {
        time=check(in.readUnsignedByte(),0,3); weather=check(in.readUnsignedByte(),0,2); fog=in.readBoolean();
        long budget = Runtime.getRuntime().maxMemory() / 2;
        while (true) {
            if (budget < 0) throw new IOException("Недостаточно памяти для просмотра. Выделите игре больше памяти.");
            switch (in.readUnsignedByte()) {
                case 0 -> { return in.readLong(); }
                case 1 -> { String state=in.readUTF(); palette.add(state); budget-=64+state.length()*2L; }
                case 2 -> {
                    long ms=in.readLong(); Cell key=cell(in); char[] data=new char[4096];
                    for(int i=0;i<4096;) {
                        int n=check(in.readUnsignedShort(),1,4096-i);
                        char id=(char)check(in.readChar(),0,palette.size()-1);
                        Arrays.fill(data,i,i+n,id); i+=n;
                    }
                    int before=changes.size();
                    if(!map.containsKey(key)) budget-=8400;
                    section(ms,key,data); budget-=(changes.size()-before)*48L;
                }
                case 3 -> {
                    long ms=in.readLong(); Cell pos=cell(in);
                    char id=(char)check(in.readChar(),0,palette.size()-1);
                    Cell section=pos.section();
                    if(!map.containsKey(section)) budget-=8400;
                    change(ms,section,pos.index(),id); budget-=96;
                }
                case 4 -> {
                    readFrame(in,in.readLong()); budget-=64+frames.getLast().actors.size()*180L;
                }
                case 5 -> {
                    String name=in.readUTF(); boolean slim=in.readBoolean();
                    int[] colors=new int[4096];
                    for(int i=0;i<4096;i++) colors[i]=in.readInt();
                    skins.put(name,new Skin(slim,colors)); budget-=16600;
                }
                case 6 -> {
                    long ms=in.readLong(); String path=in.readUTF();
                    float pitch=in.readFloat(),l=in.readFloat(),r=in.readFloat();
                    if(path.length()>512 || !Float.isFinite(pitch+l+r) || pitch<=0 || pitch>4)
                        throw new IOException("Ошибка звука");
                    sounds.add(new Mixer.Sound(ms,path,pitch,l,r)); budget-=230+path.length()*2L;
                }
                default -> throw new IOException("Неизвестный тип записи");
            }
        }
    }
    static Scene read(Path file) throws IOException {
        Scene s=new Scene();
        try(var in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file),65536)))) {
            int version=in.readInt();
            if (version!=MAGIC && version!=0x4d434301) throw new IOException("Неизвестный формат Game.mccam");
            long end=version==MAGIC ? s.readStream(in) : s.readOld(in);
            if(end<s.duration || s.frames.isEmpty() || in.read()!=-1) throw new IOException("Повреждённая сцена");
            s.duration=end; s.seek(0);
        }
        return s;
    }
}
