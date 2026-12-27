package io.github.angelicleader.mccam;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.Arrays;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static org.junit.jupiter.api.Assertions.*;

class MovieTest {
    @Test void videoSurvivesResizeAndMissedFrames() throws Exception {
        Path path = Path.of("build/sample.avi");
        var rgb = new int[320 * 180];
        Arrays.fill(rgb, 0xffff2200);
        Files.deleteIfExists(path);
        try (Movie movie = new Movie(path, 10, 90, .85f)) {
            movie.frame(0, 320, 180, rgb);
            Arrays.fill(rgb, 0xff0022ff);
            movie.frame(500, 140, 180, rgb);
            movie.finish(1000);
        }
        byte[] data = Files.readAllBytes(path);
        var header = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(data.length - 8, header.getInt(4));
        assertEquals(10, header.getInt(48));
        assertEquals(10, header.getInt(140));
        assertEquals(160, header.getInt(64));
        assertEquals(90, header.getInt(68));
        assertEquals("idx1", new String(data, data.length - 168, 4));
    }
}
