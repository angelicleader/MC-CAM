package io.github.angelicleader.mccam;

import net.minecraft.client.gui.components.*;
import net.minecraft.network.chat.Component;
import java.nio.file.*;
import java.util.*;
import static com.mojang.blaze3d.platform.InputConstants.*;
import static io.github.angelicleader.mccam.Scene.*;
import static io.github.angelicleader.mccam.Project.*;
import io.github.angelicleader.mccam.Project.Key;

final class EditorScreen extends Panel {
    private static final String[] TABS={"Камера","Игроки","Блоки","Метки","Сцена"};
    private final Panel parent;
    private final Path file;
    private final Scene scene;
    private final Project p;
    private final Models models;
    private final Viewport view;
    private final List<String> players;
    private final Set<Integer> held=new HashSet<>();
    private boolean playing,dirty=true,dragged,scrubbing,full;
    private int tab,selected,materialPage,mark,px,pw,left,top,w,h;
    private long ms,clock,rendered,saveAt,noticeUntil;
    private String notice="",search="",pinName="";
    private EditBox field;
    private Button camera,play;
    private PreviewAudio audio;
    private Export export;
    private final List<Button> rows=new ArrayList<>();
    private List<Models.Choice> filtered=List.of();

    EditorScreen(Panel parent,Scene scene,Path file,Project project) {
        super("MC-CAM · Монтаж");
        this.parent=parent;this.scene=scene;this.file=file;p=project;
        models=new Models(scene,p);
        view=new Viewport(scene,p,models,640,360);
        players=List.copyOf(scene.names);
        selected=Math.max(0,players.indexOf(p.actor));
        if(p.camera!=null) ms=Math.clamp(p.camera.ms(),0,scene.duration);
        if(scene.legacy) note("Старая сцена · без текстур");
    }

    private void note(String s) { notice=s;noticeUntil=System.nanoTime()+3_000_000_000L; }
    private void changed() { dirty=true;saveAt=System.nanoTime()+500_000_000L; }
    private boolean save() {
        saveAt=0;p.camera=view.key(ms);
        try { p.save(file);return true; }
        catch(Exception e) { McCam.LOG.error("Project save failed",e);note("Ошибка сохранения");return false; }
    }
    private Button action(int x,int y,int w,String text,Runnable run) {
        return button(x,y,w,17,text,()->{ run.run();changed();rebuildWidgets(); });
    }
    private Button row(int i,String text,Runnable run) { return action(px,42+i*19,pw,text,run); }
    private void pair(int i,String a,String b,Runnable first,Runnable second) {
        int half=(pw-2)/2;
        action(px,42+i*19,half,a,first);action(px+half+2,42+i*19,pw-half-2,b,second);
    }
    private void changeTab(int i) { tab=i; held.clear();rebuildWidgets(); }

    @Override protected void init() {
        clock=System.nanoTime();field=null;rows.clear();
        int panel=full?0:Math.clamp(width/4,108,155);
        px=width-panel+3;pw=panel-7;
        int available=width-panel-8;
        h=Math.min(height-77,available*9/16);w=h*16/9;
        left=(width-panel-w)/2;top=25+(height-77-h)/2;
        int start=width>=415?78:4;
        int unit=(width-start-69)/5;
        for(int i=0;i<5;i++) {
            int k=i;
            tab(button(start+i*unit,4,unit-2,17,TABS[i],()->{full=false;changeTab(k);}),i==tab && !full);
        }
        primary(button(width-67,4,63,17,exporting()?"Отменить":"Экспорт",this::export));
        int bottom=height-21;
        int unit2=Math.max(36,(width-8)/7);
        play=primary(button(4,bottom,unit2-1,17,playing?"Пауза":"Старт",this::toggle));
        button(4+unit2,bottom,unit2-1,17,"− 5 с",()->seek(ms-5000));
        button(4+unit2*2,bottom,unit2-1,17,"+ 5 с",()->seek(ms+5000));
        camera=action(4+unit2*3,bottom,unit2-1,mode(),this::switchMode);
        hint(action(4+unit2*4,bottom,unit2-1,full?"Панель":"Кадр",()->full=!full),"Скрыть / показать боковую панель · H");
        hint(action(4+unit2*5,bottom,unit2-1,unit2>=63?"Сохранить":"Сохр.",()->{ if(save()) note("Проект сохранён"); }),"Сохранить правки в Project.json");
        button(4+unit2*6,bottom,width-8-unit2*6,17,"Назад",this::onClose);
        if(full) return;
        switch(tab) {
            case 0 -> cameraTools();
            case 1 -> playerTools();
            case 2 -> blockTools();
            case 3 -> markerTools();
            case 4 -> sceneTools();
        }
    }

    private void cameraTools() {
        pair(0,"FOV −","FOV +",()->zoom(-5),()->zoom(5));
        hint(primary(row(1,"+ Ключ камеры",this::addKey)),"K · Запомнить позицию, угол и FOV в этой точке");
        pair(2,"< Ключ","Ключ >",()->jumpKey(false),()->jumpKey(true));
        row(3,p.path?"Путь включён":"Включить путь",()->{
            p.path=!p.path;p.follow=false;
        }).active=!p.keys.isEmpty();
        row(4,"Удалить ключ",()->p.keys.removeIf(k->k.ms()==ms)).active=!p.keys.isEmpty();
        pair(5,"Вход","Выход",()->{ p.in=Math.min(ms,Math.max(0,p.out-1)); },
                ()->{ if(ms>p.in) p.out=ms; });
        hint(row(6,"Весь ролик",()->{p.in=0;p.out=scene.duration;}),"Сбросить границы экспорта");
    }
    private void playerTools() {
        String who=players.get(selected);
        pair(0,"< "+(selected+1),players.size()+" >",()->cycle(-1),()->cycle(1));
        primary(row(1,"Камера игрока",()->{p.actor=who;p.follow=true;p.path=false;}));
        row(2,p.hidden.contains(who)?"Показать":"Скрыть",()->toggleSet(p.hidden,who));
        row(3,p.silhouettes.contains(who)?"Обычный вид":"Силуэт",()->toggleSet(p.silhouettes,who));
        row(4,"Только этот",()->{p.hidden.addAll(players);p.hidden.remove(who);});
        row(5,"Показать всех",p.hidden::clear);
        row(6,p.names?"Имена · вкл":"Имена · выкл",()->p.names=!p.names);
    }
    private void cycle(int d) { selected=Math.floorMod(selected+d,players.size()); }
    private static void toggleSet(Set<String> set,String name) { if(!set.add(name)) set.remove(name); }
    private EditBox input(String value,String hint) {
        var box=new EditBox(font,px+1,43,pw-2,15,Component.literal(hint));
        box.setMaxLength(48);box.setHint(Component.literal(hint));box.setValue(value);
        return addRenderableWidget(box);
    }
    private void blockTools() {
        field=input(search,"Поиск / ID");
        field.setResponder(s->{search=s;materialPage=0;updateRows();});
        int count=Math.clamp((height-168)/19,3,12);
        for(int i=0;i<count;i++) {
            int r=i;
            rows.add(row(i+1,"",()->{
                int index=materialPage*rows.size()+r;
                if(index<filtered.size()) {
                    p.brush=filtered.get(index).state();models.resolve(p.brush);
                }
            }));
        }
        pair(count+1,"<",">",()->materialPage--,()->materialPage++);
        pair(count+2,"Отмена","Повтор",()->undo(false),()->undo(true));
        updateRows();
    }
    private void updateRows() {
        String q=search.toLowerCase(Locale.ROOT);
        filtered=models.choices.stream().filter(b->b.name().toLowerCase(Locale.ROOT).contains(q)||b.id().contains(q)).toList();
        materialPage=Math.floorMod(materialPage,Math.max(1,(filtered.size()+rows.size()-1)/rows.size()));
        for(int i=0;i<rows.size();i++) {
            int index=materialPage*rows.size()+i;
            var b=rows.get(i); b.active=index<filtered.size();
            b.setMessage(Component.literal(b.active?filtered.get(index).name():"—"));
            if(b.active) hint(b,filtered.get(index).id());
        }
    }
    private void markerTools() {
        field=input(pinName,"Имя метки");
        field.setResponder(s->pinName=s);
        primary(row(1,"+ На шкалу",()->addPin(null)));
        hint(row(2,"+ В центре",()->pinAt(view.w/2,view.h/2)),"Щёлкните по блоку в кадре, чтобы привязать метку");
        pair(3,"<",">",()->jumpPin(-1),()->jumpPin(1));
        row(4,"К метке",()->jumpPin(0)).active=!p.pins.isEmpty();
        row(5,"Удалить",()->{p.pins.remove(mark);mark=0;}).active=!p.pins.isEmpty();
        row(6,p.markers?"Метки · вкл":"Метки · выкл",()->p.markers=!p.markers);
    }
    private void sceneTools() {
        row(0,"Свет · "+new String[]{"Авто","День","Закат","Ночь"}[p.time],()->p.time=(p.time+1)%4);
        row(1,"Погода · "+new String[]{"Авто","Ясно","Дождь"}[p.weather],()->p.weather=(p.weather+1)%3);
        row(2,p.fog?"Туман · вкл":"Туман · выкл",()->p.fog=!p.fog);
        row(3,p.sound?"Звук · вкл":"Звук · выкл",()->{p.sound=!p.sound;resetAudio();});
        row(4,p.names?"Имена · вкл":"Имена · выкл",()->p.names=!p.names);
        row(5,p.markers?"Метки · вкл":"Метки · выкл",()->p.markers=!p.markers);
        row(6,Settings.Option.EXPORT.choices[Settings.Option.EXPORT.value],()->{
            Settings.Option.EXPORT.next();
            try {Settings.save();} catch(Exception e) {note("Не удалось сохранить профиль");}
        });
    }

    private void zoom(int delta) { p.fov=Math.clamp(p.fov+delta,35,110); changed(); }
    private void addKey() { p.key(view.key(ms));note("Ключ · "+stamp(ms));changed(); }
    private void jumpKey(boolean next) {
        if(p.keys.isEmpty())return;
        Key target=next?p.keys.getFirst():p.keys.getLast();
        for(Key k:p.keys) {
            if(next && k.ms()>ms) {target=k;break;}
            if(!next && k.ms()<ms) target=k;
        }
        p.follow=false;p.path=true;seek(target.ms());view.set(target);
    }
    private void addPin(Cell pos) {
        String name=pinName.isBlank()?"Метка "+(p.pins.size()+1):pinName.trim();
        Pin pin=new Pin(ms,pos,name);
        p.pins.add(pin);p.sort();mark=p.pins.indexOf(pin);p.markers=true;pinName="";changed();
    }
    private void pinAt(int x,int y) {
        var hit=view.pick(x,y);
        if(hit==null) note("Выберите блок"); else addPin(hit.cell());
    }
    private void jumpPin(int by) {
        if(p.pins.isEmpty())return;
        mark=Math.floorMod(mark+by,p.pins.size());
        var pin=p.pins.get(mark);
        seek(pin.ms());
        if(pin.pos()!=null) {
            var a=pin.pos();p.path=false;p.follow=false;
            view.set(new Key(ms,a.x()+.5,a.y()+3,a.z()-4,0,26,p.fov));
        }
    }
    private void undo(boolean forward) { p.undo(forward);view.invalidate();changed(); }
    private void resetAudio() {
        if(audio!=null) audio.close();
        audio=playing && p.sound && !scene.sounds.isEmpty()?new PreviewAudio(scene,ms):null;
    }
    private void toggle() {
        if(!playing && ms>=scene.duration) ms=0;
        playing=!playing;clock=System.nanoTime();resetAudio();
        play.setMessage(Component.literal(playing?"Пауза":"Старт"));
        dirty=true;
    }
    private String mode() { return p.path?"Путь":p.follow?"От лица":"Полёт"; }
    private void switchMode() {
        if(p.follow) view.orbit();
        else {p.follow=true;p.path=false;}
        changed();
    }
    private void seek(long value) {
        ms=Math.clamp(value,0,scene.duration);dirty=true;
        if(!scrubbing) resetAudio();
    }
    private void scrub(double x) { seek(Math.round((x-8)/(width-16)*scene.duration)); }
    private boolean exporting() { return export!=null && !export.done; }
    private void export() {
        if(exporting()) {export.cancel();return;}
        if(playing)toggle();
        if(!save()) return;
        export=new Export(file,models,Settings.Option.EXPORT.value);rebuildWidgets();
    }
    boolean exportFinished() {return !exporting();}

    @Override boolean key(int code,boolean press) {
        if(field!=null && field.isFocused()) {held.clear();return false;}
        if(press) {
            switch(code) {
                case KEY_H -> {full=!full;rebuildWidgets();return true;}
                case KEY_F -> {switchMode();return true;}
                case KEY_K -> {addKey();return true;}
                case KEY_M -> {addPin(null);return true;}
                case KEY_Z,KEY_Y -> {undo(code==KEY_Y);return true;}
                case KEY_R -> {p.weather=p.weather==2?1:2;changed();return true;}
                case KEY_P -> {toggle();return true;}
            }
        }
        if(code!=KEY_W && code!=KEY_S && code!=KEY_D && code!=KEY_A && code!=KEY_SPACE &&
                code!=KEY_LSHIFT && code!=KEY_LEFT && code!=KEY_RIGHT && code!=KEY_UP && code!=KEY_DOWN) return false;
        if(press) held.add(code);else held.remove(code);
        return true;
    }
    private int down(int code) { return held.contains(code)?1:0; }
    private boolean inside(double x,double y) { return x>=left && x<left+w && y>=top && y<top+h; }
    private boolean pressed;
    @Override boolean click(double x,double y,int b) {
        if(field!=null && !field.isMouseOver(x,y)) field.setFocused(false);
        if(y>=height-39 && y<height-23) {
            scrubbing=true;
            if(playing) toggle();
            for(int i=0;i<p.pins.size();i++) if(Math.abs(x-at(p.pins.get(i).ms()))<=3) {
                mark=i;seek(p.pins.get(i).ms());return true;
            }
            scrub(x);return true;
        }
        if(!inside(x,y))return false;
        pressed=true;dragged=false;return true;
    }
    @Override boolean drag(double x,double y,int b,double dx,double dy) {
        if(scrubbing){scrub(x);return true;}
        if(!pressed)return false;
        dragged=true;view.move(0,0,0,dx*.38,dy*.38);changed();return true;
    }
    @Override boolean release(double x,double y,int b) {
        if(scrubbing){scrubbing=false;resetAudio();return true;}
        if(!pressed) return false;
        pressed=false;
        if(dragged || !inside(x,y)) return true;
        int u=(int)((x-left)*view.w/w),v=(int)((y-top)*view.h/h);
        if(!full && tab==3) {pinAt(u,v);rebuildWidgets();return true;}
        if(!full && tab==2) {
            var hit=view.pick(u,v);
            if(hit==null) {note("Нет блока под курсором");return true;}
            if(b==MOUSE_BUTTON_MIDDLE && hit.id()<scene.palette.size()) p.brush=scene.palette.get(hit.id());
            else if(b==MOUSE_BUTTON_LEFT) p.edit(hit.cell(),AIR);
            else if(b==MOUSE_BUTTON_RIGHT) p.edit(hit.adjacent(),p.brush);
            view.invalidate();changed();
        }
        return true;
    }
    @Override boolean scroll(double x,double y,double delta) {
        if(!inside(x,y))return false;
        zoom(delta>0?-4:4);return true;
    }
    private int at(long t) { return 8+(int)((double)t/Math.max(1,scene.duration)*(width-16)); }
    private String title() {
        return switch(tab) {
            case 0 -> view.fov+"°  /  Ключи  "+p.keys.size();
            case 1 -> players.get(selected);
            case 2 -> models.items[models.resolve(p.brush)]==null?"Блоки":models.items[models.resolve(p.brush)].name();
            case 3 -> p.pins.isEmpty()?"Метки":p.pins.get(mark).label();
            default -> "ВИД И ЗВУК";
        };
    }
    @Override void paint() {
        long now=System.nanoTime(),delta=Math.max(0,Math.min(250,(now-clock)/1_000_000L));
        clock=now;
        if(export!=null && export.done) {note(export.message);export=null;rebuildWidgets();}
        if(playing) {
            ms=Math.min(scene.duration,ms+delta);
            if(audio!=null) audio.sync(ms);
            if(ms==scene.duration) toggle();
        }
        if(!held.isEmpty() && (field==null || !field.isFocused())) {
            double d=delta*.009;
            view.move((down(KEY_W)-down(KEY_S))*d,(down(KEY_D)-down(KEY_A))*d,
                    (down(KEY_SPACE)-down(KEY_LSHIFT))*d,(down(KEY_RIGHT)-down(KEY_LEFT))*d*12,
                    (down(KEY_DOWN)-down(KEY_UP))*d*12);
            saveAt=now+500_000_000L;
        }
        boolean update=dirty || ((playing || !held.isEmpty()) && now-rendered>=33_000_000L);
        if(update) {
            view.render(ms);dirty=false;rendered=now;
            camera.setMessage(Component.literal(mode()));
        }
        if(saveAt>0 && now>saveAt)save();
        fill(0,0,width,height,INK);
        if(width>=415)brand(6,6);
        line(0,23,width,LINE);
        image(view.pixels,view.w,view.h,left,top,w,h,update);
        if(p.names) for(var a:view.actors) {
            if(!p.hidden.contains(a.name()) && !(p.follow && !p.path && a.name().equals(p.actor)))
                tag(view.project(a.x(),a.y()+.46,a.z()),a.name(),PAPER);
        }
        if(p.markers) for(Pin pin:p.pins) if(pin.pos()!=null) {
            Cell c=pin.pos();tag(view.project(c.x()+.5,c.y()+1.1,c.z()+.5),pin.label(),ACCENT);
        }
        if(!full) {
            fill(px-3,24,pw+7,height-75,PANEL);
            text(fit(title(),pw),px+2,29,ACCENT);
        }
        String info=switch(tab) {
            case 1 -> "Выбор игрока · "+players.size()+" в записи";
            case 2 -> "ЛКМ убрать / ПКМ поставить / СКМ взять";
            case 3 -> "ЛКМ на блоке · M на шкале";
            case 4 -> "Изменения сохраняются автоматически";
            default -> "WASD · Space/Shift · Мышь · F · K";
        };
        if(now<noticeUntil) info=notice;
        if(exporting()) info=export.message;
        text(fit(info,width-124),5,height-48,exporting()||now<noticeUntil?ACCENT:MUTED);
        String time=stamp(ms)+" / "+stamp(scene.duration);
        text(time,width-6-font.width(time),height-48,PAPER);
        fill(8,height-33,width-16,4,LINE);
        fill(at(p.in),height-34,Math.max(1,at(p.out)-at(p.in)),6,0xff326e68);
        fill(8,height-32,at(ms)-8,2,ACCENT);
        for(Key k:p.keys) fill(at(k.ms())-1,height-37,3,4,0xffb49bff);
        for(Pin pin:p.pins) fill(at(pin.ms())-1,height-36,3,9,0xffffb54d);
        fill(at(ms)-1,height-38,3,13,PAPER);
        if(my>=height-39 && my<=height-24 && mx>=8 && mx<=width-8) {
            String label=stamp((long)((mx-8.)/(width-16)*scene.duration));
            for(Pin pin:p.pins) if(Math.abs(mx-at(pin.ms()))<=3) {
                label=pin.label()+"  /  "+stamp(pin.ms()); break;
            }
            int span=font.width(label)+12, x=Math.clamp(mx-span/2,1,Math.max(1,width-span-1));
            fill(x,height-57,span,17,0xff081317);
            text(label,x+6,height-52,ACCENT);
        }
    }
    private void tag(Viewport.Point point,String name,int color) {
        if(point==null || point.x()<0 || point.x()>=view.w || point.y()<0 || point.y()>=view.h)return;
        int x=left+point.x()*w/view.w,y=top+point.y()*h/view.h;
        int size=font.width(name);
        if(x-size/2<left+3 || x+size/2>left+w-3 || y<top+12)return;
        fill(x-size/2-3,y-11,size+6,12,0xd208151b);centered(name,x,y-9,color);
    }
    static String stamp(long t) {
        return String.format(Locale.ROOT,"%02d:%02d.%d",t/60000,(t/1000)%60,(t/100)%10);
    }
    @Override public void removed() {
        if(audio!=null) audio.close();
        save();super.removed();
    }
    @Override public void onClose() {
        if(exporting()) {note("Дождитесь экспорта или отмените его");return;}
        if(save()) Platform.open(minecraft,parent);
    }
}
