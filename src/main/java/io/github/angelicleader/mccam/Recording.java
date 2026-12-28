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
    net.minecraft.world.phys.Vec3 eye;
    float yaw,pitch,fov;
    private long lastLens=-10;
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
        fov=mc.options.fov().get();
        fog = FogAccess.mccamEnabled();
        distance = mc.options.renderDistance().get();
        detail = mc.options.entityDistanceScaling().get();
        particles = mc.options.particles().get();
        Files.createDirectories(LIBRARY);
        temp = Files.createTempDirectory(LIBRARY, ".recording-");
        int q = QUALITY.value;
        recordVideo = q > 0;
        fps = recordVideo ? new int[]{0, 24, 30, 30, 60, 30}[q] : 0;
        mixer = recordVideo && SOUND.value == 0 ? new Mixer(Effects::decode) : null;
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
        for(String ref:ReplayPacks.active(mc))stream.submit(w->{w.pack(ref);ReplayPacks.retain(ref);});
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
                sampler.beginScan(ms, mc.player.blockPosition());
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

    void message(net.minecraft.network.chat.Component text) {
        if(!running() || !mc.isSameThread() || HUD.value!=0 || Platform.hidden(mc)
                || mc.options.chatVisibility().get()==net.minecraft.world.entity.player.ChatVisiblity.HIDDEN)return;
        try {sampler.message(elapsed(),text);}
        catch(IOException e){fail(e);}
    }

    void sound(SoundInstance s) {
        if (stopped || SOUND.value!=0)return;
        if (!mc.isSameThread()) {mc.execute(()->sound(s));return;}
        if (!running()) return;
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
        if (!running() || error != null || Platform.overlay(mc)) return;
        long at=elapsed();
        // In third person Camera.setup is detached. Never repeat the last first-person pose.
        var player=mc.player;
        boolean detached=player!=null && mc.options.getCameraType()!=net.minecraft.client.CameraType.FIRST_PERSON;
        if((detached || eye!=null) && at-lastLens>=8) {
            var lens=detached
                    ? new Scene.Lens(at,player.getX(),player.getEyeY(),player.getZ(),player.getYRot(),player.getXRot(),fov)
                    : new Scene.Lens(at,eye.x,eye.y,eye.z,yaw,pitch,fov);
            try {stream.submit(w->w.lens(lens));lastLens=at;}
            catch(IOException e){fail(e);return;}
        }
        if (!recordVideo && !thumbTaken && Platform.screen(mc) == null) {
            thumbTaken = true;
            try {
                Platform.capture(mc, image -> saveThumb(image));
            } catch (Exception e) {
                McCam.LOG.debug("Cannot capture thumbnail", e);
            }
        }
        if (!recordVideo || movie == null || busy.get()) return;
        var screen=Platform.screen(mc);
        if(screen!=null && !(screen instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?>)
                && !(screen instanceof net.minecraft.client.gui.screens.ChatScreen)) return;
        long ms = elapsed(), slot = ms * fps / 1000;
        if (slot <= lastVideoSlot || !busy.compareAndSet(false, true)) return;
        lastVideoSlot = slot;
        try {
            if(!useScreenshot && Platform.capturePixels(mc,this,ms))return;
            Platform.capture(mc, image -> receive(ms, image));
        } catch (Exception e) {
            busy.set(false);
            fail(e);
        }
    }

    private synchronized void saveThumb(NativeImage image) {
        if(stopped){image.close();return;}
        worker.execute(()->{
            try(image){writeThumbnail(image.getWidth(),image.getHeight(),image.getPixels());}
            catch(Exception e){McCam.LOG.debug("Thumbnail unavailable",e);}
        });
    }

    private void fail(Exception e) {
        McCam.LOG.error("Recording error", e);
        error = e.getMessage() == null ? "Ошибка записи" : e.getMessage();
    }

    // One in-flight frame owns these pixels until the encoder clears busy.
    private int[] readback;
    private boolean useScreenshot;

    void receivePixels(long ms,int width,int height,java.nio.ByteBuffer mapped) {
        if(stopped){busy.set(false);return;}
        int size=Math.multiplyExact(width,height);
        if(readback==null || readback.length!=size)readback=new int[size];
        mapped.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(readback);
        encode(ms,width,height,readback,null);
    }

    void retryWithScreenshot(Exception e) {
        McCam.LOG.warn("GPU readback unavailable, switching to vanilla capture",e);
        useScreenshot=true;
        busy.set(false);
    }

    private synchronized void receive(long ms, NativeImage image) {
        encode(ms,image.getWidth(),image.getHeight(),null,image);
    }

    private synchronized void encode(long ms,int w,int h,int[] raw,NativeImage image) {
        if (stopped || movie == null) {if(image!=null)image.close();busy.set(false);return;}
        // Transfer ownership to the encoder. Avoid copying a full framebuffer on the render thread.
        try {
            worker.execute(() -> {
                try (image) {
                    int[] pixels=raw;
                    if(image!=null)pixels=image.getPixels();
                    else Movie.fromGpu(pixels,w,h);
                    if(!thumbTaken) {thumbTaken=true;writeThumbnail(w,h,pixels);}
                    movie.frame(ms,w,h,pixels);
                } catch(Exception e) {fail(e);}
                finally {busy.set(false);}
            });
        } catch(RuntimeException e) {
            if(image!=null)image.close();busy.set(false);fail(e);
        }
    }

    private void writeThumbnail(int w,int h,int[] pixels) {
        try {
            var thumb=new java.awt.image.BufferedImage(320,180,java.awt.image.BufferedImage.TYPE_INT_RGB);
            for(int y=0;y<180;y++)for(int x=0;x<320;x++)
                thumb.setRGB(x,y,pixels[(y*h/180)*w+x*w/320]);
            javax.imageio.ImageIO.write(thumb,"png",temp.resolve("thumb.png").toFile());
        } catch(IOException e) { McCam.LOG.debug("Thumbnail unavailable",e); }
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
