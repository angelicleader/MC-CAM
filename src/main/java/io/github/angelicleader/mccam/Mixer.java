package io.github.angelicleader.mccam;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;

/** Game effects are mixed on the writer thread. Never opens a microphone or desktop audio device. */
final class Mixer {
    static final int RATE = 48000;
    record Sound(long ms, String path, float pitch, float left, float right) {}
    record Clip(short[] samples, int rate, int channels) {}
    private record Voice(Sound sound, Clip clip) {}
    private final Queue<Sound> pending = new ConcurrentLinkedQueue<>();
    private final List<Voice> voices = new ArrayList<>();
    private final Function<String,Clip> decode;
    private final Map<String,Clip> cache = new LinkedHashMap<>(32,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Clip> entry) { return size() > 40; }
    };
    Mixer(Function<String, Clip> decode) { this.decode = decode; }
    void add(Sound s) { pending.add(s); }
    void range(List<Sound> sounds, long start, long end) {
        for (Sound s : sounds) if (s.ms >= start - 30000 && s.ms < end)
            add(new Sound(s.ms - start,s.path,s.pitch,s.left,s.right));
    }
    byte[] mix(long ms, int length) {
        while (!pending.isEmpty() && pending.peek().ms < ms + length) {
            Sound s = pending.remove();
            Clip clip = cache.computeIfAbsent(s.path, decode);
            if (clip != null) voices.add(new Voice(s,clip));
        }
        int count = length * (RATE / 1000);
        float[] mixed = new float[count * 2];
        for (Iterator<Voice> it = voices.iterator(); it.hasNext();) {
            Voice v = it.next();
            Clip clip = v.clip;
            Sound s = v.sound;
            double step = (double) clip.rate / RATE * s.pitch;
            double start = ((double) ms - s.ms) * (RATE / 1000) * step;
            for (int i = 0; i < count; i++) {
                double offset = start + i * step;
                if (offset < 0) continue;
                if (offset >= clip.samples.length / clip.channels) { it.remove(); break; }
                int j = (int) offset * clip.channels;
                mixed[i*2] += clip.samples[j] * s.left;
                mixed[i*2+1] += clip.samples[j + clip.channels - 1] * s.right;
            }
        }
        byte[] pcm = new byte[count * 4];
        for (int i = 0; i < mixed.length; i++) {
            int value = Math.clamp((int) mixed[i], -32768, 32767);
            pcm[i*2] = (byte) value; pcm[i*2+1] = (byte) (value >>> 8);
        }
        return pcm;
    }
}
