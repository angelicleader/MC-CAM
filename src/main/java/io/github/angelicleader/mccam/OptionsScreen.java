package io.github.angelicleader.mccam;

final class OptionsScreen extends Panel {
    private int top,left,w;
    private String error;
    private static final String[] INFO={
        "Качество исходного видео и целевая частота кадров",
        "Количество частиц и дальность отрисовки сущностей",
        "Дальность обзора во время съёмки",
        "Область записи по всей высоте загруженных чанков",
        "Отдалённые объекты и горизонт",
        "Только на клиенте · мир не изменяется",
        "Солнце и освещение во время съёмки",
        "Панель быстрого доступа и прицел",
        "Звуки игры без музыки и микрофона",
        "Размер и частота кадров готового ролика из редактора"
    };
    OptionsScreen() { super("MC-CAM"); }
    @Override protected void init() {
        top=(height-210)/2;w=Math.min(width-20,400);left=(width-w)/2;
        int col=(w-14)/2;
        for(var option:Settings.Option.values()) {
            int i=option.ordinal(),x=left+5+(i%2)*(col+4),y=top+44+i/2*23;
            ButtonAction.add(this,option,x,y,col,i);
        }
        primary(button(left+5,top+166,w-91,22,"Редактор · Открыть сцену",()->
                Platform.open(minecraft,new LibraryScreen(this)))).active=!McCam.active();
        button(left+w-82,top+166,77,22,"Готово",this::onClose);
    }
    private static final class ButtonAction {
        static void add(OptionsScreen panel,Settings.Option option,int x,int y,int w,int i) {
            var b=panel.button(x,y,w,20,option.text(),()->{
                option.next();
                try { Settings.save(); } catch(Exception e) { panel.error="Ошибка сохранения параметров"; }
                panel.rebuildWidgets();
            });
            panel.hint(b,INFO[i]).active=!McCam.active();
        }
    }
    @Override void paint() {
        background();
        fill(left,top,w,194,PANEL);
        brand(left+7,top+8);
        text("ПАРАМЕТРЫ СЪЁМКИ",left+90,top+10,MUTED);
        text("0.2",left+w-25,top+10,ACCENT);
        line(left,top+26,w,LINE);
        text("ВИДЕО  /  СЦЕНА",left+6,top+31,ACCENT);
        String tag=McCam.active()?"ПАУЗА":"MKV  +  MCCAM";
        text(tag,left+w-7-font.width(tag),top+31,McCam.active()?CORAL:MUTED);
        center(error!=null?error:McCam.active()?"Esc  /  Остановить запись":"Esc  /  Начать запись    •    Видео / MC-CAM",top+201,MUTED);
    }
}
