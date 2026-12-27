package io.github.angelicleader.mccam;

import java.io.IOException;

final class OptionsScreen extends Panel {
    private int top;
    private String error;
    OptionsScreen() { super("MC-CAM"); }

    @Override protected void init() {
        top = (height - 190) / 2;
        int i = 0;
        for (var option : Settings.Option.values()) {
            int x = width / 2 - 151 + i % 2 * 154;
            var b = button(x, top + 32 + i / 2 * 23, 148, option.text(), () -> {
                option.next();
                try { Settings.save(); }
                catch (IOException e) { error = "Не удалось записать настройки"; }
                rebuildWidgets();
            });
            b.active = !McCam.active();
            i++;
        }
        button(width / 2 - 151, top + 139, 198, "Редактор · Открыть сцену", () ->
                Platform.open(minecraft, new LibraryScreen(this))).active = !McCam.active();
        button(width / 2 + 53, top + 139, 95, "Готово", this::onClose);
    }

    @Override void paint() {
        background();
        fill(width / 2 - 158, top + 25, 313, 103, 0xff19273b);
        center("MC-CAM    /    Параметры съёмки", top + 8, ACCENT);
        center(error != null ? error : McCam.active() ? "Запись на паузе · Для остановки откройте Esc"
                : "Esc  ·  Начать запись    /    Видео + 3D-сцена", top + 173, MUTED);
    }
}
