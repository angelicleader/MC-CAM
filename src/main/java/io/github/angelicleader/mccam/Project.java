package io.github.angelicleader.mccam;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static io.github.angelicleader.mccam.Scene.*;

/** Non-destructive sidecar. A failed write never replaces a previously saved edit. */
final class Project {
    record Pin(long ms, Cell pos, String label) {}
    record Key(long ms,double x,double y,double z,float yaw,float pitch,int fov) {}
    record Edit(Cell pos,String state) {}
    static final String AIR="air";
    List<Pin> pins=new ArrayList<>();
    List<Key> keys=new ArrayList<>();
    List<Edit> blocks=new ArrayList<>();
    Set<String> hidden=new HashSet<>(), silhouettes=new HashSet<>();
    boolean names=true, markers=true, fog=true, sound=true, follow=true, path=false;
    int weather,time,fov=72;
    String actor="", brush="Block{minecraft:stone}";
    long in, out;
    Key camera;
    transient Map<Cell,String> modifications=new LinkedHashMap<>();
    transient Deque<Edit> undo=new ArrayDeque<>(), redo=new ArrayDeque<>();
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().create();

    static Project load(Path scene,Scene data) throws IOException {
        Path file=scene.resolveSibling("Project.json");
        Project p=new Project();
        p.time=data.time; p.weather=data.weather; p.fog=data.fog;
        p.actor=data.names.iterator().next(); p.out=data.duration;
        if(Files.isRegularFile(file)) {
            try(var r=Files.newBufferedReader(file)) {
                p=JSON.fromJson(r,Project.class);
                if(p==null) throw new IOException("Пустой проект");
                for(Edit e:p.blocks) p.modifications.put(e.pos,e.state);
                if(!data.names.contains(p.actor)) p.actor=data.names.iterator().next();
                p.fov=Math.clamp(p.fov,35,110);
                p.in=Math.clamp(p.in,0,data.duration); p.out=Math.clamp(p.out,p.in,data.duration);
                p.sort();
            } catch(RuntimeException e) { throw new IOException("Повреждён Project.json",e); }
        }
        return p;
    }
    void save(Path scene) throws IOException {
        Path file=scene.resolveSibling("Project.json");
        blocks.clear();
        modifications.forEach((key,value)->blocks.add(new Edit(key,value)));
        Path temp=Files.createTempFile(scene.getParent(),".project-",".tmp");
        try {
            try(var w=Files.newBufferedWriter(temp)) { JSON.toJson(this,w); }
            try { Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException e) { Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    void edit(Cell pos,String state) {
        undo.push(new Edit(pos,modifications.put(pos,state)));
        redo.clear();
    }
    void undo(boolean forward) {
        var stack=forward?redo:undo;
        if(stack.isEmpty()) return;
        Edit op=stack.pop();
        (forward?undo:redo).push(new Edit(op.pos,modifications.get(op.pos)));
        if(op.state==null) modifications.remove(op.pos);
        else modifications.put(op.pos,op.state);
    }
    void sort() {
        keys.sort(Comparator.comparingLong(Key::ms));
        pins.sort(Comparator.comparingLong(Pin::ms));
    }
    void key(Key k) {
        keys.removeIf(old->old.ms==k.ms);
        keys.add(k); sort();
    }
    Key sample(long ms) {
        if(keys.isEmpty()) return camera;
        Key a=keys.getFirst();
        if(ms<=a.ms) return a;
        for(int i=1;i<keys.size();i++) {
            Key b=keys.get(i);
            if(ms<=b.ms) {
                double t=(double)(ms-a.ms)/(b.ms-a.ms);
                t=t*t*(3-2*t);
                return new Key(ms,a.x+(b.x-a.x)*t,a.y+(b.y-a.y)*t,a.z+(b.z-a.z)*t,
                        Scene.angle(a.yaw,b.yaw,t),Scene.angle(a.pitch,b.pitch,t),(int)Math.round(a.fov+(b.fov-a.fov)*t));
            }
            a=b;
        }
        return a;
    }
}
