package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.angelicleader.mccam.mixin.FogAccess;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.world.entity.player.Player;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static io.github.angelicleader.mccam.Settings.Option.*;

final class Recording {
    static final Path LIBRARY = Path.of(System.getProperty("user.home"), "Videos", "MC-CAM");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private final Path temp;
    private final Minecraft mc;
    private final ClientLevel world;
    private final CameraType camera;
    private final boolean hud, fog;
    private final int distance, radius, fps;
    private final double detail;
    private final ParticleStatus particles;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "MC-CAM writer"));
    private final Movie movie;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final Scene scene = new Scene();
    private final List<Scene.Cell> scan = new ArrayList<>();
    private volatile String error;
    private volatile boolean stopped;
    private long start = -1, pausedAt = -1;
    private int lastVideoSlot = -1, scanIndex, lastTrack = -100, warmup = 2;

    Recording(Minecraft mc) throws IOException {
        this.mc = mc;
        world = mc.level;
        camera = mc.options.getCameraType();
        hud = Platform.hidden(mc);
        fog = FogAccess.mccamEnabled();
        distance = mc.options.renderDistance().get();
        detail = mc.options.entityDistanceScaling().get();
        particles = mc.options.particles().get();
        Files.createDirectories(LIBRARY);
        temp = Files.createTempDirectory(LIBRARY, ".recording-");
        int q = QUALITY.value;
        fps = 10 + q * 5;
        movie = new Movie(temp.resolve("Video.avi"), fps, new int[]{480, 720, 1080}[q], .73f + q * .08f);
        radius = new int[]{1, 2, 4}[RADIUS.value];
        for (int x = -radius; x <= radius; x++) for (int z = -radius; z <= radius; z++)
            for (int y = -1; y <= 1; y++) scan.add(new Scene.Cell(x, y, z));
        scan.sort(Comparator.comparingInt(c -> c.x()*c.x() + c.y()*c.y() + c.z()*c.z()));
        scene.weather = WEATHER.value;
        scene.time = TIME.value;
        scene.fog = FOG.value == 0 && fog;
    }

    void apply() {
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        if (HUD.value != 0) Platform.hidden(mc, true);
        if (FOG.value != 0) FogAccess.mccamEnabled(false);
        if (DISTANCE.value != 0) mc.options.renderDistance().set(new int[]{0,6,12,20}[DISTANCE.value]);
        if (DETAIL.value != 0) {
            mc.options.entityDistanceScaling().set(DETAIL.value == 1 ? .5 : 2.);
            mc.options.particles().set(DETAIL.value == 1 ? ParticleStatus.MINIMAL : ParticleStatus.ALL);
        }
    }

    private void restore() {
        mc.options.setCameraType(camera);
        Platform.hidden(mc, hud);
        FogAccess.mccamEnabled(fog);
        if (DISTANCE.value != 0) mc.options.renderDistance().set(distance);
        if (DETAIL.value != 0) {
            mc.options.entityDistanceScaling().set(detail);
            mc.options.particles().set(particles);
        }
    }

    private int elapsed(long now) {
        return start < 0 ? 0 : (int) Math.clamp(((pausedAt < 0 ? now : pausedAt) - start) / 1_000_000L, 0, Scene.MAX_MS);
    }

    boolean tick() {
        if (mc.level != world || mc.player == null || error != null || scene.full()) return false;
        long now = System.nanoTime();
        if (Platform.screen(mc) != null) {
            if (pausedAt < 0) pausedAt = now;
            warmup = 1;
            return true;
        }
        if (warmup-- > 0) return true;
        if (pausedAt >= 0) {
            if (start >= 0) start += now - pausedAt;
            pausedAt = -1;
        }
        if (start < 0) start = now;
        int ms = elapsed(now);
        if (ms >= Scene.MAX_MS) return false;
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        if (ms - lastTrack >= 95) {
            var actors = new ArrayList<Scene.Actor>();
            actors.add(actor(mc.player));
            for (Player p : world.players()) {
                if (p != mc.player && actors.size() < 128) actors.add(actor(p));
            }
            scene.frame(ms, actors);
            lastTrack = ms;
        }
        var center = mc.player.blockPosition();
        for (int i = 0; i < 3 && !scene.full(); i++) {
            var offset = scan.get(scanIndex);
            scanIndex = (scanIndex + 1) % scan.size();
            sample(ms, (center.getX() >> 4) + offset.x(), (center.getY() >> 4) + offset.y(),
                    (center.getZ() >> 4) + offset.z());
        }
        int slot = ms * fps / 1000;
        if (slot > lastVideoSlot && busy.compareAndSet(false, true)) {
            lastVideoSlot = slot;
            Platform.capture(mc, image -> receive(ms, image));
        }
        return true;
    }

    private static Scene.Actor actor(Player p) {
        return new Scene.Actor(p.getName().getString(), p.getX(), p.getEyeY(), p.getZ(), p.getYRot(), p.getXRot());
    }

    private void sample(int ms, int sx, int sy, int sz) {
        var pos = new BlockPos.MutableBlockPos();
        if (!world.hasChunkAt(pos.set(sx << 4, sy << 4, sz << 4))) return;
        byte[] data = new byte[4096];
        for (int i = 0; i < data.length; i++) {
            pos.set((sx << 4) + (i & 15), (sy << 4) + (i >> 8), (sz << 4) + ((i >> 4) & 15));
            var state = world.getBlockState(pos);
            if (!state.isAir()) {
                int id = state.getMapColor(world, pos).id;
                data[i] = (byte) (id == 0 ? 11 : id);
            }
        }
        scene.section(ms, new Scene.Cell(sx, sy, sz), data);
    }

    private synchronized void receive(int ms, NativeImage image) {
        try (image) {
            if (stopped) return;
            int w = image.getWidth(), h = image.getHeight();
            int[] pixels = image.getPixels();
            worker.execute(() -> {
                try { movie.frame(ms, w, h, pixels); }
                catch (Exception ex) { error = ex.getMessage() == null ? "Ошибка видео" : ex.getMessage(); }
                finally { busy.set(false); }
            });
        } catch (Exception e) {
            error = "Не удалось получить кадр";
        }
    }

    synchronized CompletableFuture<String> finish() {
        stopped = true;
        restore();
        scene.duration = elapsed(System.nanoTime());
        String stamp = DATE.format(LocalDateTime.now());
        var result = CompletableFuture.supplyAsync(() -> {
            try (movie) {
                movie.finish(scene.duration);
            } catch (IOException e) { error = e.getMessage(); }
            try {
                if (scene.names.isEmpty()) {
                    Files.deleteIfExists(temp.resolve("Video.avi"));
                    Files.deleteIfExists(temp);
                    return "Запись слишком короткая";
                }
                scene.write(temp.resolve("Game.mccam"));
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
