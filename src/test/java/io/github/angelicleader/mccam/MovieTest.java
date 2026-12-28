package io.github.angelicleader.mccam;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class MovieTest {
    @Test void bulkReadbackFlipsRowsAndSwapsRedBlue() {
        int[] pixels={0x000000ff,0x00112233,0x00ff0000};
        Movie.fromGpu(pixels,1,3);
        assertArrayEquals(new int[]{0xff0000ff,0xff332211,0xffff0000},pixels);
    }

    @Test void videoSurvivesResizeAndHasStereoTrack() throws Exception {
        Path path=Path.of("build/sample.mkv");
        int[] rgb=new int[320*180];
        Arrays.fill(rgb,0xffff2200);
        short[] click=new short[1600]; click[0]=30000;
        Mixer audio=new Mixer(k -> new Mixer.Clip(click,48000,1));
        audio.add(new Mixer.Sound(500,"click",1f,.8f,.3f));
        try(Movie movie=new Movie(path,10,90,.85f,audio)) {
            for(int i=0;i<10;i++) {
                if(i==5) Arrays.fill(rgb,0xff0022ff);
                movie.frame(i*100,i<5?320:140,180,rgb);
            }
            movie.finish(1000);
        }
        assertTrue(Files.size(path)>192000);
        SourceMedia original=new SourceMedia(path);
        assertTrue(original.hasAudio());
        assertEquals(400,original.frameTime(499));
        assertEquals(160,original.picture(500).width());
        assertEquals(90,original.picture(20).height());
        assertTrue((original.picture(20).pixels()[0]>>16&255)>200);
        assertEquals(24000,java.nio.ByteBuffer.wrap(original.pcm(500,1)).order(java.nio.ByteOrder.LITTLE_ENDIAN).getShort());
        assertEquals(0,original.pcm(700,20)[0]);
    }
    @Test void noThirtyMinuteCutoff() throws Exception {
        try(Movie movie=new Movie(Path.of("build/long.mkv"),30,90,.9f,null)) {
            movie.frame(0,16,16,new int[256]);
            movie.frame(8_000_000_000L,16,16,new int[256]);
            movie.finish(8_000_000_100L);
        }
    }
}
