package io.github.angelicleader.mccam;

import net.minecraft.client.gui.screens.Screen;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

/** ReplayMod-style Replay Viewer browser. */
final class LibraryScreen extends Panel {
    private final Screen parent;
    private List<Path> files = List.of();
    private final Map<Path, int[]> covers = new ConcurrentHashMap<>();
    private final Map<Path, String> sizes = new ConcurrentHashMap<>();
    private int page, top, left, w, list;
    private String status;
    private boolean loading;
    private int[] previous;

    LibraryScreen(Screen parent) {
        super("MC-CAM · Повторы");
        this.parent = parent;
        reload();
    }

    private void reload() {
        try {
            Files.createDirectories(Recording.LIBRARY);
            try (var dirs = Files.list(Recording.LIBRARY)) {
                files = dirs.filter(p -> !p.getFileName().toString().startsWith("."))
                        .map(p -> p.resolve("Game.mccam")).filter(Files::isRegularFile)
                        .sorted(Comparator.reverseOrder()).toList();
            }
            page = Math.clamp(page, 0, Math.max(0, (files.size() - 1) / 5));
            status = files.isEmpty() ? "Записей пока нет · Начните запись через Esc" : "Видео / MC-CAM";
        } catch (IOException e) {
            status = "Не удалось открыть папку MC-CAM";
        }
    }

    private int[] cover(Path scene) {
        int[] pixels = new int[320 * 180];
        Arrays.fill(pixels, 0xff11141a);
        // 1. Prefer lightweight thumb.png captured on recording start.
        Path thumbFile = scene.resolveSibling("thumb.png");
        if (Files.isRegularFile(thumbFile)) {
            try {
                BufferedImage img = ImageIO.read(thumbFile.toFile());
                if (img != null) {
                    var scaled = new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB);
                    var g = scaled.createGraphics();
                    try { g.drawImage(img, 0, 0, 320, 180, null); } finally { g.dispose(); }
                    scaled.getRGB(0, 0, 320, 180, pixels, 0, 320);
                    return pixels;
                }
            } catch (Exception e) {
                McCam.LOG.debug("thumb.png unavailable", e);
            }
        }
        // 2. Fallback: extract first JPEG frame from Video.mkv if present.
        Path movie = scene.resolveSibling("Video.mkv");
        if (!Files.isRegularFile(movie)) return pixels;
        try (var stream = Files.newInputStream(movie)) {
            byte[] data = stream.readNBytes(1024 * 1024);
            for (int i = 0; i < data.length - 3; i++) {
                if ((data[i] & 255) != 255 || (data[i + 1] & 255) != 216 || (data[i + 2] & 255) != 255) continue;
                try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(data, i, data.length - i))) {
                    var reader = ImageIO.getImageReadersByFormatName("jpeg").next();
                    try {
                        reader.setInput(input);
                        if (reader.getWidth(0) > 3840 || reader.getHeight(0) > 2160) return pixels;
                        var source = reader.read(0);
                        var thumb = new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB);
                        var g = thumb.createGraphics();
                        try { g.drawImage(source, 0, 0, 320, 180, null); } finally { g.dispose(); }
                        thumb.getRGB(0, 0, 320, 180, pixels, 0, 320);
                    } finally { reader.dispose(); }
                }
                break;
            }
        } catch (Exception e) {
            McCam.LOG.debug("Thumbnail unavailable", e);
        }
        return pixels;
    }

    private String formatSize(Path scene) {
        try {
            long bytes = Files.size(scene);
            Path video = scene.resolveSibling("Video.mkv");
            if (Files.isRegularFile(video)) bytes += Files.size(video);
            if (bytes >= 1_048_576) return String.format(Locale.ROOT, "%.1f МБ", bytes / 1_048_576.0);
            return String.format(Locale.ROOT, "%d КБ", Math.max(1, bytes / 1024));
        } catch (IOException e) {
            return "";
        }
    }

    @Override protected void init() {
        top = (height - 208) / 2;
        w = Math.min(480, width - 18);
        left = (width - w) / 2;
        list = Math.max(150, (w - 20) * 46 / 100);
        previous = null;

        List<Path> current = files.isEmpty() ? List.of() : files.subList(page * 5, Math.min(files.size(), page * 5 + 5));
        for (int i = 0; i < current.size(); i++) {
            Path file = current.get(i);
            String date = file.getParent().getFileName().toString().replace('_', ' ');
            if (date.length() >= 19) date = date.substring(0, 11) + date.substring(11, 19).replace('-', ':') + date.substring(19);
            button(left + 8, top + 34 + 23 * i, list, 20, date, () -> load(file)).active = !loading;
        }
        if (!current.isEmpty()) {
            CompletableFuture.runAsync(() -> current.forEach(f -> {
                covers.computeIfAbsent(f, this::cover);
                sizes.computeIfAbsent(f, this::formatSize);
            }));
        }

        button(left + 8, top + 158, 28, 19, "<", () -> { page--; rebuildWidgets(); }).active = page > 0 && !loading;
        button(left + 39, top + 158, 28, 19, ">", () -> { page++; rebuildWidgets(); }).active = (page + 1) * 5 < files.size() && !loading;
        hint(button(left + 70, top + 158, list - 62, 19, "Открыть папку", () -> Platform.openFolder(Recording.LIBRARY)), "Открыть папку записей");
        button(left + list + 16, top + 158, w - list - 24, 19, "Назад", this::onClose);
    }

    private void load(Path path) {
        if (McCam.active()) { status = "Сначала остановите запись"; return; }
        loading = true;
        status = "Загрузка чанков и игроков…";
        rebuildWidgets();
        CompletableFuture.supplyAsync(() -> {
            try { return Scene.read(path); }
            catch (IOException e) { throw new CompletionException(e); }
        }).whenComplete((scene, error) -> minecraft.execute(() -> {
            loading = false;
            if (Platform.screen(minecraft) != this) return;
            try {
                if (error != null) throw new IOException(error.getCause() != null ? error.getCause() : error);
                Project project = Project.load(path, scene);
                ReplaySession session = ReplaySession.open(minecraft, path, scene, project);
                Platform.open(minecraft, new ReplayScreen(session));
            } catch (Exception e) {
                status = "Ошибка открытия: " + e.getMessage();
                McCam.LOG.error(status, e);
                rebuildWidgets();
            }
        }));
    }

    @Override void paint() {
        background();
        box(left, top, w, 186, PANEL, BORDER);
        brand(left + 8, top + 9);
        text("ПОВТОРЫ  ·  " + files.size(), left + 74, top + 10, ACCENT);
        String pages = (page + 1) + " / " + Math.max(1, (files.size() + 4) / 5);
        text(pages, left + w - font.width(pages) - 8, top + 10, MUTED);
        line(left + 1, top + 26, w - 2, LINE);

        int x = left + list + 16, span = w - list - 24;
        if (!files.isEmpty()) {
            int idx = page * 5;
            if (mx >= left + 8 && mx <= left + 8 + list && my >= top + 34 && my < top + 149) {
                idx = Math.min(files.size() - 1, idx + (my - top - 34) / 23);
            }
            Path file = files.get(idx);
            int[] img = covers.get(file);
            int h = Math.min(98, span * 9 / 16);
            box(x, top + 34, span, h, INK, LINE);
            if (img != null) {
                image(img, 320, 180, x + 1, top + 35, span - 2, h - 2, img != previous);
                previous = img;
            }
            boolean hasProject = Files.isRegularFile(file.resolveSibling("Project.json"));
            boolean hasVideo = Files.isRegularFile(file.resolveSibling("Video.mkv"));
            String badge = (hasProject ? "ПРОЕКТ" : "ЗАПИСЬ") + (hasVideo ? " + MKV" : "");
            text(badge, x, top + 40 + h, ACCENT);
            String sz = sizes.getOrDefault(file, "");
            if (!sz.isEmpty()) text(sz, x + span - font.width(sz), top + 40 + h, MUTED);
            text(fit(file.getParent().getFileName().toString(), span), x, top + 52 + h, MUTED);
        }
        center(status, top + 194, loading ? ACCENT : MUTED);
    }

    @Override public void onClose() { Platform.open(minecraft, parent); }
}
