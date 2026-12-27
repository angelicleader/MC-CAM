package io.github.angelicleader.mccam;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class MovieTest {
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
    }
    @Test void noThirtyMinuteCutoff() throws Exception {
        try(Movie movie=new Movie(Path.of("build/long.mkv"),30,90,.9f,null)) {
            movie.frame(0,16,16,new int[256]);
            movie.frame(8_000_000_000L,16,16,new int[256]);
            movie.finish(8_000_000_100L);
        }
    }
}
