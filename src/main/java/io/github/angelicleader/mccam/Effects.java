package io.github.angelicleader.mccam;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import java.nio.*;
import java.util.*;

final class Effects {
    static Mixer.Sound event(Minecraft mc, SoundInstance sound, long ms) {
        if (mc.player == null || sound.getSound() == null || sound.getSound().shouldStream()) return null;
        SoundSource src=sound.getSource();
        if (src==SoundSource.MUSIC || src==SoundSource.RECORDS || src==SoundSource.VOICE) return null;
        float gain=Math.clamp(sound.getVolume()*mc.options.getSoundSourceVolume(src),0f,1f);
        // Device volume controls monitoring. Keep category levels and respect explicit mute.
        if(mc.options.getSoundSourceVolume(SoundSource.MASTER)<=0)return null;
        double pan=0;
        if(!sound.isRelative() && sound.getAttenuation()!=SoundInstance.Attenuation.NONE) {
            double x=sound.getX()-mc.player.getX(), y=sound.getY()-mc.player.getEyeY(), z=sound.getZ()-mc.player.getZ();
            double d=Math.sqrt(x*x+y*y+z*z);
            double distance=Math.max(1,sound.getVolume())*sound.getSound().getAttenuationDistance();
            if(d>=distance) return null;
            gain*=(float)(1-d/distance);
            double angle=Math.toRadians(mc.player.getYRot());
            pan=(-Math.cos(angle)*x-Math.sin(angle)*z)/Math.max(1,d);
        }
        if(gain<=0) return null;
        return new Mixer.Sound(ms,sound.getSound().getPath().toString(),Math.clamp(sound.getPitch(),.5f,2f),
                gain*(float)Math.sqrt(.5-.42*pan),gain*(float)Math.sqrt(.5+.42*pan));
    }

    static Mixer.Clip decode(String path) {
        if(!path.matches("[a-z0-9._-]+:sounds/[a-z0-9_/.-]+[.]ogg") || path.contains("..")
                || path.contains("sounds/music/") || path.contains("sounds/records/")) return null;
        try (var stream = Minecraft.getInstance().getResourceManager().open(Assets.id(path));
             var stack=MemoryStack.stackPush()) {
            byte[] data=stream.readNBytes(4194305);
            if(data.length>4194304) return null;
            ByteBuffer memory=MemoryUtil.memAlloc(data.length);
            try {
                memory.put(data).flip();
                long decoder=STBVorbis.stb_vorbis_open_memory(memory,stack.mallocInt(1),null);
                if(decoder==0) return null;
                try {
                    var info=org.lwjgl.stb.STBVorbisInfo.malloc(stack);
                    STBVorbis.stb_vorbis_get_info(decoder,info);
                    int channels=info.channels(), rate=info.sample_rate();
                    if(channels<1 || channels>2 || rate<8000 || rate>192000) return null;
                    int count=STBVorbis.stb_vorbis_stream_length_in_samples(decoder);
                    if(count<=0 || count>rate*60) return null;
                    ShortBuffer decoded=MemoryUtil.memAllocShort(count*channels);
                    try {
                        int frames=STBVorbis.stb_vorbis_get_samples_short_interleaved(decoder,channels,decoded);
                        if(frames<=0) return null;
                        short[] samples=new short[frames*channels];
                        decoded.get(samples);
                        return new Mixer.Clip(samples,rate,channels);
                    } finally { MemoryUtil.memFree(decoded); }
                } finally { STBVorbis.stb_vorbis_close(decoder); }
            } finally { MemoryUtil.memFree(memory); }
        } catch(Exception e) { McCam.LOG.debug("Skipped sound {}",path,e); return null; }
    }
}
