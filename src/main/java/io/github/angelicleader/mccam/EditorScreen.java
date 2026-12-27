package io.github.angelicleader.mccam;

import net.minecraft.world.level.material.MapColor;
import java.util.*;
import static com.mojang.blaze3d.platform.InputConstants.*;

final class EditorScreen extends Panel {
    private static final String[] MATERIALS = {"Камень", "Трава", "Песок", "Дерево", "Вода", "Снег"};
    private static final int[] BLOCKS = {11, 1, 2, 13, 12, 8};
    private final Panel parent;
    private final Scene scene;
    private final Viewport view;
    private final List<String> players;
    private final Set<Integer> held = new HashSet<>();
    private boolean playing, dirty = true;
    private int ms, selected, material, left, top, w, h;
    private long clock, rendered;

    EditorScreen(Panel parent, Scene scene) {
        super("MC-CAM · Редактор");
        this.parent = parent;
        this.scene = scene;
        int[] palette = new int[64];
        for (int i = 0; i < 64; i++) palette[i] = MapColor.byId(i).col;
        view = new Viewport(scene, palette);
        players = List.copyOf(scene.names);
    }

    private void control(int x, int y, int w, String label, Runnable run) {
        button(x, y, w, label, () -> {
            run.run();
            dirty = true;
            rebuildWidgets();
        });
    }

    @Override protected void init() {
        int bar = width / 2 - 154;
        int bottom = height - 23;
        control(bar, bottom, 38, "−5 с", () -> seek(ms - 5000));
        control(bar + 40, bottom, 57, playing ? "Пауза" : "Старт", () -> {
            if (ms == scene.duration) seek(0);
            playing = !playing;
        });
        control(bar + 99, bottom, 38, "+5 с", () -> seek(ms + 5000));
        control(bar + 139, bottom, 71, view.follow ? "От лица" : "Полёт", () -> {
            view.follow = !view.follow;
            if (!view.follow) { view.move(-4, 0, 2, 0, 20); }
        });
        control(bar + 212, bottom, 52, "Отмена", view::undo);
        button(bar + 266, bottom, 42, "Esc", this::onClose);
        String who = players.get(selected);
        control(bar, 3, 92, font.plainSubstrByWidth(who, 82) + " >", () -> selected = (selected + 1) % players.size());
        control(bar + 94, 3, 62, view.hidden.contains(who) ? "Показать" : "Скрыть", () -> {
            if (!view.hidden.add(who)) view.hidden.remove(who);
        });
        control(bar + 158, 3, 65, MATERIALS[material], () -> material = (material + 1) % BLOCKS.length);
        control(bar + 225, 3, 40, "Свет", () -> view.time = (view.time + 1) % 4);
        control(bar + 267, 3, 41, "Туман", () -> view.fog = !view.fog);
        h = Math.min(height - 79, (width - 10) * 9 / 16);
        w = h * 16 / 9;
        left = (width - w) / 2;
        top = 26 + (height - 79 - h) / 2;
        clock = System.nanoTime();
    }

    private void seek(int target) {
        ms = Math.clamp(target, 0, scene.duration);
        dirty = true;
    }
    private int down(int code) { return held.contains(code) ? 1 : 0; }

    @Override boolean key(int code, boolean pressed) {
        if (code == KEY_R && pressed) {
            view.weather = view.weather == 2 ? 1 : 2;
            dirty = true;
            return true;
        }
        if (code != KEY_W && code != KEY_S && code != KEY_A && code != KEY_D && code != KEY_SPACE
                && code != KEY_LSHIFT && code != KEY_UP && code != KEY_DOWN && code != KEY_LEFT && code != KEY_RIGHT)
            return false;
        if (pressed) held.add(code);
        else held.remove(code);
        return true;
    }

    @Override boolean click(double x, double y, int b) {
        if (y >= height - 39 && y <= height - 25) {
            seek((int) ((x - 8) * scene.duration / (width - 16)));
            return true;
        }
        if (x >= left && x < left + w && y >= top && y < top + h && (b == 0 || b == 1)) {
            dirty |= view.edit((int) ((x - left) * Viewport.W / w), (int) ((y - top) * Viewport.H / h),
                    b == 0 ? 0 : BLOCKS[material]);
            return true;
        }
        return false;
    }

    @Override void paint() {
        long now = System.nanoTime();
        long delta = Math.min(250, (now - clock) / 1_000_000L);
        clock = now;
        if (playing) {
            ms = Math.min(scene.duration, ms + (int) delta);
            if (ms == scene.duration) { playing = false; dirty = true; rebuildWidgets(); }
        }
        if (!held.isEmpty()) {
            double d = delta * .009;
            boolean wasFollowing = view.follow;
            view.move((down(KEY_W) - down(KEY_S)) * d, (down(KEY_D) - down(KEY_A)) * d,
                    (down(KEY_SPACE) - down(KEY_LSHIFT)) * d, (down(KEY_RIGHT) - down(KEY_LEFT)) * d * 12,
                    (down(KEY_DOWN) - down(KEY_UP)) * d * 12);
            if (view.follow != wasFollowing) rebuildWidgets();
        }
        boolean update = dirty || ((playing || !held.isEmpty()) && now - rendered >= 50_000_000L);
        if (update) {
            view.render(ms);
            dirty = false;
            rendered = now;
        }
        background();
        image(view.pixels, Viewport.W, Viewport.H, left, top, w, h, update);
        fill(left, top, 99, 14, 0xb0101b2c);
        text(stamp(ms) + " / " + stamp(scene.duration), left + 4, top + 3, PAPER);
        center("WASD · Space/Shift · Стрелки · ЛКМ/ПКМ · R осадки", height - 49, MUTED);
        fill(8, height - 34, width - 16, 5, 0xff38495f);
        int p = (int) ((long) (width - 16) * ms / Math.max(1, scene.duration));
        fill(8, height - 34, p, 5, ACCENT);
        fill(6 + p, height - 36, 4, 9, PAPER);
    }

    private static String stamp(int ms) {
        return String.format(Locale.ROOT, "%02d:%02d", ms / 60000, ms / 1000 % 60);
    }

    @Override public void onClose() { Platform.open(minecraft, parent); }
}
