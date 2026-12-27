package io.github.angelicleader.mccam;

final class OptionsScreen extends Panel {
    private int top;
    private String error;
    private final net.minecraft.client.gui.screens.Screen parent;
    private static final String[] INFO={
        "Качество исходного видео и целевая частота кадров","Количество частиц и дальность отрисовки сущностей",
        "Дальность обзора во время съёмки","Область записи по всей высоте загруженных чанков",
        "Отдалённые объекты и горизонт","Погода меняется только на клиенте",
        "Солнце и освещение во время съёмки","Панель быстрого доступа и прицел",
        "Звуки игры без музыки и микрофона","Размер и частота кадров готового ролика","Записывать мобов, животных и предметы"
    };
    OptionsScreen() {this(null);}
    OptionsScreen(net.minecraft.client.gui.screens.Screen parent) {super("MC-CAM");this.parent=parent;}
    @Override protected void init() {
        top=(height-212)/2;
        for(var o:Settings.Option.values()) {
            int i=o.ordinal();
            var b=button(width/2-154+i%2*158,top+40+i/2*24,150,o.text(),()->{
                o.next();
                try {Settings.save();} catch(Exception e) {error="Ошибка сохранения параметров";}
                rebuildWidgets();
            });
            hint(b,INFO[i]).active=!McCam.active();
        }
        button(width/2-154,top+188,150,"Открыть запись",()->Platform.open(minecraft,
                parent instanceof LibraryScreen?parent:new LibraryScreen(this))).active=!McCam.active();
        button(width/2+4,top+188,150,"Готово",this::onClose);
    }
    @Override void paint() {
        background();
        center("Настройки MC-CAM",top+9,PAPER);
        center(error!=null?error:McCam.active()?"Запись приостановлена":"Esc  •  Начать запись",top+24,MUTED);
    }
    @Override public void onClose() {Platform.open(minecraft,parent);}
}
