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

    private Scene example() {
        var scene = new Scene();
        var key = new Cell(-1, 0, 0);
        byte[] room = new byte[4096];
        Arrays.fill(room, 0, 256, (byte) 1);
        scene.section(0, key, room);
        scene.frame(0, List.of(new Actor("Recorder", -4, 2.5, 1, 179, 0),
                new Actor("Guest", -4, 2.5, 5, 0, 0)));
        byte[] modified = room.clone();
        modified[0] = 2;
        scene.section(500, key, modified);
        scene.section(700, key, modified.clone());
        scene.frame(1000, List.of(new Actor("Recorder", -6, 2.5, 1, -179, 0)));
        return scene;
    }

    @Test void rewindAcrossChangesAndInterpolateAcrossNorth() throws Exception {
        Path path = temp.resolve("Game.mccam");
        example().write(path);
        Scene loaded = Scene.read(path);
        assertEquals(1000, loaded.duration);
        assertEquals(Set.of("Recorder", "Guest"), loaded.names);
        loaded.seek(500);
        assertEquals(2, loaded.sectionAt(-1, 0, 0)[0]);
        loaded.seek(499);
        assertEquals(1, loaded.sectionAt(-1, 0, 0)[0]);
        loaded.seek(1000);
        assertEquals(2, loaded.sectionAt(-1, 0, 0)[0]);
        Actor mid = loaded.actors(500).getFirst();
        assertEquals(-5, mid.x());
        assertEquals(180f, mid.yaw());
        assertEquals(1, loaded.actors(1000).size());
    }

    @Test void editorRespectsOcclusionVisibilityAndNonDestructiveEdits() {
        Scene scene = example();
        int[] palette = new int[64];
        palette[1] = 0xff70bc53;
        palette[2] = 0xffddaa33;
        var view = new Viewport(scene, palette);
        view.move(0, 0, 0, -179, 0);
        view.hidden.add("Recorder");
        view.render(0);
        int[] withGuest = view.pixels.clone();
        view.hidden.add("Guest");
        view.render(0);
        assertFalse(Arrays.equals(withGuest, view.pixels));
        int u = Viewport.W / 2, v = Viewport.H - 30, pixel = v * Viewport.W + u;
        int original = view.pixels[pixel];
        assertTrue(view.edit(u, v, 2));
        view.render(0);
        assertNotEquals(original, view.pixels[pixel]);
        view.undo();
        view.render(0);
        assertEquals(original, view.pixels[pixel]);
        assertTrue(view.edit(u, v, 0));
        view.render(0);
        assertNotEquals(original, view.pixels[pixel]);
        assertEquals(1, scene.sectionAt(-1, 0, 0)[0]);
    }

    @Test void rejectTruncatedOrUnrecognizedFiles() throws Exception {
        Path path = temp.resolve("Game.mccam");
        example().write(path);
        var bytes = Files.readAllBytes(path);
        Files.write(path, Arrays.copyOf(bytes, bytes.length - 4));
        assertThrows(IOException.class, () -> Scene.read(path));
        Files.writeString(path, "not a scene");
        assertThrows(IOException.class, () -> Scene.read(path));
    }
}
