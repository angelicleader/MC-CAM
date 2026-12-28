package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.angelicleader.mccam.mixin.FogAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static io.github.angelicleader.mccam.Settings.Option.*;

final class Recording {
    static final Path LIBRARY = Path.of(System.getProperty("user.home"), "Videos", "MC-CAM");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private final Path temp;
    private final Minecraft mc;
    private final ClientLevel world;
    private final boolean hud, fog, recordVideo;
    private final int distance, fps;
    private final double detail;
    private final ParticleStatus particles;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "MC-CAM encoder"));
    private final Movie movie;
    private final Mixer mixer;
    private final Scene.AsyncWriter stream;
    private final WorldSampler sampler;
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile String error;
    private volatile boolean stopped;
    private boolean thumbTaken, initialScanDone;
    private long start = -1, pausedAt = -1, lastVideoSlot = -1, lastTrack = -100;
    private int warmup = 1;

    Recording(Minecraft mc) throws IOException {
        this.mc = mc;
        world = mc.level;
        hud = Platform.hidden(mc);
        fog = FogAccess.mccamEnabled();
        distance = mc.options.renderDistance().get();
        detail = mc.options.entityDistanceScaling().get();
        particles = mc.options.particles().get();
        Files.createDirectories(LIBRARY);
        temp = Files.createTempDirectory(LIBRARY, ".recording-");
        int q = QUALITY.value;
        recordVideo = q > 0;
        fps = recordVideo ? new int[]{0, 24, 30, 30, 60, 30}[q] : 0;
        mixer = SOUND.value == 0 ? new Mixer(Effects::decode) : null;
        String dim = Assets.dimensionId(world);
        var rawStream = new Scene.Writer(temp.resolve("Game.mccam"), TIME.value, WEATHER.value,
                FOG.value == 0 && fog, dim, world.getMinY(), world.getHeight());
        stream = new Scene.AsyncWriter(rawStream);
        try {
            movie = recordVideo
                    ? new Movie(temp.resolve("Video.mkv"), fps, new int[]{0, 480, 720, 1080, 1080, 1440}[q], q < 3 ? .83f : .91f, mixer)
                    : null;
        } catch (Exception e) {
            stream.abort();
            throw e;
        }
        int radius = new int[]{2, 4, 8, 0}[RADIUS.value]; // 0 = all loaded chunks
        sampler = new WorldSampler(world, stream, radius, ENTITIES.value == 0);
    }

    void apply() {
        if (HUD.value != 0) Platform.hidden(mc, true);
        if (FOG.value != 0) FogAccess.mccamEnabled(false);
        if (DISTANCE.value != 0) mc.options.renderDistance().set(new int[]{0, 6, 12, 20}[DISTANCE.value]);
        if (DETAIL.value != 0) {
            mc.options.entityDistanceScaling().set(DETAIL.value == 1 ? .5 : 2.);
            mc.options.particles().set(DETAIL.value == 1 ? ParticleStatus.MINIMAL : ParticleStatus.ALL);
        }
    }

    private void restore() {
        Platform.hidden(mc, hud);
        FogAccess.mccamEnabled(fog);
        if (DISTANCE.value != 0) mc.options.renderDistance().set(distance);
        if (DETAIL.value != 0) {
            mc.options.entityDistanceScaling().set(detail);
            mc.options.particles().set(particles);
        }
    }

    private long elapsed() {
        return start < 0 ? 0 : Math.max(0, ((pausedAt < 0 ? System.nanoTime() : pausedAt) - start) / 1_000_000L);
    }

    private boolean isPaused() {
        return mc.hasSingleplayerServer() && Platform.screen(mc) instanceof PauseScreen;
    }

    private boolean running() {
        return !stopped && start >= 0 && pausedAt < 0 && mc.level == world && !isPaused();
    }

    boolean tick() {
        if (mc.level != world || mc.player == null || error != null) return false;
        long now = System.nanoTime();
        if (isPaused()) {
            if (pausedAt < 0) pausedAt = now;
            warmup = 1;
            return true;
        }
        if (warmup > 0) {
            warmup--;
            return true;
        }
        if (pausedAt >= 0) {
            if (start >= 0) start += now - pausedAt;
            pausedAt = -1;
        }
        if (start < 0) start = now;
        long ms = elapsed();
        try {
            if (!initialScanDone) {
                initialScanDone = true;
                sampler.scanAllImmediate(ms, mc.player.blockPosition());
            }
            if (ms > lastTrack) {
                sampler.track(ms, mc.player);
                lastTrack = ms;
            }
            sampler.scan(ms, mc.player.blockPosition());
        } catch (Exception e) {
            fail(e);
            return false;
        }
        return true;
    }

    void chunkLoaded(ClientLevel level, int cx, int cz) {
        if (level == world && !stopped) sampler.enqueue(cx, cz);
    }

    void chunkUnloading(ClientLevel level, LevelChunk chunk) {
        if (level == world && start >= 0 && !stopped && mc.player != null) {
            try { sampler.onUnload(elapsed(), chunk, mc.player.blockPosition()); }
            catch (IOException e) { fail(e); }
        }
    }

    void block(LevelChunk chunk, BlockPos pos, BlockState before, BlockState after) {
        if (mc.isSameThread() && chunk.getLevel() == world && start >= 0 && !stopped) {
            try { sampler.changed(elapsed(), chunk, pos, before, after); }
            catch (IOException e) { fail(e); }
        }
    }

    void sound(SoundInstance s) {
        if (!mc.isSameThread() || !running()) return;
        try {
            Mixer.Sound sound = Effects.event(mc, s, elapsed());
            if (sound != null) {
                if (mixer != null) mixer.add(sound);
                if (SOUND.value == 0) stream.submit(w -> w.sound(sound));
            }
        } catch (IOException e) {
            fail(e);
        }
    }

    void capture() {
        if (!running() || error != null) return;
        // Always capture one lightweight thumbnail for the library card.
        if (!thumbTaken && Platform.screen(mc) == null) {
            thumbTaken = true;
            try {
                Platform.capture(mc, image -> saveThumb(image));
            } catch (Exception e) {
                McCam.LOG.debug("Cannot capture thumbnail", e);
            }
        }
        if (!recordVideo || movie == null || Platform.screen(mc) != null || busy.get()) return;
        long ms = elapsed(), slot = ms * fps / 1000;
        if (slot <= lastVideoSlot || !busy.compareAndSet(false, true)) return;
        lastVideoSlot = slot;
        try {
            Platform.capture(mc, image -> receive(ms, image));
        } catch (Exception e) {
            busy.set(false);
            fail(e);
        }
    }

    private void saveThumb(NativeImage image) {
        try (image) {
            if (stopped) return;
            int w = image.getWidth(), h = image.getHeight();
            int[] pixels = image.getPixels();
            worker.execute(() -> {
                try {
                    var src = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
                    src.setRGB(0, 0, w, h, pixels, 0, w);
                    var thumb = new java.awt.image.BufferedImage(320, 180, java.awt.image.BufferedImage.TYPE_INT_RGB);
                    var g = thumb.createGraphics();
                    try {
                        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                        g.drawImage(src, 0, 0, 320, 180, null);
                    } finally {
                        g.dispose();
                    }
                    javax.imageio.ImageIO.write(thumb, "png", temp.resolve("thumb.png").toFile());
                } catch (Exception e) {
                    McCam.LOG.debug("Thumbnail save failed", e);
                }
            });
        }
    }

    private void fail(Exception e) {
        McCam.LOG.error("Recording error", e);
        error = e.getMessage() == null ? "Ошибка записи" : e.getMessage();
    }

    private synchronized void receive(long ms, NativeImage image) {
        try (image) {
            if (stopped || movie == null) return;
            int w = image.getWidth(), h = image.getHeight();
            int[] pixels = image.getPixels();
            worker.execute(() -> {
                try { movie.frame(ms, w, h, pixels); }
                catch (Exception e) { fail(e); }
                finally { busy.set(false); }
            });
        } catch (Exception e) {
            busy.set(false);
            fail(e);
        }
    }

    synchronized CompletableFuture<String> finish() {
        stopped = true;
        long end = elapsed();
        restore();
        String stamp = DATE.format(LocalDateTime.now());
        var result = CompletableFuture.supplyAsync(() -> {
            if (movie != null) {
                try (movie) { movie.finish(end); }
                catch (Exception e) { fail(e); }
            }
            try {
                stream.finishAndClose(end);
                if (lastTrack < 0) {
                    Files.deleteIfExists(temp.resolve("Video.mkv"));
                    Files.deleteIfExists(temp.resolve("Game.mccam"));
                    Files.deleteIfExists(temp.resolve("thumb.png"));
                    Files.deleteIfExists(temp);
                    return "Запись слишком короткая";
                }
                Path dest = LIBRARY.resolve(stamp);
                for (int n = 2; Files.exists(dest); n++) dest = LIBRARY.resolve(stamp + "-" + n);
                Files.move(temp, dest);
                return (error == null ? "Сохранено" : "Внимание · " + error) + " · MC-CAM/" + dest.getFileName();
            } catch (IOException e) {
                return "Ошибка сохранения · " + e.getMessage() + " · " + temp;
            }
        }, worker);
        worker.shutdown();
        return result;
    }
}
