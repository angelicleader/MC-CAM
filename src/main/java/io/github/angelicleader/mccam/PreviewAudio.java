package io.github.angelicleader.mccam;

import javax.sound.sampled.*;

/** Preview is optional on systems without a Java Sound output device. */
final class PreviewAudio implements AutoCloseable {
    private volatile boolean closed;
    private volatile long playhead;
    private final Thread worker;
    PreviewAudio(Scene scene,java.util.List<Mixer.Sound> sounds,long start) {
        playhead=start;
        worker=Thread.ofPlatform().name("MC-CAM preview sound").daemon(true).start(()->{
            try(var line=AudioSystem.getSourceDataLine(new AudioFormat(Mixer.RATE,16,2,true,false))) {
                line.open(new AudioFormat(Mixer.RATE,16,2,true,false),19200);
                line.start();
                Mixer mixer=new Mixer(Effects::decode);
                mixer.playback(scene,sounds,start,scene.duration);
                long pos=0;
                while(!closed && pos+start<scene.duration) {
                    if(pos+start>playhead+70) { Thread.sleep(6);continue; }
                    if(pos+start<playhead-150) pos=playhead-start;
                    byte[] pcm=mixer.mix(pos,20);line.write(pcm,0,pcm.length);pos+=20;
                }
                if(!closed)line.drain();
                line.flush();
            } catch(InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch(Exception e) { McCam.LOG.debug("No audio output for preview",e); }
        });
    }
    void sync(long ms) { playhead=ms; }
    @Override public void close() { closed=true;worker.interrupt(); }
}
