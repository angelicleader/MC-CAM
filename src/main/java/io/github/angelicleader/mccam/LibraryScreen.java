package io.github.angelicleader.mccam;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

final class LibraryScreen extends Panel {
    private final Panel parent;
    private List<Path> files = List.of();
    private int page, top;
    private String status;
    private boolean loading;

    LibraryScreen(Panel parent) {
        super("MC-CAM · Библиотека");
        this.parent = parent;
        try {
            Files.createDirectories(Recording.LIBRARY);
            try (var dirs = Files.list(Recording.LIBRARY)) {
                files = dirs.filter(p -> !p.getFileName().toString().startsWith("."))
                        .map(p -> p.resolve("Game.mccam")).filter(Files::isRegularFile)
                        .sorted(Comparator.reverseOrder()).toList();
            }
            status = files.isEmpty() ? "Сцен пока нет · Начните запись через Esc" : "Видео / MC-CAM";
        } catch (IOException e) { status = "Не удалось открыть папку MC-CAM"; }
    }

    @Override protected void init() {
        top = (height - 193) / 2;
        int x = width / 2 - 120;
        for (int i = 0; i < 5 && page * 5 + i < files.size(); i++) {
            Path file = files.get(page * 5 + i);
            button(x, top + 32 + 23 * i, 240, file.getParent().getFileName().toString(),
                    () -> load(file)).active = !loading;
        }
        button(x, top + 151, 42, "<", () -> { page--; rebuildWidgets(); }).active = page > 0 && !loading;
        button(x + 46, top + 151, 148, "Назад", this::onClose);
        button(x + 198, top + 151, 42, ">", () -> { page++; rebuildWidgets(); })
                .active = (page + 1) * 5 < files.size() && !loading;
    }

    private void load(Path path) {
        loading = true;
        status = "Читаю сцену…";
        rebuildWidgets();
        CompletableFuture.supplyAsync(() -> {
            try { return Scene.read(path); }
            catch (IOException e) { throw new CompletionException(e); }
        }).whenComplete((scene, error) -> minecraft.execute(() -> {
            loading = false;
            if (Platform.screen(minecraft) != this) return;
            if (error == null) {
                status = "Видео / MC-CAM";
                try {
                    Platform.open(minecraft,new EditorScreen(this,scene,file,Project.load(file,scene)));
                } catch (Exception e) {
                    status="Не удалось загрузить проект";
                    McCam.LOG.error(status,e);
                    rebuildWidgets();
                }
            } else {
                status = "Не удалось прочитать Game.mccam";
                McCam.LOG.error(status, error);
                rebuildWidgets();
            }
        }));
    }

    @Override void paint() {
        background();
        center("MC-CAM    /    Сцены    ·    " + (page + 1), top + 10, ACCENT);
        center(status, top + 180, MUTED);
    }
    @Override public void onClose() { Platform.open(minecraft, parent); }
}
