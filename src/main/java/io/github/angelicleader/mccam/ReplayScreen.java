package io.github.angelicleader.mccam;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import java.nio.file.Path;
import org.lwjgl.glfw.GLFW;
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
    private int lookButton=-1, cursorMode;
    private double pressX,pressY;

    // GLFW supplies unbounded virtual coordinates while disabled and restores the cursor on release.
    private void beginLook(double x,double y,int button) {
        long window=Platform.window(minecraft);
        pressX=x; pressY=y;
        cursorMode=GLFW.glfwGetInputMode(window,GLFW.GLFW_CURSOR);
        lookButton=button;
        pressed=true;
        dragged=false;
        GLFW.glfwSetInputMode(window,GLFW.GLFW_CURSOR,GLFW.GLFW_CURSOR_DISABLED);
    }

    private void endLook() {
        if(!pressed)return;
        pressed=false;
        lookButton=-1;
        GLFW.glfwSetInputMode(Platform.window(minecraft),GLFW.GLFW_CURSOR,cursorMode);
    }

    @Override public void tick() {
        super.tick();
        if(pressed && GLFW.glfwGetWindowAttrib(Platform.window(minecraft),GLFW.GLFW_FOCUSED)==0) {
            endLook();
            held.clear();
        }
    }
    private int popup = -1; // -1 closed, 0 players, 1 markers, 2 blocks, 3 view
    private int selected, mark, blockPage;
    private int popX, popY, popW, popH;
    private boolean pathPlay, menu, dialog;
    private static final int GOLD=0xffffdd45, BORDER=0xff121212;
    private long offset, span;
    private int scrub, trackW;
    private Key moving;
    private Anchor movingTime;
    private double flySpeed = 0.012;
    private long clock, saveAt, noticeUntil;
    private double fraction;
    private String notice = "", search = "", pinName = "";
    private EditBox field;

    private PreviewAudio audio;
    private volatile SourceMedia.Picture picture;
    private volatile boolean decoding,decodeError;
    private SourceMedia.Picture uploaded;

    private void original(boolean enabled) {
        endLook();
        if(enabled && scene.media==null) {note("В папке записи нет Video.mkv");return;}
        stop();
        p.original=enabled;
        if(!enabled)session.applyAt(session.ms,true);
        popup=-1;
        held.clear();
        markDirty();
        rebuildWidgets();
    }

    private void drawOriginal() {
        fill(0,0,width,height,0xff000000);
        long t=session.ms;
        var frame=picture;
        if(!decoding && !decodeError && (frame==null || frame.ms()!=scene.media.frameTime(t))) {
            decoding=true;
            java.util.concurrent.CompletableFuture.runAsync(()->{
                try {picture=scene.media.picture(t);}
                catch(Exception e){decodeError=true;McCam.LOG.warn("Video frame unavailable",e);}
                finally {decoding=false;}
            });
        }
        if(decodeError){center("Ошибка Video.mkv · V для возврата в 3D",height/2,CORAL);return;}
        if(frame==null){center("Загрузка видео…",height/2,PAPER);return;}
        double scale=Math.min((double)width/frame.width(),(double)height/frame.height());
        int w=(int)(scale*frame.width()),h=(int)(scale*frame.height());
        image(frame.pixels(),frame.width(),frame.height(),(width-w)/2,(height-h)/2,w,h,uploaded!=frame);
        uploaded=frame;
    }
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

    void note(String s) {
        notice = s;
        noticeUntil = System.nanoTime() + 3_000_000_000L;
    }

    private void markDirty() { saveAt = System.nanoTime() + 500_000_000L; }

    private boolean save() {
        saveAt = 0;
        p.cursor = session.output;
        p.camera = session.currentKey(session.ms);
        try { p.save(file); return true; }
        catch (Exception e) {
            McCam.LOG.error("Project save failed", e);
            note("Ошибка сохранения");
            return false;
        }
    }

    private boolean exporting() { return export != null && !export.done; }

    private long end() { return Math.max(1, scene.duration); }
    private int upper(long ms) { return 126 + (int)Math.round(ms * (width-137.0) / end()); }
    private int lower(long ms) { return 99 + (int)Math.clamp(Math.round((ms-offset)*(double)trackW/span),-5000,5000); }
    private long atX(double x) { return offset+Math.round(Math.clamp((x-99)/trackW,0.0,1.0)*span); }
    private void seek(long value) {
        session.applyAt(value, true);
        if (!scrubbing) resetAudio();
    }
    private void seekPath(long value) {
        session.output = Math.clamp(value,0L,scene.duration);
        p.path = !p.keys.isEmpty();
        if (p.path) p.follow=false;
        seek(p.source(session.output,scene.duration));
    }
    private void resetAudio() {
        if (audio != null) { audio.close(); audio = null; }
        if (playing && p.sound && (!scene.sounds.isEmpty() || scene.media!=null && scene.media.hasAudio()) && !exporting()) {
            audio = new PreviewAudio(scene,pathPlay?p.timedAudio(scene):scene.sounds,pathPlay?session.output:session.ms);
        }
    }
    private void togglePlay() { play(false); }
    private void play(boolean path) {
        if (exporting()) return;
        if (playing) {
            playing=false;
            resetAudio();
            if (pathPlay==path) return;
        }
        pathPlay=path;
        if (path) seekPath(session.output<p.in||session.output>=p.out?p.in:session.output);
        else if(session.ms>=scene.duration) seek(0);
        fraction=0;
        playing=true;
        clock=System.nanoTime();
        resetAudio();
    }
    private void stop() { if (playing) play(pathPlay); }

    private void switchMode() {
        p.original=false;
        if (p.follow && !p.path) {session.orbitSelected();p.hud=false;}
        else { p.follow = true; p.path = false; p.hud=true; }
        session.applyAt(session.ms, true);
        markDirty();
        rebuildWidgets();
    }

    private void addKey() {
        long t=session.output;
        if(!p.keys.removeIf(k->k.ms()==t)) p.key(session.currentKey(t));
        if(p.keys.isEmpty()) p.path=false;
        markDirty();
    }
    private void addTime() {
        long t=session.output;
        if(!p.anchors.removeIf(k->k.ms()==t) && !p.anchor(t,session.ms))
            note("Время записи не может идти назад");
        markDirty();
    }
    private void jumpKey(boolean next) {
        if (p.keys.isEmpty()) return;
        Key target = next ? p.keys.getFirst() : p.keys.getLast();
        for (Key k : p.keys) {
            if (next && k.ms() > session.output) { target = k; break; }
            if (!next && k.ms() < session.output) target = k;
        }
        p.follow = false;
        p.path = true;
        session.setCamera(target);
        seekPath(target.ms());
        reveal();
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
        session.applyAt(session.ms,true);
        markDirty();
    }

    private void startExport() {
        if (exporting()) {
            export.cancel();
            return;
        }
        stop();
        if (!save()) return;
        try {
            dialog=false;
            export = new ReplayExporter(minecraft, session, Settings.Option.EXPORT.value);
            McCam.setExporter(export);
            popup = -1;
            rebuildWidgets();
        } catch (Exception e) {
            McCam.LOG.error("Cannot start export", e);
            note("Ошибка экспорта · " + e.getMessage());
        }
    }

    boolean exportFinished() { return export == null; }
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

    @Override String symbol(Button b,String icon) {
        return switch(icon) {
            case "play" -> playing&&!pathPlay?"pause":icon;
            case "path" -> playing&&pathPlay?"pause":icon;
            case "key" -> p.keys.stream().anyMatch(k->k.ms()==session.output)?"delete":icon;
            case "time" -> p.anchors.stream().anyMatch(k->k.ms()==session.output)?"unset":icon;
            default -> icon;
        };
    }

    private void showRender(boolean show) {
        stop();
        held.clear();
        dialog=show;
        popup=-1;
        rebuildWidgets();
    }

    @Override protected void init() {
        endLook();
        clock=System.nanoTime();
        field=null;
        blockRows.clear();
        trackW=width-121;
        if(span==0) span=end();
        if(hideUi || exporting()) return;
        if(dialog) {
            int x=width/2-110,y=height/2-82;
            button(x,y+24,220,Settings.Option.EXPORT.text(),()->{
                Settings.Option.EXPORT.next();
                try {Settings.save();} catch(Exception e) {note("Ошибка записи настроек");}
                rebuildWidgets();
            });
            button(x,y+48,108,p.sound?"Звук включён":"Без звука",()->{p.sound=!p.sound;markDirty();rebuildWidgets();});
            if(p.original)button(x+112,y+48,108,"Исходный HUD",()->{}).active=false;
            else button(x+112,y+48,108,p.hud?"С HUD":"Без HUD",()->{toggleHud();rebuildWidgets();});
            button(x,y+72,108,"От "+stamp(p.in),()->{p.in=Math.min(session.output,Math.max(0,p.out-1));markDirty();rebuildWidgets();});
            button(x+112,y+72,108,"До "+stamp(p.out),()->{if(session.output>p.in)p.out=session.output;markDirty();rebuildWidgets();});
            button(x,y+96,108,"Вся запись",()->{p.in=0;p.out=scene.duration;markDirty();rebuildWidgets();});
            if(p.original)button(x+112,y+96,108,"Видео · V",()->original(false));
            else button(x+112,y+96,108,p.path?"Путь камеры":"Текущий вид",()->{
                if(p.keys.isEmpty()){note("Добавьте ключ камеры");return;}
                p.path=!p.path;session.applyAt(session.ms,true);markDirty();rebuildWidgets();
            });
            button(x,y+136,108,"Начать рендер",this::startExport);
            button(x+112,y+136,108,"Отмена",()->showRender(false));
            return;
        }
        icon(8,8,"Запись","play","Запись · пуск / пауза (P)",this::togglePlay);
        icon(8,38,"Воспроизвести путь","path","Воспроизвести путь камеры",()->play(true));
        icon(30,38,"Экспорт","render","Настройки рендера",()->showRender(true));
        icon(52,38,"Ключ камеры","key","Добавить или убрать ключ камеры (K)",this::addKey);
        icon(74,38,"Ключ времени","time","Привязать время записи (T)",this::addTime);
        button(width-17,38,10,9,"+",()->zoom(true,session.output));
        button(width-17,48,10,9,"-",()->zoom(false,session.output));
        icon(4,height-22,"Инструменты","menu","Инструменты и выход",()->{menu=!menu;popup=-1;rebuildWidgets();});
        if(scene.media!=null)
            hint(tab(button(width-59,height-22,55,18,p.original?"3D · V":"Видео · V",()->original(!p.original)),p.original),
                p.original?"Вернуться к монтажу":"Оригинал с интерфейсом и текстурами");
        if(!menu) return;
        icon(25,height-22,"Камера","camera","Свободная камера / игрок (F)",this::switchMode);
        int size=Math.min(62,(width-109)/5);
        for(int i=0;i<4;i++) {
            int n=i;
            tab(button(46+i*size,height-22,size-2,18,POPUPS[i],()->{p.original=false;popup=popup==n?-1:n;rebuildWidgets();}),popup==i);
        }
        button(46+4*size,height-22,size-2,18,"Выход",this::exit);
        if (popup < 0) return;
        popW=Math.clamp(width/3,140,176);
        popX=width-popW-8;
        popY=68;
        switch(popup) {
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
            p.hud = true;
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
        int rows = Math.clamp((height - popY - 108) / 18, 2, 8);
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
        popPair(6,p.names?"Имена +":"Имена −",p.markers?"Метки +":"Метки −",()->{
            p.names = !p.names;
            session.applyAt(session.ms,true);
        },()->p.markers=!p.markers);
        popH=22+7*18+6;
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
        return !hideUi && y>=height-24 && x<(menu?360:45);
    }
    private boolean insideToolbar(double x,double y) { return !hideUi&&y<=65; }
    private void reveal() {
        if(session.output<offset||session.output>offset+span)
            offset=Math.clamp(session.output-span/3,0L,end()-span);
    }
    private void zoom(boolean in,long time) {
        long next=Math.clamp(in?span/2:span*2,Math.min(end(),500L),end());
        offset=Math.clamp(time-Math.round((time-offset)*(double)next/span),0L,end()-next);
        span=next;
    }
    private void scrubTo(double x) {
        switch(scrub) {
            case 1 -> seek(Math.round(Math.clamp((x-126)/(width-137.0),0.0,1.0)*end()));
            case 2 -> seekPath(atX(x));
            case 3 -> {
                p.speed=SPEEDS[(int)Math.round(Math.clamp((x-34)/82,0.0,1.0)*(SPEEDS.length-1))];
                markDirty();
            }
            case 4 -> offset=Math.clamp(Math.round((x-99)/trackW*end())-span/2,0L,end()-span);
        }
    }

    @Override boolean key(int code, boolean press) {
        if(pressed && press && code==KEY_ESCAPE){endLook();return true;}
        if (exporting()) {
            if (press && code == KEY_ESCAPE) {
                export.cancel();
                return true;
            }
            return true;
        }
        if(dialog) return false;
        if (field != null && field.isFocused()) {
            held.clear();
            return false;
        }
        if (press) {
            switch (code) {
                case KEY_V -> {original(!p.original);return true;}
                case KEY_H -> { hideUi = !hideUi; rebuildWidgets(); return true; }
                case KEY_F1 -> { toggleHud(); return true; }
                case KEY_F -> { switchMode(); return true; }
                case KEY_T -> { addTime(); return true; }
                case KEY_K -> { addKey(); return true; }
                case KEY_M -> { addPin(null); return true; }
                case KEY_P -> { togglePlay(); return true; }
                case KEY_R -> { p.weather = p.weather == 2 ? 1 : 2; session.applyAt(session.ms, true); markDirty(); return true; }
                case KEY_Z, KEY_Y -> { undo(code == KEY_Y); return true; }
                case KEY_LBRACKET -> { jumpKey(false); return true; }
                case KEY_RBRACKET -> { jumpKey(true); return true; }
                case KEY_DELETE -> {
                    if (!p.keys.isEmpty()) {
                        p.keys.removeIf(k -> Math.abs(k.ms() - session.output) < 50);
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
        if(pressed)return true;
        if (exporting()) return true;
        if (field != null && !field.isMouseOver(x, y)) field.setFocused(false);
        if(dialog) return false;
        if(!hideUi && y>=8 && y<=65) {
            if(y<=26 && x>=30 && x<=120) scrub=3;
            else if(y<=26 && x>=124 && x<width-8) scrub=1;
            else if(y>=37 && x>=98 && x<width-19) scrub=y<=56?2:4;
            else return false;
            if(scrub!=3 && scrub!=4)stop();
            scrubbing=true;
            if(scrub==2) {
                if(y<=46) {
                    for(Anchor k:p.anchors) if(Math.abs(x-lower(k.ms()))<=4) {
                        if(b==MOUSE_BUTTON_LEFT) movingTime=k;
                        seekPath(k.ms()); return true;
                    }
                } else for(Key k:p.keys) if(Math.abs(x-lower(k.ms()))<=4) {
                    if(b==MOUSE_BUTTON_LEFT) moving=k;
                    seekPath(k.ms()); return true;
                }
            } else if(scrub==1) {
                for(Pin pin:p.pins) if(Math.abs(x-upper(pin.ms()))<=3) {
                    seek(pin.ms());return true;
                }
            }
            scrubTo(x);return true;
        }
        if (p.original || (!hideUi && y>=height-24 && x>=width-60) || insideDock(x,y) || insidePopup(x,y) || insideToolbar(x,y)) return false;
        beginLook(x,y,b);
        return true;
    }

    @Override boolean drag(double x, double y, int b, double dx, double dy) {
        if (exporting()) return true;
        if (scrubbing) {
            scrubTo(x);
            return true;
        }
        if (!pressed) return false;
        if(b!=lookButton || (dx==0 && dy==0))return true;
        dragged = true;
        session.moveFreecam(0, 0, 0, dx * 0.25, dy * 0.25);
        session.applyAt(session.ms, false);
        markDirty();
        return true;
    }

    @Override boolean release(double x, double y, int b) {
        if (scrubbing) {
            if(moving!=null && moving.ms()!=session.output) {
                if(p.keys.stream().noneMatch(k->k.ms()==session.output)) {
                    p.keys.remove(moving);
                    p.key(new Key(session.output,moving.x(),moving.y(),moving.z(),moving.yaw(),moving.pitch(),moving.fov()));
                } else note("На этом месте уже есть ключ");
            }
            if(movingTime!=null && movingTime.ms()!=session.output) {
                p.anchors.remove(movingTime);
                if(p.anchors.stream().anyMatch(a->a.ms()==session.output)||!p.anchor(session.output,movingTime.source())) {
                    p.anchors.add(movingTime);p.sort();note("Нельзя переместить ключ времени");
                }
            }
            if(movingTime!=null||moving!=null)seekPath(session.output);
            movingTime=null;moving=null;
            scrubbing=false;markDirty();resetAudio();
            return true;
        }
        if (!pressed) return false;
        if(b!=lookButton)return true;
        endLook();
        x=pressX; y=pressY;
        if (dragged || insideDock(x, y) || insidePopup(x, y) || insideToolbar(x, y)) return true;
        if (!hideUi && popup == 1) {
            var hit = session.pickAtScreen(x, y, width, height);
            if (hit == null) note("Нет блока под курсором");
            else { addPin(hit.cell()); rebuildWidgets(); }
            return true;
        }
        if (!hideUi && popup == 2) {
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
        if(dialog) return true;
        if(!hideUi && y>=38 && y<=65 && x>=98) { zoom(delta>0,atX(x));return true; }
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

    private final Map<String,Component> captions=new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Component> e){return size()>256;}
    };
    private Component caption(String json) {
        return captions.computeIfAbsent(json,s->{
            try {
                var ops=session.level.registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
                return net.minecraft.network.chat.ComponentSerialization.CODEC
                        .parse(ops,com.google.gson.JsonParser.parseString(s)).getOrThrow();
            } catch(RuntimeException e){return Component.empty();}
        });
    }

    private void recordedHud() {
        if(p.original)return;
        if(!p.hud)return;
        var board=scene.sidebar.floorEntry(session.ms);
        if(board!=null && !board.getValue().isEmpty()) {
            var rows=board.getValue().stream().map(this::caption).toList();
            int w=rows.stream().mapToInt(row->font.width(row)).max().orElse(0)+6;
            int x=width-w-2,y=Math.max(2,height/2-rows.size()*5);
            for(int i=0;i<rows.size();i++) {
                Component row=rows.get(i);
                fill(x,y,w,10,i==0?0xa0000000:0x66000000);
                styled(row,i==0?x+(w-font.width(row))/2:x+3,y+1);
                y+=10;
            }
        }
        int y=height-56;
        for(var group:scene.messages.subMap(Math.max(0,session.ms-10000),true,session.ms,true).descendingMap().values()) {
            for(int i=group.size()-1;i>=0;i--) {
                Component text=caption(group.get(i));
                var wrapped=font.split(text,Math.min(310,width-10));
                for(int l=wrapped.size()-1;l>=0;l--) {
                    fill(2,y-1,Math.min(314,width-6),10,0x77000000);
                    styled(wrapped.get(l),4,y);
                    if((y-=10)<Math.max(4,height-145))return;
                }
            }
        }
    }

    @Override void paint() {
        long now = System.nanoTime();
        double delta = Math.clamp((now-clock)/1_000_000.0,0.0,150.0);
        clock = now;

        if (export != null && export.done) {
            note(export.message);
            export = null;
            McCam.setExporter(null);
            rebuildWidgets();
        }
        if (exporting()) {recordedHud();return;}

        boolean changed = false;
        if (playing) {
            fraction+=delta*p.speed;
            long step=(long)fraction;
            fraction-=step;
            if(pathPlay) {
                session.output=Math.min(p.out,session.output+step);
                session.ms=p.source(session.output,scene.duration);
                reveal();
            } else session.ms=Math.min(scene.duration,session.ms+step);
            changed=true;
            if(audio!=null) audio.sync(pathPlay?session.output:session.ms);
            if(pathPlay?session.output>=p.out:session.ms>=scene.duration) stop();
        }
        if (!p.original && !held.isEmpty() && (field == null || !field.isFocused())) {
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
        if (changed && !p.original) session.applyAt(session.ms, false);
        if (saveAt > 0 && now > saveAt) save();

        // Projected 3D marker labels over the live world.
        if(p.original)drawOriginal();else recordedHud();
        if (!p.original && p.markers && !hideUi) {
            for (Pin pin : p.pins) {
                if (pin.pos() == null) continue;
                Cell c = pin.pos();
                int[] pt = session.project(c.x() + 0.5, c.y() + 1.2, c.z() + 0.5, width, height);
                if (pt == null || pt[0] < 4 || pt[0] >= width - 4 || pt[1] < 78 || pt[1] >= height - 24) continue;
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

        if(dialog) {
            fill(0,0,width,height,0x99000000);
            box(width/2-118,height/2-88,236,170,0xff48484a,INK);
            center("Рендер видео",height/2-75,PAPER);
            center("MKV  ·  "+stamp(p.out-p.in),height/2+40,MUTED);
        } else tracks();
        if(!dialog && now<noticeUntil)tip(notice,width/2,height-42);
    }

    private void cursor(int x,int y) {
        fill(x,y+1,1,16,GOLD);
        line(x-2,y+1,5,GOLD);
    }

    private void tracks() {
        box(30,8,90,18,0xb0000000,INK);
        int n=0;
        while(n<SPEEDS.length-1 && SPEEDS[n]<p.speed) n++;
        bevel(31+81*n/(SPEEDS.length-1),9,7,16,false,true);
        centered("Скорость "+p.speed+"x",75,13,PAPER);
        box(124,8,width-132,18,0x98000000,INK);
        line(125,9,width-134,0xff707070);
        for(Pin pin:p.pins)diamond(upper(pin.ms()),20,3,GOLD);
        cursor(upper(session.ms),8);

        box(97,38,trackW+5,18,0x98000000,INK);
        line(98,39,trackW+3,0xff777777);
        long step=100;
        for(long scale=100;step*trackW/(double)span<53;scale*=10) {
            step=scale*2;
            if(step*trackW/(double)span<53)step=scale*5;
            if(step*trackW/(double)span<53)step=scale*10;
        }
        long tick=step/5;
        for(long t=(offset+tick-1)/tick*tick;t<=offset+span;t+=tick) {
            int x=lower(t);
            boolean major=t%step==0;
            fill(x,40,1,major?7:3,major?PAPER:MUTED);
            if(major) {
                String label=step<1000?stamp(t):String.format(Locale.ROOT,"%02d:%02d",t/60000,t/1000%60);
                centered(label,Math.clamp(x,98,width-font.width(label)/2-4),29,PAPER);
            }
        }
        for(Anchor k:p.anchors) {
            int x=lower(k.ms());
            if(x<99||x>99+trackW)continue;
            for(int i=-2;i<=2;i++)line(x-Math.abs(i),44+i,1+Math.abs(i)*2,ACCENT);
        }
        for(Key k:p.keys) {
            int x=lower(k.ms());
            if(x<99||x>99+trackW)continue;
            diamond(x,51,4,INK);diamond(x,51,3,k==moving?PAPER:0xff68ff65);
        }
        if(session.output>=offset && session.output<=offset+span) cursor(lower(session.output),38);
        box(97,58,trackW+5,7,0xb5000000,INK);
        int thumb=Math.max(6,(int)Math.round(trackW*span/(double)end()));
        int start=span==end()?0:(int)Math.round(offset*(double)(trackW-thumb)/(end()-span));
        bevel(98+start,59,thumb+2,5,false,true);
        if(mx>=124&&mx<=width-8&&my>=8&&my<=26) {
            String label=stamp(Math.round(Math.clamp((mx-126)/(width-137.0),0.,1.)*end()));
            for(Pin pin:p.pins)if(Math.abs(mx-upper(pin.ms()))<=3)label=pin.label()+" · "+stamp(pin.ms());
            tip(label,mx,27);
        } else if(mx>=98&&mx<=width-19&&my>=38&&my<=56) {
            long t=atX(mx);
            tip(stamp(t)+" → "+stamp(p.source(t,scene.duration)),mx,67);
        }
    }

    static String stamp(long t) {
        return String.format(Locale.ROOT, "%02d:%02d.%d", t / 60000, (t / 1000) % 60, (t / 100) % 10);
    }

    @Override public void removed() {
        endLook();
        if (audio != null) { audio.close(); audio = null; }
        if (export != null && !export.done) {
            export.cancel();
            McCam.setExporter(null);
        }
        save();
        super.removed();
    }

    @Override public void onClose() {
        if(pressed){endLook();return;}
        if(dialog) {showRender(false);return;}
        if(hideUi) {hideUi=false;rebuildWidgets();return;}
        if(popup>=0) {popup=-1;rebuildWidgets();return;}
        if(menu) {menu=false;rebuildWidgets();return;}
        exit();
    }

    private void exit() {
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
