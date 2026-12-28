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

    private Path exampleV3() throws IOException {
        Path file = temp.resolve("Game.mccam");
        try (var writer = new Scene.Writer(file, 1, 1, true, "minecraft:overworld", -64, 384)) {
            writer.biomePalette("minecraft:plains");
            writer.biomePalette("minecraft:forest");
            writer.palette("Block{minecraft:grass_block}[snowy=false]");
            writer.palette("Block{minecraft:sand}");
            char[] ground = new char[4096];
            Arrays.fill(ground, 0, 256, (char) 1);
            writer.section(0, new Cell(-1, 0, 0), ground);
            char[] biomes = new char[64];
            Arrays.fill(biomes, (char) 1);
            writer.sectionBiomes(new Cell(-1, 0, 0), biomes);
            byte[] sky = new byte[2048];
            Arrays.fill(sky, (byte) 0xff);
            writer.sectionLight(new Cell(-1, 0, 0), sky, null);
            writer.blockEntity(0, new Cell(-16, 0, 0), new byte[]{1, 2, 3});
            writer.worldState(0, 6000L, 0f, 0f);
            writer.worldState(1000, 7000L, 1f, 0f);
            writer.frame(0, List.of(
                    new Actor(offlineUuid("Recorder"), "Recorder", -4, 1.0, 1, 179, 0, 179, 179,
                            FLAG_ON_GROUND | FLAG_SPRINT, 0, "minecraft:diamond_sword", "", "", "", "", ""),
                    new Actor(offlineUuid("Guest"), "Guest", -4, 1.0, 5, 0, 0, 0, 0,
                            FLAG_ON_GROUND | FLAG_CROUCH, 0, "", "", "", "", "", "")
            ));
            writer.entityFrame(0, List.of(new EntityData(42, "minecraft:cow", -2, 1.0, 3, 90, 0, 90, FLAG_ON_GROUND, 0)));
            writer.change(500, new Cell(-16, 0, 0), (char) 2);
            writer.blockEntity(500, new Cell(-16, 0, 0), new byte[]{4, 5, 6});
            writer.frame(1000, List.of(
                    new Actor(offlineUuid("Recorder"), "Recorder", -6, 1.0, 1, -179, 0, -179, -179,
                            FLAG_ON_GROUND, 2, "minecraft:diamond_sword", "", "", "", "", "")
            ));
            writer.entityFrame(1000, List.of(new EntityData(42, "minecraft:cow", -4, 1.0, 3, 90, 0, 90, FLAG_ON_GROUND, 0)));
            writer.sound(new Mixer.Sound(100, "minecraft:sounds/test.ogg", 1, 1, .5f));
            writer.finish(8_000_000_000L);
        }
        return file;
    }

    private Path exampleV2() throws IOException {
        Path file = temp.resolve("GameV2.mccam");
        try (var out = new DataOutputStream(new java.util.zip.GZIPOutputStream(Files.newOutputStream(file)))) {
            out.writeInt(MAGIC_V2);
            out.writeByte(1); out.writeByte(1); out.writeBoolean(true);
            out.writeByte(1); out.writeUTF("Block{minecraft:grass_block}");
            out.writeByte(4); out.writeLong(0); out.writeInt(1);
            out.writeUTF("OldPlayer");
            out.writeDouble(0); out.writeDouble(2.62); out.writeDouble(0);
            out.writeFloat(0); out.writeFloat(0); out.writeFloat(0); out.writeBoolean(false);
            out.writeByte(0); out.writeLong(1000);
        }
        return file;
    }

    @Test void v3RewindInterpolateLightBiomesEntities() throws Exception {
        Scene s = Scene.read(exampleV3());
        assertEquals(8_000_000_000L, s.duration);
        assertEquals("minecraft:overworld", s.dimension);
        assertEquals(2, s.biomePalette.size());
        assertEquals(1, s.chunkCount());
        assertEquals(1, s.sounds.size());
        assertEquals(1, s.sectionBiomes.size());
        assertEquals(1, s.skyLight.size());

        Cell sec = new Cell(-1, 0, 0);
        s.seek(500);
        assertEquals(2, (int) s.map.get(sec)[0]);
        assertTrue(s.dirtyBlocks.contains(new Cell(-16, 0, 0)));
        assertArrayEquals(new byte[]{4, 5, 6}, s.blockEntities.get(new Cell(-16, 0, 0)));

        s.seek(499);
        assertEquals(1, (int) s.map.get(sec)[0]);
        assertArrayEquals(new byte[]{1, 2, 3}, s.blockEntities.get(new Cell(-16, 0, 0)));

        s.seek(1000);
        assertEquals(2, (int) s.map.get(sec)[0]);
        assertEquals(-5.0, s.actors(500).getFirst().x(), 1e-6);
        assertEquals(180f, s.actors(500).getFirst().yaw(), 1e-3);
        assertEquals("minecraft:diamond_sword", s.actors(500).getFirst().mainItem());
        assertEquals(-3.0, s.entities(500).getFirst().x(), 1e-6);
        assertEquals(6500L, s.worldState(500).dayTime());
        assertEquals(0.5f, s.worldState(500).rainLevel(), 1e-3);
    }

    @Test void v4HudWithNoArmorField() throws Exception {
        Path file=temp.resolve("old-hud.mccam");
        try (var out=new DataOutputStream(new java.util.zip.GZIPOutputStream(Files.newOutputStream(file)))) {
            out.writeInt(MAGIC_V4);
            out.writeByte(0);out.writeByte(0);out.writeBoolean(true);
            out.writeUTF("minecraft:overworld");out.writeInt(-64);out.writeInt(384);
            out.writeByte(4);out.writeLong(0);out.writeInt(1);
            out.writeUTF("");out.writeUTF("Player");
            out.write(new byte[42]);
            for(int i=0;i<6;i++)out.writeUTF("");
            out.writeByte(16);out.writeLong(0);out.writeByte(1);out.writeFloat(20);
            out.writeByte(12);out.writeInt(3);out.writeFloat(.5f);
            for(int i=0;i<9;i++)out.writeUTF("test"+i);
            out.writeByte(0);out.writeLong(1000);
        }
        var scene=Scene.read(file);
        assertFalse(scene.oldMix);
        assertEquals(-1,scene.hud.get(0L).armor());
        assertEquals("test8",scene.hud.get(0L).slots().get(8));
    }

    @Test void v5CameraHudAndStyledEvents() throws Exception {
        Path path=temp.resolve("view.mccam");
        try(var w=new Scene.Writer(path,0,0,true)) {
            w.frame(0,List.of(new Actor("Recorder",1,2,3,179,0)));
            w.lens(new Lens(0,1,2,3,179,0,92));
            w.lens(new Lens(40,2,2,3,-179,4,96));
            w.lens(new Lens(100,120,2,3,-60,10,90));
            w.label(10,"Recorder","VIP");
            w.stack("#0","minecraft:diamond","{}");
            w.hud(12,new Hud(2,17,18,3,.4f,13,Collections.nCopies(9,"#0")));
            w.message(80,"first");w.message(80,"second");
            w.sidebar(80,List.of("score","10"));
            w.finish(125);
        }
        var data=Scene.read(path);
        assertEquals(1.5,data.lensAt(20).x(),.00001);
        assertEquals(180,data.lensAt(20).yaw(),.0001);
        assertEquals(94,data.lensAt(20).fov(),.0001);
        assertEquals(2,data.lensAt(75).x(),.0001);
        assertEquals(120,data.lensAt(100).x(),.0001);
        assertEquals(13,data.hud.floorEntry(50L).getValue().armor());
        assertEquals(17,data.hud.floorEntry(50L).getValue().health(),.1);
        assertEquals("VIP",data.labels.get("Recorder").get(10L));
        assertEquals("minecraft:diamond",data.stacks.get("#0").base());
        assertEquals(List.of("first","second"),data.messages.get(80L));
        assertEquals("10",data.sidebar.get(80L).getLast());
    }

    @Test void v2RemainsReadableAndConvertsEyeY() throws Exception {
        Scene s = Scene.read(exampleV2());
        assertEquals(1000L, s.duration);
        assertEquals(1.0, s.actors(0).getFirst().y(), 1e-3);
        assertEquals("minecraft:plains", s.biomePalette.getFirst());
    }

    @Test void durableEditsPinsSmoothPathAndVisibility() throws Exception {
        Path file = exampleV3();
        byte[] before = Files.readAllBytes(file);
        Scene scene = Scene.read(file);
        Project p = Project.load(file, scene);
        Cell pos = new Cell(-4, 0, 3);
        p.edit(pos, "Block{minecraft:sand}");
        p.undo(false);
        assertFalse(p.modifications.containsKey(pos));
        p.undo(true);
        p.pins.add(new Project.Pin(300, pos, "Старт"));
        p.hidden.add("Guest");
        p.silhouettes.add("Recorder");
        p.speed = 0.5f;
        p.hud = true;
        p.key(new Project.Key(0, 0, 2, 0, 179, 0, 70));
        p.key(new Project.Key(500, 2, 3, 1, -179, 5, 80));
        p.key(new Project.Key(1000, 4, 4, 0, -170, 10, 90));
        p.save(file);

        Project restored = Project.load(file, scene);
        assertEquals("Block{minecraft:sand}", restored.modifications.get(pos));
        assertEquals("Старт", restored.pins.getFirst().label());
        assertEquals(0.5f, restored.speed, 1e-4);
        assertTrue(restored.hud);
        Project.Key mid = restored.sample(250);
        assertTrue(mid.x() > 0.5 && mid.x() < 1.5);
        assertTrue(mid.fov() >= 70 && mid.fov() <= 80);
        assertTrue(restored.hidden.contains("Guest"));
        assertTrue(restored.silhouettes.contains("Recorder"));
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void remapClockFreezeAndRetimedEffects() throws Exception {
        Path file = exampleV2();
        Scene data = Scene.read(file);
        Project p = Project.load(file, data);
        assertEquals(321, p.source(321, 1000));
        assertTrue(p.anchor(250, 500));
        assertTrue(p.anchor(750, 500));
        assertFalse(p.anchor(500, 300));
        p.cursor = 750;
        p.save(file);
        p = Project.load(file, data);
        assertEquals(750, p.cursor);
        assertEquals(250, p.source(125, 1000));
        assertEquals(500, p.source(650, 1000));
        assertEquals(750, p.source(875, 1000));
        data.sounds.clear();
        for (long t : new long[]{250,500,750})
            data.sounds.add(new Mixer.Sound(t,"test",1,1,1));
        assertEquals(List.of(125L,750L,875L),p.timedAudio(data).stream().map(Mixer.Sound::ms).toList());
    }

    @Test void rejectTruncatedFiles() throws Exception {
        Path path = exampleV3();
        byte[] bytes = Files.readAllBytes(path);
        Files.write(path, Arrays.copyOf(bytes, bytes.length - 4));
        assertThrows(IOException.class, () -> Scene.read(path));
    }
}
