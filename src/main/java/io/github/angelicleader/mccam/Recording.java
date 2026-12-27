package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.angelicleader.mccam.mixin.FogAccess;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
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
    static final Path LIBRARY=Path.of(System.getProperty("user.home"),"Videos","MC-CAM");
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private final Path temp;
    private final Minecraft mc;
    private final ClientLevel world;
    private final CameraType camera;
    private final boolean hud, fog;
    private final int distance, fps;
    private final double detail;
    private final ParticleStatus particles;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r -> new Thread(r,"MC-CAM encoder"));
    private final Movie movie;
    private final Mixer mixer;
    private final Scene.Writer stream;
    private final WorldSampler sampler;
    private final AtomicBoolean busy=new AtomicBoolean();
    private volatile String error;
    private volatile boolean stopped;
    private long start=-1,pausedAt=-1,lastVideoSlot=-1,lastTrack=-100;
    private int warmup=2;

    Recording(Minecraft mc) throws IOException {
        this.mc=mc; world=mc.level;
        camera=mc.options.getCameraType(); hud=Platform.hidden(mc); fog=FogAccess.mccamEnabled();
        distance=mc.options.renderDistance().get(); detail=mc.options.entityDistanceScaling().get();
        particles=mc.options.particles().get();
        Files.createDirectories(LIBRARY);
        temp=Files.createTempDirectory(LIBRARY,".recording-");
        int q=QUALITY.value;
        fps=new int[]{24,30,30,60,30}[q];
        mixer=SOUND.value==0 ? new Mixer(Effects::decode) : null;
        stream=new Scene.Writer(temp.resolve("Game.mccam"),TIME.value,WEATHER.value,FOG.value==0 && fog);
        try {
            movie=new Movie(temp.resolve("Video.mkv"),fps,new int[]{480,720,1080,1080,1440}[q],q<2?.83f:.91f,mixer);
        } catch(Exception e) { stream.close(); throw e; }
        sampler=new WorldSampler(world,stream,new int[]{2,4,8,36}[RADIUS.value]);
    }
    void apply() {
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        if(HUD.value!=0) Platform.hidden(mc,true);
        if(FOG.value!=0) FogAccess.mccamEnabled(false);
        if(DISTANCE.value!=0) mc.options.renderDistance().set(new int[]{0,6,12,20}[DISTANCE.value]);
        if(DETAIL.value!=0) {
            mc.options.entityDistanceScaling().set(DETAIL.value==1?.5:2.);
            mc.options.particles().set(DETAIL.value==1?ParticleStatus.MINIMAL:ParticleStatus.ALL);
        }
    }
    private void restore() {
        mc.options.setCameraType(camera); Platform.hidden(mc,hud); FogAccess.mccamEnabled(fog);
        if(DISTANCE.value!=0) mc.options.renderDistance().set(distance);
        if(DETAIL.value!=0) {
            mc.options.entityDistanceScaling().set(detail);
            mc.options.particles().set(particles);
        }
    }
    private long elapsed() {
        return start<0?0:Math.max(0,((pausedAt<0?System.nanoTime():pausedAt)-start)/1_000_000L);
    }
    private boolean running() {
        return !stopped && start>=0 && pausedAt<0 && mc.level==world && Platform.screen(mc)==null;
    }
    boolean tick() {
        if(mc.level!=world || mc.player==null || error!=null) return false;
        long now=System.nanoTime();
        if(Platform.screen(mc)!=null) {
            if(pausedAt<0) pausedAt=now;
            warmup=1; return true;
        }
        if(warmup>0) { warmup--; return true; }
        if(pausedAt>=0) {
            if(start>=0) start+=now-pausedAt;
            pausedAt=-1;
        }
        if(start<0) start=now;
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        long ms=elapsed();
        try {
            if(ms>lastTrack) { sampler.track(ms,mc.player); lastTrack=ms; }
            sampler.scan(ms,mc.player.blockPosition());
        } catch(Exception e) { fail(e); return false; }
        return true;
    }
    void block(LevelChunk chunk,BlockPos pos,BlockState value) {
        if(mc.isSameThread() && chunk.getLevel()==world && start>=0 && !stopped) {
            try { sampler.changed(elapsed(),chunk,pos,value); } catch(IOException e) { fail(e); }
        }
    }
    void sound(SoundInstance s) {
        if(mixer==null || !mc.isSameThread() || !running()) return;
        try {
            Mixer.Sound sound=Effects.event(mc,s,elapsed());
            if(sound!=null) { mixer.add(sound); stream.sound(sound); }
        } catch(IOException e) { fail(e); }
    }
    void capture() {
        if(!running() || busy.get() || error!=null) return;
        long ms=elapsed(),slot=ms*fps/1000;
        if(slot<=lastVideoSlot || !busy.compareAndSet(false,true)) return;
        lastVideoSlot=slot;
        try { Platform.capture(mc,image -> receive(ms,image)); }
        catch(Exception e) { fail(e); }
    }
    private void fail(Exception e) {
        McCam.LOG.error("Recording error",e);
        error=e.getMessage()==null?"Ошибка записи":e.getMessage();
    }
    private synchronized void receive(long ms,NativeImage image) {
        try(image) {
            if(stopped) return;
            int w=image.getWidth(),h=image.getHeight();
            int[] pixels=image.getPixels();
            worker.execute(() -> {
                try { movie.frame(ms,w,h,pixels); }
                catch(Exception e) { fail(e); }
                finally { busy.set(false); }
            });
        } catch(Exception e) { fail(e); }
    }
    synchronized CompletableFuture<String> finish() {
        stopped=true;
        long end=elapsed();
        restore();
        String stamp=DATE.format(LocalDateTime.now());
        var result=CompletableFuture.supplyAsync(() -> {
            try(movie) { movie.finish(end); } catch(Exception e) { fail(e); }
            try {
                try(stream) { stream.finish(end); }
                if(lastTrack<0) {
                    Files.deleteIfExists(temp.resolve("Video.mkv")); Files.deleteIfExists(temp.resolve("Game.mccam"));
                    Files.deleteIfExists(temp); return "Запись слишком короткая";
                }
                Path dest=LIBRARY.resolve(stamp);
                for(int n=2;Files.exists(dest);n++) dest=LIBRARY.resolve(stamp+"-"+n);
                Files.move(temp,dest);
                return (error==null?"Сохранено":"Внимание · "+error)+" · MC-CAM/"+dest.getFileName();
            } catch(IOException e) { return "Ошибка сохранения · "+e.getMessage()+" · "+temp; }
        },worker);
        worker.shutdown(); return result;
    }
}
