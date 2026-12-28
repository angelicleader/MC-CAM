package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Native GPU exporter: steps the live ReplaySession frame-by-frame and encodes MKV off-thread. */
final class ReplayExporter {
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private final Minecraft mc;
    private final ReplaySession session;
    private final Path sceneFile, tempFile;
    private final Movie movie;
    private final ExecutorService encoder = Executors.newSingleThreadExecutor(r -> new Thread(r, "MC-CAM export"));
    private final int fps;
    private final long startMs, duration;
    private final long savedMs, savedOutput;
    private final boolean original;
    private final boolean savedHideGui, savedVsync;
    private final int savedFpsLimit;
    private final String savedTitle;

    private long frameIndex;
    private boolean inFlight, frameReady, finalized;
    volatile boolean cancelled, done;
    volatile float progress;
    volatile String message = "Подготовка…";

    ReplayExporter(Minecraft mc, ReplaySession session, int preset) throws Exception {
        this.mc = mc;
        this.session = session;
        this.sceneFile = session.sceneFile;
        Project p = session.project;
        int height = switch (preset) {
            case 0 -> 480;
            case 1 -> 720;
            case 2, 3 -> 1080;
            case 4 -> 1440;
            default -> Math.max(240, Platform.renderHeight(mc));
        };
        this.fps = preset == 0 ? 24 : preset == 3 ? 60 : 30;
        this.startMs = p.in;
        this.duration = Math.max(100, p.out - p.in);
        this.savedMs = session.ms;
        this.savedOutput = session.output;
        this.savedHideGui = Platform.hidden(mc);
        this.savedVsync = mc.options.enableVsync().get();
        this.savedFpsLimit = mc.options.framerateLimit().get();
        this.savedTitle = "Minecraft";

        original=p.original && session.scene.media!=null;
        Mixer mix = p.sound && (!session.scene.sounds.isEmpty() || (session.scene.media!=null && session.scene.media.hasAudio())) ? new Mixer(Effects::decode) : null;
        if (mix != null) mix.playback(session.scene,p.timedAudio(session.scene), p.in, p.out);
        this.tempFile = Files.createTempFile(sceneFile.getParent(), ".export-", ".tmp");
        try {
            this.movie = new Movie(tempFile, fps, height, .93f, mix);
        } catch (Exception e) {
            Files.deleteIfExists(tempFile);
            throw e;
        }
        Platform.hidden(mc, !p.hud);
        mc.options.enableVsync().set(false);
        mc.options.framerateLimit().set(260);
        Platform.setVsync(mc, false);
        message = "Экспорт 0%";
        Platform.setTitle(mc, "MC-CAM · Экспорт 0% (Esc — отмена)");
    }

    void cancel() {
        cancelled = true;
    }

    void beforeFrame() {
        if (done || finalized || inFlight || Platform.overlay(mc)) return;
        if (cancelled || frameIndex * 1000L >= duration * fps) {
            finalizeExport();
            return;
        }
        long t = frameIndex * 1000L / fps;
        session.output = Math.min(startMs + t, session.scene.duration);
        long source=session.project.source(session.output,session.scene.duration);
        if(original) {
            inFlight=true;
            encoder.execute(()->{
                try {
                    var pic=session.scene.media.picture(source);
                    movie.frame(t,pic.width(),pic.height(),pic.pixels());
                    frameIndex++;
                    progress=Math.min(1f,(float)t/duration);
                    int percent=(int)(progress*100);
                    mc.execute(()->{
                        Platform.setTitle(mc,"MC-CAM · Видео "+percent+"%");
                        inFlight=false;
                    });
                } catch(Exception e) {mc.execute(()->fail(e));}
            });
            return;
        }
        session.applyAt(source, frameIndex == 0);
        frameReady = true;
    }

    void afterFrame() {
        if (done || finalized || inFlight || !frameReady) return;
        frameReady = false;
        long t = frameIndex * 1000L / fps;
        inFlight = true;
        try {
            Platform.capture(mc, image -> onCaptured(t, image));
        } catch (Exception e) {
            fail(e);
        }
    }

    private void onCaptured(long t, NativeImage image) {
        try (image) {
            if (cancelled || done) {
                inFlight = false;
                return;
            }
            int w = image.getWidth(), h = image.getHeight();
            int[] pixels = image.getPixels();
            encoder.execute(() -> {
                try {
                    movie.frame(t, w, h, pixels);
                } catch (Exception e) {
                    fail(e);
                } finally {
                    frameIndex++;
                    progress = Math.min(1f, (float) (t + 1) / duration);
                    int pct = Math.min(100, (int) (progress * 100));
                    message = "Экспорт " + pct + "%";
                    mc.execute(() -> {
                        if (!done && !cancelled) Platform.setTitle(mc, "MC-CAM · " + message + " (Esc — отмена)");
                        inFlight = false;
                    });
                }
            });
        } catch (Exception e) {
            fail(e);
        }
    }

    private void fail(Exception e) {
        McCam.LOG.error("Replay export failed", e);
        message = "Ошибка экспорта · " + (e.getMessage() == null ? "неизвестная" : e.getMessage());
        cancelled = true;
        inFlight = false;
    }

    private void finalizeExport() {
        if (finalized) return;
        finalized = true;
        restoreOptions();
        encoder.execute(() -> {
            try {
                try (movie) {
                    if (!cancelled) movie.finish(duration);
                }
                if (!cancelled) {
                    String name = (original?"Original-":"Export-") + LocalDateTime.now().format(STAMP) + ".mkv";
                    Files.move(tempFile, sceneFile.resolveSibling(name));
                    message = "Готово · " + name;
                } else if (!message.startsWith("Ошибка")) {
                    message = "Экспорт отменён";
                }
            } catch (Exception e) {
                McCam.LOG.error("Export finalize failed", e);
                message = "Ошибка экспорта · " + e.getMessage();
            } finally {
                try { Files.deleteIfExists(tempFile); } catch (Exception ignored) {}
                mc.execute(() -> {
                    session.output = savedOutput;
                    session.applyAt(savedMs, true);
                    done = true;
                });
            }
        });
        encoder.shutdown();
    }

    private void restoreOptions() {
        Platform.hidden(mc, savedHideGui);
        mc.options.enableVsync().set(savedVsync);
        mc.options.framerateLimit().set(savedFpsLimit);
        Platform.setVsync(mc, savedVsync);
        Platform.setTitle(mc, savedTitle);
    }
}
