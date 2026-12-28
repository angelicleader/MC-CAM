package io.github.angelicleader.mccam;

import javax.imageio.*;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;

/** Seekable Matroska with a 64-bit segment, real frame timestamps and optional stereo PCM. */
final class Movie implements Closeable {
    private final RandomAccessFile out;
    private final int fps, maxHeight;
    private final ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
    private final ImageWriteParam params = writer.getDefaultWriteParam();
    private final Mixer audio;
    private static final class FrameBytes extends ByteArrayOutputStream {
        byte[] array(){ return buf; }
    }
    private final FrameBytes jpeg=new FrameBytes();
    private BufferedImage canvas, input;
    private long start, cluster = -1, sizePos, durationPos, segment, nextAudio, lastMs = -1;
    private record Cue(long time, long position) {}
    private final ArrayList<Cue> cues = new ArrayList<>();

    Movie(Path path, int fps, int height, float quality, Mixer audio) throws IOException {
        this.fps = fps;
        this.maxHeight = height;
        this.audio = audio;
        params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        params.setCompressionQuality(quality);
        out = new RandomAccessFile(path.toFile(), "rw");
        out.setLength(0);
    }

    private void id(int id) throws IOException {
        if (id > 0xffffff) out.write(id >> 24);
        if (id > 0xffff) out.write(id >> 16);
        if (id > 0xff) out.write(id >> 8);
        out.write(id);
    }
    private void size(long n) throws IOException { out.writeLong(0x0100000000000000L | n); }
    private long open(int id) throws IOException {
        id(id);
        long pos = out.getFilePointer();
        out.writeLong(0x01ffffffffffffffL);
        return pos;
    }
    private void end(long pos) throws IOException {
        long here = out.getFilePointer();
        out.seek(pos); size(here - pos - 8); out.seek(here);
    }
    private void num(int id, long value) throws IOException {
        id(id);
        int n = Math.max(1, (64 - Long.numberOfLeadingZeros(value) + 7) / 8);
        out.write(128 | n);
        for (int i = n - 1; i >= 0; i--) out.write((int) (value >>> (8 * i)));
    }
    private void string(int id, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        id(id); size(bytes.length); out.write(bytes);
    }
    private void header(int w, int h) throws IOException {
        long ebml = open(0x1a45dfa3);
        num(0x4286,1); num(0x42f7,1); num(0x42f2,4); num(0x42f3,8);
        string(0x4282,"matroska"); num(0x4287,4); num(0x4285,2);
        end(ebml);
        segment = open(0x18538067);
        start = out.getFilePointer();
        long info = open(0x1549a966);
        num(0x2ad7b1, 1000000); string(0x4d80,"MC-CAM"); string(0x5741,"MC-CAM");
        id(0x4489); out.write(0x88); durationPos = out.getFilePointer(); out.writeDouble(0);
        end(info);
        long tracks = open(0x1654ae6b);
        long track = open(0xae);
        num(0xd7,1); num(0x73c5,1); num(0x83,1); string(0x86,"V_MJPEG");
        num(0x23e383, 1000000000L / fps);
        long video = open(0xe0);
        num(0xb0,w); num(0xba,h); end(video); end(track);
        if (audio != null) {
            track = open(0xae);
            num(0xd7,2); num(0x73c5,2); num(0x83,2); string(0x86,"A_PCM/INT/LIT");
            long sound = open(0xe1);
            id(0xb5); out.write(0x88); out.writeDouble(Mixer.RATE);
            num(0x9f,2); num(0x6264,16);
            end(sound); end(track);
        }
        end(tracks);
    }
    private void write(long ms, int track, byte[] bytes, int length) throws IOException {
        if (cluster < 0 || ms - cluster >= 2000) {
            if (cluster >= 0) end(sizePos);
            cluster = ms;
            cues.add(new Cue(ms, out.getFilePointer() - start));
            sizePos = open(0x1f43b675);
            num(0xe7,ms);
        }
        id(0xa3); size(4L + length);
        out.write(0x80 | track); out.writeShort((int)(ms - cluster)); out.write(0x80);
        out.write(bytes,0,length);
    }
    private void soundUntil(long end) throws IOException {
        if (audio == null) return;
        while (nextAudio < end) {
            int length = (int) Math.min(50, end - nextAudio);
            byte[] pcm=audio.mix(nextAudio,length);
            write(nextAudio,2,pcm,pcm.length);
            nextAudio += length;
        }
    }

    // GPU buffers store bottom-up RGBA. Flip and swap channels on the encoder thread.
    static void fromGpu(int[] pixels,int width,int height) {
        for(int y=0;y<(height+1)/2;y++) {
            int top=y*width,bottom=(height-1-y)*width;
            for(int x=0;x<width;x++) {
                int a=pixels[top+x],b=pixels[bottom+x];
                pixels[top+x]=0xff000000 | (b&0xff00) | ((b&255)<<16) | ((b>>>16)&255);
                pixels[bottom+x]=0xff000000 | (a&0xff00) | ((a&255)<<16) | ((a>>>16)&255);
            }
        }
    }

    private static void copyPixels(BufferedImage target,int[] argb) {
        // Both reusable images use packed TYPE_INT_RGB. The alpha byte is ignored.
        int[] rgb=((java.awt.image.DataBufferInt)target.getRaster().getDataBuffer()).getData();
        System.arraycopy(argb,0,rgb,0,rgb.length);
    }

    void frame(long ms, int width, int height, int[] pixels) throws IOException {
        if (ms <= lastMs) return;
        if (canvas == null) {
            double scale = Math.min(1, Math.min((double) maxHeight / height, 3840.0 / width));
            int w = Math.max(2, (int) (width * scale) & ~1);
            int h = Math.max(2, (int) (height * scale) & ~1);
            canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            header(w, h);
        }
        if (canvas.getWidth() == width && canvas.getHeight() == height) {
            copyPixels(canvas,pixels);
        } else {
            if (input == null || input.getWidth() != width || input.getHeight() != height)
                input = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            copyPixels(input,pixels);
            var g = canvas.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
                double scale = Math.min((double) canvas.getWidth() / width, (double) canvas.getHeight() / height);
                int w = (int) Math.round(width * scale), h = (int) Math.round(height * scale);
                g.drawImage(input, (canvas.getWidth() - w) / 2, (canvas.getHeight() - h) / 2, w, h, null);
            } finally { g.dispose(); }
        }
        jpeg.reset();
        try (var stream = new MemoryCacheImageOutputStream(jpeg)) {
            writer.setOutput(stream);
            writer.write(null, new IIOImage(canvas, null, null), params);
        }
        soundUntil(ms);
        write(lastMs < 0 ? 0 : ms,1,jpeg.array(),jpeg.size());
        lastMs = ms;
    }

    void finish(long ms) throws IOException {
        if (lastMs < 0) return;
        lastMs = Math.max(lastMs + 1, ms);
        soundUntil(lastMs);
    }
    @Override public void close() throws IOException {
        writer.dispose();
        try (out) {
            if (cluster < 0) throw new IOException("Нет кадров");
            end(sizePos);
            long index = open(0x1c53bb6b);
            for (Cue c : cues) {
                long cue = open(0xbb);
                num(0xb3,c.time);
                long track = open(0xb7);
                num(0xf7,1); num(0xf1,c.position);
                end(track); end(cue);
            }
            end(index); end(segment);
            out.seek(durationPos); out.writeDouble(lastMs);
        }
    }
}
