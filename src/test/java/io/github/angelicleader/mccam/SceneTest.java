package io.github.angelicleader.mccam;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static io.github.angelicleader.mccam.Scene.*;
import static org.junit.jupiter.api.Assertions.*;

class SceneTest {
    @TempDir Path temp;

    private Path example() throws IOException {
        Path file=temp.resolve("Game.mccam");
        try(var writer=new Scene.Writer(file,1,1,true)) {
            writer.palette("grass");writer.palette("sand");
            char[] ground=new char[4096]; Arrays.fill(ground,0,256,(char)1);
            writer.section(0,new Cell(-1,0,0),ground);
            writer.frame(0,List.of(new Actor("Recorder",-4,2.5,1,179,0),new Actor("Guest",-4,2.5,5,0,0)));
            writer.change(500,new Cell(-16,0,0),(char)2);
            writer.frame(1000,List.of(new Actor("Recorder",-6,2.5,1,-179,0)));
            writer.sound(new Mixer.Sound(100,"minecraft:sounds/test.ogg",1,1,.5f));
            writer.finish(8_000_000_000L);
        }
        return file;
    }
    @Test void rewindAndInterpolateAcrossNorth() throws Exception {
        Scene s=Scene.read(example());
        assertEquals(8_000_000_000L,s.duration);
        assertEquals(1,s.sounds.size());
        Cell cell=new Cell(-1,0,0);
        s.seek(500); assertEquals(2,(int)s.map.get(cell)[0]);
        s.seek(499); assertEquals(1,(int)s.map.get(cell)[0]);
        s.seek(1000); assertEquals(2,(int)s.map.get(cell)[0]);
        assertEquals(-5,s.actors(500).getFirst().x());assertEquals(180f,s.actors(500).getFirst().yaw());
        assertEquals(1,s.actors(1000).size());
    }

    @Test void durableEditsPinsCameraAndVisibility() throws Exception {
        Path file=example();byte[] before=Files.readAllBytes(file);
        Scene scene=Scene.read(file);
        Project p=Project.load(file,scene);
        Cell pos=new Cell(-4,0,3);
        p.edit(pos,"sand");p.undo(false);assertFalse(p.modifications.containsKey(pos));p.undo(true);
        p.pins.add(new Project.Pin(300,pos,"Старт"));
        p.hidden.add("Guest");p.silhouettes.add("Recorder");
        p.key(new Project.Key(0,1,2,3,179,1,70));
        p.key(new Project.Key(1000,3,4,5,-179,2,90));
        p.save(file);
        Project restored=Project.load(file,scene);
        assertEquals("sand",restored.modifications.get(pos));
        assertEquals("Старт",restored.pins.getFirst().label());
        assertEquals(180f,restored.sample(500).yaw());assertEquals(80,restored.sample(500).fov());
        assertTrue(restored.hidden.contains("Guest"));assertTrue(restored.silhouettes.contains("Recorder"));
        assertArrayEquals(before,Files.readAllBytes(file));
    }
    @Test void raycastRespectsVisibilityAndGeometry() throws Exception {
        Path file=example();Scene scene=Scene.read(file);Project p=Project.load(file,scene);
        var models=new Models();
        models.items[1]=new Models.Material("grass",new Models.Face[0],0x68b746,0,true,false);
        var view=new Viewport(scene,p,models,160,90);
        view.move(0,0,0,-179,0);p.hidden.add("Recorder");
        view.render(0);int[] withGuest=view.pixels.clone();p.hidden.add("Guest");view.render(0);
        assertFalse(Arrays.equals(withGuest,view.pixels));
        assertEquals(1,view.pick(80,78).id());
    }
    @Test void rejectTruncatedFiles() throws Exception {
        Path path=example();byte[] bytes=Files.readAllBytes(path);
        Files.write(path,Arrays.copyOf(bytes,bytes.length-4));
        assertThrows(IOException.class,()->Scene.read(path));
    }
}
