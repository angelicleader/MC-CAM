package io.github.angelicleader.mccam;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import java.nio.file.Path;
import java.util.*;
import static com.mojang.blaze3d.platform.InputConstants.*;
import static io.github.angelicleader.mccam.Project.*;
import io.github.angelicleader.mccam.Project.Key;
import static io.github.angelicleader.mccam.Scene.*;

/** ReplayMod-style transparent overlay controlling a live native Minecraft ReplaySession. */
final class ReplayScreen extends Panel {
    private static final float[] SPEEDS = {0.1f, 0.25f, 0.5f, 1.0f, 2.0f, 4.0f, 8.0f};
    private static final String[] POPUPS = {"Игроки", "Метки", "Блоки", "Вид"};

    private final ReplaySession session;
    private final Scene scene;
    private final Project p;
    private final Path file;
    private final Set<Integer> held = new HashSet<>();
    private final List<Button> blockRows = new ArrayList<>();

    private boolean playing, scrubbing, hideUi, pressed, dragged;
    private int popup = -1; // -1 closed, 0 players, 1 markers, 2 blocks, 3 view
    private int selected, mark, blockPage;
    private int popX, popY, popW, popH;
    private int barX, barY, barW, barH;
    private int trackX, trackY, trackW, trackH;
    private double flySpeed = 0.012;
    private long clock, saveAt, noticeUntil;
    private String notice = "", search = "", pinName = "";
    private EditBox field;
    private Button playBtn, speedBtn, modeBtn, pathBtn, hudBtn;
    private PreviewAudio audio;
    private ReplayExporter export;
    private List<ReplaySession.BlockChoice> filtered = List.of();

    ReplayScreen(ReplaySession session) {
        super("MC-CAM · Повтор");
        this.session = session;
        this.scene = session.scene;
        this.p = session.project;
        this.file = session.sceneFile;
        this.selected = Math.max(0, session.players.indexOf(p.actor));
        if (scene.legacy) note("Старая запись · восстановлены блоки");
    }

    @Override public boolean isPauseScreen() { return false; }

    private void note(String s) {
        notice = s;
        noticeUntil = System.nanoTime() + 3_000_000_000L;
    }

    private void markDirty() { saveAt = System.nanoTime() + 500_000_000L; }

    private boolean save() {
        saveAt = 0;
        p.camera = session.currentKey(session.ms);
        try { p.save(file); return true; }
        catch (Exception e) {
            McCam.LOG.error("Project save failed", e);
            note("Ошибка сохранения");
            return false;
        }
    }

    private boolean exporting() { return export != null && !export.done; }

    private int at(long t) {
        return trackX + (int) Math.round((double) Math.clamp(t, 0, Math.max(1, scene.duration)) / Math.max(1, scene.duration) * trackW);
    }

    private long msFromX(double x) {
        return Math.round(Math.clamp((x - trackX) / Math.max(1, trackW), 0.0, 1.0) * scene.duration);
    }

    private void seek(long value) {
        session.applyAt(value, true);
        if (!scrubbing) resetAudio();
    }

    private void resetAudio() {
        if (audio != null) { audio.close(); audio = null; }
        if (playing && p.sound && !scene.sounds.isEmpty() && !exporting()) {
            audio = new PreviewAudio(scene, session.ms);
        }
    }

    private void togglePlay() {
        if (exporting()) return;
        if (!playing && session.ms >= scene.duration) session.applyAt(0, true);
        playing = !playing;
        clock = System.nanoTime();
        resetAudio();
        if (playBtn != null) playBtn.setMessage(Component.literal(playing ? "⏸" : "▶"));
    }

    private void cycleSpeed() {
        int next = 0;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - p.speed) < 0.02f) { next = (i + 1) % SPEEDS.length; break; }
        }
        p.speed = SPEEDS[next];
        if (speedBtn != null) speedBtn.setMessage(Component.literal(speedText()));
        markDirty();
    }

    private String speedText() {
        return p.speed == (int) p.speed ? ((int) p.speed) + "x" : String.format(Locale.ROOT, "%.2gx", p.speed);
    }

    private String modeText() { return p.path ? "Путь" : p.follow ? "Игрок" : "Камера"; }

    private void switchMode() {
        if (p.follow && !p.path) session.orbitSelected();
        else { p.follow = true; p.path = false; }
        session.applyAt(session.ms, true);
        markDirty();
        rebuildWidgets();
    }

    private void addKey() {
        p.key(session.currentKey(session.ms));
        note("Ключ камеры · " + stamp(session.ms));
        markDirty();
        rebuildWidgets();
    }

    private void togglePath() {
        if (p.keys.isEmpty()) { note("Сначала добавьте ключ (K)"); return; }
        p.path = !p.path;
        if (p.path) p.follow = false;
        session.applyAt(session.ms, true);
        markDirty();
        rebuildWidgets();
    }

    private void jumpKey(boolean next) {
        if (p.keys.isEmpty()) return;
        Key target = next ? p.keys.getFirst() : p.keys.getLast();
        for (Key k : p.keys) {
            if (next && k.ms() > session.ms) { target = k; break; }
            if (!next && k.ms() < session.ms) target = k;
        }
        p.follow = false;
        p.path = true;
        session.setCamera(target);
        seek(target.ms());
    }

    private void addPin(Cell pos) {
        String name = pinName.isBlank() ? "Метка " + (p.pins.size() + 1) : pinName.trim();
        Pin pin = new Pin(session.ms, pos, name);
        p.pins.add(pin);
        p.sort();
        mark = p.pins.indexOf(pin);
        p.markers = true;
        pinName = "";
        note("Метка · " + name);
        markDirty();
    }

    private void pinAtCenter() {
        var hit = session.pickAtScreen(width * 0.5, height * 0.5, width, height);
        if (hit == null) note("Наведите на блок");
        else addPin(hit.cell());
    }

    private void jumpPin(int by) {
        if (p.pins.isEmpty()) return;
        mark = Math.floorMod(mark + by, p.pins.size());
        Pin pin = p.pins.get(mark);
        if (pin.pos() != null) {
            Cell c = pin.pos();
            p.path = false;
            p.follow = false;
            session.setCamera(new Key(pin.ms(), c.x() + 0.5, c.y() + 2.8, c.z() - 4.0, 0f, 25f, p.fov));
        }
        seek(pin.ms());
    }

    private void toggleHud() {
        p.hud = !p.hud;
        Platform.hidden(minecraft, !p.hud);
        markDirty();
        if (hudBtn != null) hudBtn.setMessage(Component.literal(p.hud ? "HUD ✓" : "HUD"));
    }

    private void startExport() {
        if (exporting()) {
            export.cancel();
            return;
        }
        if (playing) togglePlay();
        if (!save()) return;
        try {
            export = new ReplayExporter(minecraft, session, Settings.Option.EXPORT.value);
            McCam.setExporter(export);
            popup = -1;
            rebuildWidgets();
        } catch (Exception e) {
            McCam.LOG.error("Cannot start export", e);
            note("Ошибка экспорта · " + e.getMessage());
        }
    }

    boolean exportFinished() { return !exporting(); }
    void triggerExport() { startExport(); }
    ReplaySession session() { return session; }

    private Button popBtn(int x, int y, int w, String text, Runnable run) {
        return button(x, y, w, 16, text, () -> { run.run(); markDirty(); rebuildWidgets(); });
    }

    private Button popRow(int i, String text, Runnable run) {
        return popBtn(popX + 6, popY + 22 + i * 18, popW - 12, text, run);
    }

    private void popPair(int i, String a, String b, Runnable first, Runnable second) {
        int half = (popW - 15) / 2;
        popBtn(popX + 6, popY + 22 + i * 18, half, a, first);
        popBtn(popX + 9 + half, popY + 22 + i * 18, popW - 15 - half, b, second);
    }

    private EditBox popInput(String value, String hintText) {
        var box = new EditBox(font, popX + 7, popY + 23, popW - 14, 14, Component.literal(hintText));
        box.setMaxLength(48);
        box.setHint(Component.literal(hintText));
        box.setValue(value);
        return addRenderableWidget(box);
    }

    @Override protected void init() {
        clock = System.nanoTime();
        field = null;
        blockRows.clear();

        // Bottom ReplayMod dual timeline dock geometry.
        barX = 6;
        barW = Math.max(200, width - 12);
        barH = 44;
        barY = height - barH - 5;
        trackX = barX + 8;
        trackW = Math.max(100, barW - 16);
        trackY = barY + 21;
        trackH = 18;

        if (hideUi || exporting()) return;

        // Top centered ReplayMod toolbar.
        int toolH = 19;
        int toolY = 6;
        int[] widths = {22, 34, 48, 46, 38, 46, 42, 42, 34, 62, 38};
        int gap = 2;
        int totalW = gap * (widths.length - 1);
        for (int bw : widths) totalW += bw;
        if (totalW > width - 12) {
            float scale = (float) (width - 12) / totalW;
            totalW = gap * (widths.length - 1);
            for (int i = 0; i < widths.length; i++) {
                widths[i] = Math.max(20, (int) (widths[i] * scale));
                totalW += widths[i];
            }
        }
        int cx = (width - totalW) / 2;
        int i = 0;

        playBtn = hint(primary(button(cx, toolY, widths[i], toolH, playing ? "⏸" : "▶", this::togglePlay)), "Старт / Пауза · P");
        cx += widths[i++] + gap;
        speedBtn = hint(button(cx, toolY, widths[i], toolH, speedText(), this::cycleSpeed), "Скорость воспроизведения");
        cx += widths[i++] + gap;
        modeBtn = hint(button(cx, toolY, widths[i], toolH, modeText(), this::switchMode), "Режим камеры · F");
        cx += widths[i++] + gap;
        hint(button(cx, toolY, widths[i], toolH, "+ Ключ", this::addKey), "Добавить ключ камеры · K");
        cx += widths[i++] + gap;
        pathBtn = hint(tab(button(cx, toolY, widths[i], toolH, "Путь", this::togglePath), p.path), "Включить плавный пролёт по ключам");
        pathBtn.active = !p.keys.isEmpty();
        cx += widths[i++] + gap;

        for (int k = 0; k < 4; k++) {
            int tabIdx = k;
            tab(button(cx, toolY, widths[i], toolH, POPUPS[k], () -> {
                popup = popup == tabIdx ? -1 : tabIdx;
                held.clear();
                rebuildWidgets();
            }), popup == k);
            cx += widths[i++] + gap;
        }

        hint(record(button(cx, toolY, widths[i], toolH, "● Экспорт", this::startExport)), "Экспорт видео на GPU в MKV");
        cx += widths[i++] + gap;
        hint(button(cx, toolY, widths[i], toolH, "Выход", this::onClose), "Вернуться в библиотеку");

        // Bottom dock right-side mini controls.
        int by = barY + 3;
        int bx = barX + barW - 6;
        bx -= 22;
        hint(button(bx, by, 22, 15, "H", () -> { hideUi = true; rebuildWidgets(); }), "Скрыть весь интерфейс · H");
        bx -= 38;
        hudBtn = hint(tab(button(bx, by, 36, 15, p.hud ? "HUD ✓" : "HUD", this::toggleHud), p.hud), "Показать/скрыть интерфейс игры · F1");
        bx -= 38;
        hint(button(bx, by, 36, 15, "Сброс", () -> { p.in = 0; p.out = scene.duration; markDirty(); }), "Сбросить диапазон экспорта");
        bx -= 42;
        hint(button(bx, by, 40, 15, "Выход", () -> { if (session.ms > p.in) p.out = session.ms; markDirty(); }), "Конец экспорта [Out]");
        bx -= 36;
        hint(button(bx, by, 34, 15, "Вход", () -> { p.in = Math.min(session.ms, Math.max(0, p.out - 1)); markDirty(); }), "Начало экспорта [In]");
        bx -= 30;
        hint(button(bx, by, 28, 15, "+5с", () -> seek(session.ms + 5000)), "Вперёд на 5 сек.");
        bx -= 30;
        hint(button(bx, by, 28, 15, "−5с", () -> seek(session.ms - 5000)), "Назад на 5 сек.");

        if (popup < 0) return;

        // Floating popup panel (top-right).
        popW = Math.clamp(width / 3, 132, 168);
        popX = width - popW - 8;
        popY = toolY + toolH + 8;
        switch (popup) {
            case 0 -> playersPopup();
            case 1 -> markersPopup();
            case 2 -> blocksPopup();
            case 3 -> viewPopup();
        }
    }

    private void playersPopup() {
        popH = 22 + 7 * 18 + 6;
        if (session.players.isEmpty()) {
            popRow(0, "Нет игроков", () -> {});
            return;
        }
        String who = session.players.get(Math.clamp(selected, 0, session.players.size() - 1));
        popPair(0, "< " + (selected + 1), session.players.size() + " >",
                () -> selected = Math.floorMod(selected - 1, session.players.size()),
                () -> selected = Math.floorMod(selected + 1, session.players.size()));
        primary(popRow(1, "Камера игрока", () -> {
            p.actor = who;
            p.follow = true;
            p.path = false;
            session.applyAt(session.ms, true);
        }));
        popRow(2, p.hidden.contains(who) ? "Показать" : "Скрыть", () -> {
            if (!p.hidden.add(who)) p.hidden.remove(who);
            session.applyAt(session.ms, true);
        });
        popRow(3, p.silhouettes.contains(who) ? "Убрать обводку" : "Обводка (свечение)", () -> {
            if (!p.silhouettes.add(who)) p.silhouettes.remove(who);
            session.applyAt(session.ms, true);
        });
        popRow(4, "Только этот", () -> {
            p.hidden.addAll(session.players);
            p.hidden.remove(who);
            session.applyAt(session.ms, true);
        });
        popRow(5, "Показать всех", () -> {
            p.hidden.clear();
            session.applyAt(session.ms, true);
        });
        popRow(6, p.names ? "Имена · вкл" : "Имена · выкл", () -> {
            p.names = !p.names;
            session.applyAt(session.ms, true);
        });
    }

    private void markersPopup() {
        popH = 22 + 7 * 18 + 6;
        field = popInput(pinName, "Имя метки");
        field.setResponder(s -> pinName = s);
        primary(popRow(1, "+ На шкалу", () -> addPin(null)));
        hint(popRow(2, "+ В центре экрана", this::pinAtCenter), "Или щёлкните ЛКМ по блоку");
        popPair(3, "< Метка", "Метка >", () -> jumpPin(-1), () -> jumpPin(1));
        popRow(4, "К метке", () -> jumpPin(0)).active = !p.pins.isEmpty();
        popRow(5, "Удалить", () -> {
            if (!p.pins.isEmpty()) {
                p.pins.remove(Math.clamp(mark, 0, p.pins.size() - 1));
                mark = 0;
            }
        }).active = !p.pins.isEmpty();
        popRow(6, p.markers ? "Метки · вкл" : "Метки · выкл", () -> p.markers = !p.markers);
    }

    private void blocksPopup() {
        int rows = Math.clamp((barY - popY - 90) / 18, 3, 8);
        popH = 22 + (rows + 3) * 18 + 6;
        field = popInput(search, "Поиск блока / ID");
        field.setResponder(s -> { search = s; blockPage = 0; updateBlockRows(); });
        for (int r = 0; r < rows; r++) {
            int rowIdx = r;
            blockRows.add(popRow(r + 1, "", () -> {
                int idx = blockPage * blockRows.size() + rowIdx;
                if (idx < filtered.size()) p.brush = filtered.get(idx).state();
            }));
        }
        popPair(rows + 1, "<", ">", () -> blockPage--, () -> blockPage++);
        popPair(rows + 2, "Отмена (Z)", "Повтор (Y)", () -> undo(false), () -> undo(true));
        updateBlockRows();
    }

    private void updateBlockRows() {
        if (blockRows.isEmpty()) return;
        String q = search.toLowerCase(Locale.ROOT);
        filtered = session.blockChoices.stream()
                .filter(b -> b.name().toLowerCase(Locale.ROOT).contains(q) || b.id().contains(q))
                .toList();
        int pages = Math.max(1, (filtered.size() + blockRows.size() - 1) / blockRows.size());
        blockPage = Math.floorMod(blockPage, pages);
        for (int i = 0; i < blockRows.size(); i++) {
            int idx = blockPage * blockRows.size() + i;
            Button b = blockRows.get(i);
            b.active = idx < filtered.size();
            b.setMessage(Component.literal(b.active ? filtered.get(idx).name() : "—"));
            if (b.active) hint(b, filtered.get(idx).id());
        }
    }

    private void viewPopup() {
        popH = 22 + 9 * 18 + 6;
        popRow(0, "Время · " + new String[]{"Авто", "День", "Закат", "Ночь"}[p.time], () -> {
            p.time = (p.time + 1) % 4;
            session.applyAt(session.ms, true);
        });
        popRow(1, "Погода · " + new String[]{"Авто", "Ясно", "Дождь"}[p.weather], () -> {
            p.weather = (p.weather + 1) % 3;
            session.applyAt(session.ms, true);
        });
        popRow(2, p.fog ? "Туман · вкл" : "Туман · выкл", () -> {
            p.fog = !p.fog;
            session.applyAt(session.ms, true);
        });
        popRow(3, p.sound ? "Звук · вкл" : "Звук · выкл", () -> {
            p.sound = !p.sound;
            resetAudio();
        });
        popRow(4, p.hud ? "HUD игры · вкл" : "HUD игры · выкл", this::toggleHud);
        popRow(5, p.entities ? "Мобы · вкл" : "Мобы · выкл", () -> {
            p.entities = !p.entities;
            session.applyAt(session.ms, true);
        });
        popRow(6, p.names ? "Имена · вкл" : "Имена · выкл", () -> {
            p.names = !p.names;
            session.applyAt(session.ms, true);
        });
        popRow(7, p.markers ? "Метки · вкл" : "Метки · выкл", () -> p.markers = !p.markers);
        hint(popRow(8, "Экспорт: " + Settings.Option.EXPORT.choices[Settings.Option.EXPORT.value], () -> {
            Settings.Option.EXPORT.next();
            try { Settings.save(); } catch (Exception e) { note("Ошибка сохранения профиля"); }
        }), "Разрешение и FPS при экспорте");
    }

    private void undo(boolean forward) {
        p.undo(forward);
        session.refreshEdits(null);
        markDirty();
    }

    private boolean insidePopup(double x, double y) {
        return popup >= 0 && !hideUi && x >= popX && x <= popX + popW && y >= popY && y <= popY + popH;
    }

    private boolean insideDock(double x, double y) {
        return !hideUi && y >= barY && y <= barY + barH && x >= barX && x <= barX + barW;
    }

    private boolean insideToolbar(double x, double y) {
        return !hideUi && y >= 0 && y <= 28;
    }

    @Override boolean key(int code, boolean press) {
        if (exporting()) {
            if (press && code == KEY_ESCAPE) {
                export.cancel();
                return true;
            }
            return true;
        }
        if (field != null && field.isFocused()) {
            held.clear();
            return false;
        }
        if (press) {
            switch (code) {
                case KEY_H -> { hideUi = !hideUi; rebuildWidgets(); return true; }
                case KEY_F1 -> { toggleHud(); return true; }
                case KEY_F -> { switchMode(); return true; }
                case KEY_K -> { addKey(); return true; }
                case KEY_M -> { addPin(null); return true; }
                case KEY_P -> { togglePlay(); return true; }
                case KEY_R -> { p.weather = p.weather == 2 ? 1 : 2; session.applyAt(session.ms, true); markDirty(); return true; }
                case KEY_Z, KEY_Y -> { undo(code == KEY_Y); return true; }
                case KEY_LBRACKET -> { jumpKey(false); return true; }
                case KEY_RBRACKET -> { jumpKey(true); return true; }
                case KEY_DELETE -> {
                    if (!p.keys.isEmpty()) {
                        p.keys.removeIf(k -> Math.abs(k.ms() - session.ms) < 50);
                        markDirty();
                        rebuildWidgets();
                        return true;
                    }
                }
            }
        }
        if (code != KEY_W && code != KEY_S && code != KEY_D && code != KEY_A && code != KEY_SPACE
                && code != KEY_LSHIFT && code != KEY_LEFT && code != KEY_RIGHT && code != KEY_UP && code != KEY_DOWN) {
            return false;
        }
        if (press) held.add(code);
        else held.remove(code);
        return true;
    }

    private int down(int code) { return held.contains(code) ? 1 : 0; }

    @Override boolean click(double x, double y, int b) {
        if (exporting()) return true;
        if (field != null && !field.isMouseOver(x, y)) field.setFocused(false);
        if (!hideUi && x >= trackX && x <= trackX + trackW && y >= trackY && y <= trackY + trackH) {
            if (b == MOUSE_BUTTON_RIGHT && y < trackY + trackH / 2.0) {
                if (p.keys.removeIf(k -> Math.abs(x - at(k.ms())) <= 4)) {
                    note("Ключ удалён");
                    markDirty();
                    rebuildWidgets();
                    return true;
                }
            }
            if (playing) togglePlay();
            // Snap to clicked keyframe diamond.
            if (y < trackY + trackH / 2.0) {
                for (Key k : p.keys) {
                    if (Math.abs(x - at(k.ms())) <= 4) {
                        p.follow = false;
                        p.path = true;
                        session.setCamera(k);
                        seek(k.ms());
                        return true;
                    }
                }
            } else {
                for (int i = 0; i < p.pins.size(); i++) {
                    if (Math.abs(x - at(p.pins.get(i).ms())) <= 4) {
                        mark = i;
                        seek(p.pins.get(i).ms());
                        return true;
                    }
                }
            }
            scrubbing = true;
            seek(msFromX(x));
            return true;
        }
        if (insideDock(x, y) || insidePopup(x, y) || insideToolbar(x, y)) return false;
        pressed = true;
        dragged = false;
        return true;
    }

    @Override boolean drag(double x, double y, int b, double dx, double dy) {
        if (exporting()) return true;
        if (scrubbing) {
            seek(msFromX(x));
            return true;
        }
        if (!pressed) return false;
        dragged = true;
        session.moveFreecam(0, 0, 0, dx * 0.25, dy * 0.25);
        session.applyAt(session.ms, false);
        markDirty();
        return true;
    }

    @Override boolean release(double x, double y, int b) {
        if (scrubbing) {
            scrubbing = false;
            resetAudio();
            return true;
        }
        if (!pressed) return false;
        pressed = false;
        if (dragged || insideDock(x, y) || insidePopup(x, y) || insideToolbar(x, y)) return true;
        if (popup == 1) {
            var hit = session.pickAtScreen(x, y, width, height);
            if (hit == null) note("Нет блока под курсором");
            else { addPin(hit.cell()); rebuildWidgets(); }
            return true;
        }
        if (popup == 2) {
            var hit = session.pickAtScreen(x, y, width, height);
            if (hit == null) { note("Нет блока под курсором"); return true; }
            if (b == MOUSE_BUTTON_MIDDLE) {
                p.brush = hit.state().toString();
                note("Кисть: " + hit.state().getBlock().getName().getString());
            } else if (b == MOUSE_BUTTON_LEFT) {
                p.edit(hit.cell(), AIR);
                session.refreshEdits(hit.cell());
            } else if (b == MOUSE_BUTTON_RIGHT) {
                p.edit(hit.adjacent(), p.brush);
                session.refreshEdits(hit.adjacent());
            }
            markDirty();
        }
        return true;
    }

    @Override boolean scroll(double x, double y, double delta) {
        if (exporting() || insidePopup(x, y) || insideDock(x, y)) return false;
        if (Platform.ctrlDown(minecraft)) {
            p.fov = Math.clamp(p.fov + (delta > 0 ? -4 : 4), 35, 110);
            session.fov = p.fov;
            note("FOV · " + p.fov + "°");
            markDirty();
        } else {
            flySpeed = Math.clamp(flySpeed * (delta > 0 ? 1.25 : 0.8), 0.002, 0.08);
            note(String.format(Locale.ROOT, "Скорость полёта · %.1fx", flySpeed / 0.012));
        }
        return true;
    }

    private void diamond(int cx, int cy, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int span = r - Math.abs(dy);
            fill(cx - span, cy + dy, span * 2 + 1, 1, color);
        }
    }

    private String popupTitle() {
        return switch (popup) {
            case 0 -> session.players.isEmpty() ? "ИГРОКИ" : session.players.get(Math.clamp(selected, 0, session.players.size() - 1));
            case 1 -> p.pins.isEmpty() ? "МЕТКИ" : p.pins.get(Math.clamp(mark, 0, p.pins.size() - 1)).label();
            case 2 -> "БЛОКИ";
            default -> "ВИД И ЗВУК";
        };
    }

    @Override void controls() {
        if (exporting() || hideUi) return;
        super.controls();
    }

    @Override void paint() {
        long now = System.nanoTime();
        long delta = Math.max(0, Math.min(100, (now - clock) / 1_000_000L));
        clock = now;

        if (export != null && export.done) {
            note(export.message);
            export = null;
            McCam.setExporter(null);
            rebuildWidgets();
        }
        if (exporting()) return;

        boolean changed = false;
        if (playing) {
            long nextMs = Math.min(scene.duration, session.ms + Math.round(delta * p.speed));
            if (nextMs != session.ms) {
                session.ms = nextMs;
                changed = true;
            }
            if (audio != null) audio.sync(session.ms);
            if (session.ms >= scene.duration) togglePlay();
        }
        if (!held.isEmpty() && (field == null || !field.isFocused())) {
            double d = delta * flySpeed;
            session.moveFreecam(
                    (down(KEY_W) - down(KEY_S)) * d,
                    (down(KEY_D) - down(KEY_A)) * d,
                    (down(KEY_SPACE) - down(KEY_LSHIFT)) * d,
                    (down(KEY_RIGHT) - down(KEY_LEFT)) * delta * 0.09,
                    (down(KEY_DOWN) - down(KEY_UP)) * delta * 0.09);
            changed = true;
            markDirty();
        }
        if (changed) {
            session.applyAt(session.ms, false);
            if (modeBtn != null) modeBtn.setMessage(Component.literal(modeText()));
        }
        if (saveAt > 0 && now > saveAt) save();

        // Projected 3D marker labels over the live world.
        if (p.markers && !hideUi) {
            for (Pin pin : p.pins) {
                if (pin.pos() == null) continue;
                Cell c = pin.pos();
                int[] pt = session.project(c.x() + 0.5, c.y() + 1.2, c.z() + 0.5, width, height);
                if (pt == null || pt[0] < 4 || pt[0] >= width - 4 || pt[1] < 30 || pt[1] >= barY - 4) continue;
                int tw = font.width(pin.label());
                box(pt[0] - tw / 2 - 4, pt[1] - 11, tw + 8, 12, 0xb80e1016, GOLD);
                centered(pin.label(), pt[0], pt[1] - 9, GOLD);
            }
        }

        if (hideUi) return;

        // Floating popup card background & header.
        if (popup >= 0) {
            box(popX, popY, popW, popH, PANEL, BORDER);
            text(fit(popupTitle(), popW - 14), popX + 6, popY + 7, ACCENT);
            line(popX + 1, popY + 18, popW - 2, LINE);
        }

        // Bottom ReplayMod dual timeline dock.
        box(barX, barY, barW, barH, GLASS, BORDER);
        String timeStr = stamp(session.ms) + " / " + stamp(scene.duration);
        text(timeStr, barX + 8, barY + 6, PAPER);

        String info = now < noticeUntil ? notice
                : (popup == 2 ? "ЛКМ убрать · ПКМ поставить · СКМ взять"
                : popup == 1 ? "ЛКМ на блоке · M на шкале"
                : "FOV " + session.fov + "° · Ключи " + p.keys.size() + " · Чанки " + scene.chunkCount());
        int infoX = barX + 12 + font.width(timeStr);
        int infoMaxW = Math.max(0, barW - 260 - font.width(timeStr));
        if (infoMaxW > 40) {
            text(fit(info, infoMaxW), infoX, barY + 6, now < noticeUntil ? ACCENT : MUTED);
        }

        // Timeline track background & divider between camera-keyframe lane and marker lane.
        box(trackX, trackY, trackW, trackH, 0xc0090b10, LINE);
        int midY = trackY + trackH / 2;
        line(trackX + 1, midY, trackW - 2, 0x24ffffff);

        // Export range highlight.
        int inX = at(p.in), outX = at(p.out);
        fill(inX, trackY + 1, Math.max(1, outX - inX), trackH - 2, 0x3545c97a);
        fill(inX, trackY + 1, 1, trackH - 2, GREEN);
        fill(outX, trackY + 1, 1, trackH - 2, GREEN);

        // Subtle second ticks.
        long stepMs = scene.duration > 300_000 ? 30_000 : scene.duration > 60_000 ? 10_000 : scene.duration > 15_000 ? 5_000 : 1_000;
        for (long t = stepMs; t < scene.duration; t += stepMs) {
            fill(at(t), trackY + 1, 1, 3, 0x40ffffff);
            fill(at(t), trackY + trackH - 4, 1, 3, 0x40ffffff);
        }

        // Played progress bar.
        int headX = at(session.ms);
        fill(trackX + 1, midY, Math.max(0, headX - trackX - 1), 1, ACCENT);

        // Camera keyframes (top lane cyan diamonds — ReplayMod signature!).
        for (Key k : p.keys) diamond(at(k.ms()), trackY + 5, 3, ACCENT);

        // Markers (bottom lane gold diamonds — ReplayMod signature!).
        for (Pin pin : p.pins) diamond(at(pin.ms()), trackY + 13, 3, GOLD);

        // Crisp white playhead needle.
        fill(headX - 1, trackY - 2, 2, trackH + 4, PAPER);

        // Hover timestamp & marker tooltip above timeline.
        if (mx >= trackX && mx <= trackX + trackW && my >= trackY - 2 && my <= trackY + trackH + 2) {
            long hoverMs = msFromX(mx);
            String label = stamp(hoverMs);
            int color = PAPER;
            if (my < midY) {
                for (Key k : p.keys) {
                    if (Math.abs(mx - at(k.ms())) <= 4) {
                        label = "Ключ · " + stamp(k.ms()) + " (ПКМ удал.)";
                        color = ACCENT;
                        break;
                    }
                }
            } else {
                for (Pin pin : p.pins) {
                    if (Math.abs(mx - at(pin.ms())) <= 4) {
                        label = pin.label() + " · " + stamp(pin.ms());
                        color = GOLD;
                        break;
                    }
                }
            }
            int span = font.width(label) + 10;
            int tx = Math.clamp(mx - span / 2, 4, Math.max(4, width - span - 4));
            box(tx, barY - 17, span, 14, 0xe6090b10, BORDER);
            text(label, tx + 5, barY - 14, color);
        }
    }

    static String stamp(long t) {
        return String.format(Locale.ROOT, "%02d:%02d.%d", t / 60000, (t / 1000) % 60, (t / 100) % 10);
    }

    @Override public void removed() {
        if (audio != null) { audio.close(); audio = null; }
        if (export != null && !export.done) {
            export.cancel();
            McCam.setExporter(null);
        }
        save();
        super.removed();
    }

    @Override public void onClose() {
        if (exporting()) {
            export.cancel();
            note("Отмена экспорта…");
            return;
        }
        if (audio != null) { audio.close(); audio = null; }
        save();
        session.close();
        Screen back = new LibraryScreen(new TitleScreen());
        Platform.open(minecraft, back);
    }
}
