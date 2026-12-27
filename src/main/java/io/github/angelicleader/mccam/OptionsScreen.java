package io.github.angelicleader.mccam;

final class OptionsScreen extends Panel {
    private int top, left, w;
    private String error;
    private static final String[] INFO = {
        "Параллельная запись Video.mkv (выкл. = минимальная нагрузка)",
        "Количество частиц и дальность отрисовки сущностей",
        "Дальность прорисовки во время записи",
        "Какие чанки сохранять (по умолчанию все загруженные)",
        "Туман во время записи",
        "Локальная погода во время записи",
        "Локальное время суток во время записи",
        "Скрывать ли игровой HUD во время записи",
        "Записывать игровые звуковые эффекты",
        "Разрешение и частота кадров при экспорте из повтора",
        "Записывать мобов, животных и предметы рядом с игроками"
    };

    OptionsScreen() { super("MC-CAM"); }

    @Override protected void init() {
        top = (height - 232) / 2;
        w = Math.min(width - 20, 420);
        left = (width - w) / 2;
        int col = (w - 18) / 2;
        for (var option : Settings.Option.values()) {
            int i = option.ordinal();
            int x = left + 7 + (i % 2) * (col + 4);
            int y = top + 42 + (i / 2) * 22;
            var b = button(x, y, col, 19, option.text(), () -> {
                option.next();
                try { Settings.save(); } catch (Exception e) { error = "Ошибка сохранения параметров"; }
                rebuildWidgets();
            });
            hint(b, INFO[i]).active = !McCam.active();
        }
        int btnY = top + 184;
        primary(button(left + 7, btnY, w - 98, 21, "Повторы · Открыть запись", () ->
                Platform.open(minecraft, new LibraryScreen(this)))).active = !McCam.active();
        button(left + w - 87, btnY, 80, 21, "Готово", this::onClose);
    }

    @Override void paint() {
        background();
        box(left, top, w, 214, PANEL, BORDER);
        brand(left + 8, top + 9);
        text("НАСТРОЙКИ ЗАПИСИ", left + 74, top + 10, MUTED);
        String tag = McCam.active() ? "● ЗАПИСЬ" : "REPLAY 0.3";
        text(tag, left + w - 8 - font.width(tag), top + 10, McCam.active() ? RED : ACCENT);
        line(left + 1, top + 26, w - 2, LINE);
        center(error != null ? error : McCam.active() ? "Esc → Остановить запись" : "Esc → Начать запись · Видео / MC-CAM",
                top + 222, MUTED);
    }
}
