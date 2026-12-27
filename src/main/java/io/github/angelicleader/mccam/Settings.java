package io.github.angelicleader.mccam;

import net.fabricmc.loader.api.FabricLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

final class Settings {
    enum Option {
        QUALITY("Видео (паралл.)", 0, "выкл.", "480p / 24", "720p / 30", "1080p / 30", "1080p / 60", "1440p / 30"),
        DETAIL("Детали", 0, "как в игре", "меньше", "больше"),
        DISTANCE("Обзор", 0, "как в игре", "6 чанков", "12 чанков", "20 чанков"),
        RADIUS("Чанки", 3, "5 × 5 чанков", "9 × 9 чанков", "17 × 17 чанков", "Все загруженные"),
        FOG("Туман", 0, "как в игре", "выкл."),
        WEATHER("Погода", 0, "как в игре", "ясно", "осадки"),
        TIME("Время", 0, "как в игре", "день", "закат", "ночь"),
        HUD("Интерфейс", 0, "как в игре", "скрыть"),
        SOUND("Звук", 0, "Эффекты", "Без звука"),
        EXPORT("Экспорт", 2, "480p / 24", "720p / 30", "1080p / 30", "1080p / 60", "1440p / 30", "Как окно"),
        ENTITIES("Сущности", 0, "игроки + мобы", "только игроки");

        final String label;
        final String[] choices;
        int value;

        Option(String label, int value, String... choices) {
            this.label = label;
            this.value = value;
            this.choices = choices;
        }

        String text() { return label + " · " + choices[value]; }
        void next() { value = (value + 1) % choices.length; }
    }

    private static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("mc-cam.properties"); }

    static void load() throws IOException {
        if (!Files.isRegularFile(file())) return;
        var props = new Properties();
        try (var in = Files.newInputStream(file())) { props.load(in); }
        for (Option o : Option.values()) {
            try {
                int value = Integer.parseInt(props.getProperty(o.name(), ""));
                if (value >= 0 && value < o.choices.length) o.value = value;
            } catch (NumberFormatException ignored) {}
        }
    }

    static void save() throws IOException {
        var props = new Properties();
        for (Option o : Option.values()) props.setProperty(o.name(), Integer.toString(o.value));
        try (var out = Files.newOutputStream(file())) { props.store(out, "MC-CAM"); }
    }
}
