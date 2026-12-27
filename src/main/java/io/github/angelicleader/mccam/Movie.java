package io.github.angelicleader.mccam;

import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.IIOImage;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Single-writer MJPEG AVI. Keep an index, never a queue of uncompressed frames. */
final class Movie implements Closeable {
    private record Entry(int offset, int size) {}
    private final List<Entry> index = new ArrayList<>();
    private final RandomAccessFile out;
    private final int fps, maxHeight;
    private final ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
    private final ImageWriteParam params = writer.getDefaultWriteParam();
    private BufferedImage canvas;
    private byte[] last;
    private long dataStart;
    private boolean full;

    Movie(Path file, int fps, int maxHeight, float quality) throws IOException {
        this.fps = fps;
        this.maxHeight = maxHeight;
        params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        params.setCompressionQuality(quality);
        out = new RandomAccessFile(file.toFile(), "rw");
    }

    private void tag(String s) throws IOException { out.write(s.getBytes(StandardCharsets.US_ASCII)); }
    private void word(int v) throws IOException { out.writeInt(Integer.reverseBytes(v)); }
    private void half(int v) throws IOException { out.writeShort(Short.reverseBytes((short) v)); }
    private void patch(long pos, int v) throws IOException {
        long end = out.getFilePointer();
        out.seek(pos);
        word(v);
        out.seek(end);
    }

    private void header(int w, int h) throws IOException {
        int bytes = w * h * 3;
        tag("RIFF"); word(0); tag("AVI ");
        tag("LIST"); word(192); tag("hdrl");
        tag("avih"); word(56);
        word(1000000 / fps); word(bytes * fps); word(0); word(16);
        word(0); word(0); word(1); word(bytes); word(w); word(h);
        for (int i = 0; i < 4; i++) word(0);
        tag("LIST"); word(116); tag("strl");
        tag("strh"); word(56); tag("vids"); tag("MJPG");
        word(0); word(0); word(0); word(1); word(fps); word(0); word(0);
        word(bytes); word(-1); word(0);
        half(0); half(0); half(w); half(h);
        tag("strf"); word(40); word(40); word(w); word(h);
        half(1); half(24); tag("MJPG"); word(bytes);
        word(0); word(0); word(0); word(0);
        tag("LIST"); word(0);
        dataStart = out.getFilePointer();
        tag("movi");
    }

    void frame(long millis, int width, int height, int[] argb) throws IOException {
        if (canvas == null) {
            double scale = Math.min(1, Math.min((double) maxHeight / height, 2560.0 / width));
            int w = Math.max(2, (int) (width * scale) & ~1);
            int h = Math.max(2, (int) (height * scale) & ~1);
            canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            header(w, h);
        }
        int slot = (int) (millis * fps / 1000);
        if (slot < index.size()) return;
        padTo(slot);
        var source = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, width, height, argb, 0, width);
        var g = canvas.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
            double scale = Math.min((double) canvas.getWidth() / width, (double) canvas.getHeight() / height);
            int w = (int) Math.round(width * scale), h = (int) Math.round(height * scale);
            g.drawImage(source, (canvas.getWidth() - w) / 2, (canvas.getHeight() - h) / 2, w, h, null);
        } finally {
            g.dispose();
        }
        var jpeg = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(jpeg)) {
            writer.setOutput(stream);
            writer.write(null, new IIOImage(canvas, null, null), params);
        }
        last = jpeg.toByteArray();
        padTo(slot + 1);
    }

    void finish(long durationMs) throws IOException {
        if (!full) padTo((int) ((durationMs * fps + 999) / 1000));
    }

    private void padTo(int count) throws IOException {
        while (last != null && index.size() < count) {
            long start = out.getFilePointer();
            if (start + last.length + 16L * index.size() > 1_900_000_000L) {
                full = true;
                throw new IOException("AVI достиг лимита 1,9 ГБ");
            }
            tag("00dc"); word(last.length); out.write(last);
            if ((last.length & 1) != 0) out.write(0);
            index.add(new Entry((int) (start - dataStart), last.length));
        }
    }

    @Override public void close() throws IOException {
        writer.dispose();
        try (out) {
            if (index.isEmpty()) throw new IOException("Нет кадров");
            patch(dataStart - 4, (int) (out.getFilePointer() - dataStart));
            tag("idx1"); word(16 * index.size());
            for (Entry e : index) {
                tag("00dc"); word(16); word(e.offset); word(e.size);
            }
            patch(4, (int) out.getFilePointer() - 8);
            patch(48, index.size());
            patch(140, index.size());
        }
    }
}
