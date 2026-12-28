package io.github.angelicleader.mccam;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Seekable index for the specific MJPEG / PCM Matroska layout written by Movie. */
final class SourceMedia {
    private record Block(long ms,long offset,int length) {}
    record Picture(long ms,int width,int height,int[] pixels) {}
    private final Path file;
    private final List<Block> video=new ArrayList<>(), audio=new ArrayList<>();

    private static long vint(RandomAccessFile r,boolean id) throws IOException {
        int first=r.readUnsignedByte(),mask=128,count=0;
        if(first==0) throw new IOException("Empty VINT");
        while((first&mask)==0){mask>>=1;count++;}
        if(id&&count>3)throw new IOException("Invalid ID");
        long value=id?first:first^mask;
        for(int i=0;i<count;i++)value=value<<8|r.readUnsignedByte();
        return value;
    }
    SourceMedia(Path path) throws IOException {
        file=path;
        try(var r=new RandomAccessFile(path.toFile(),"r")) {
            long end=r.length(),cluster=0;
            while(r.getFilePointer()<end) {
                int id=(int)vint(r,true);
                long length=vint(r,false),pos=r.getFilePointer();
                if(length>end-pos)throw new EOFException("Incomplete recording");
                if(id==0x18538067 || id==0x1f43b675)continue;
                if(id==0xe7 && length>0 && length<=8) {
                    cluster=0;
                    for(long j=0;j<length;j++)cluster=cluster<<8|r.readUnsignedByte();
                    if(cluster<0 || cluster>Long.MAX_VALUE/200)throw new IOException("Invalid time");
                }
                if(id==0xa3 && length>4 && length<=32*1024*1024) {
                    int track=r.readUnsignedByte();
                    Block b=new Block(cluster+r.readShort(),pos+4,(int)length-4);
                    if(track==0x81)video.add(b);
                    if(track==0x82 && b.length%192==0)audio.add(b);
                    if((long)video.size()+audio.size()>Runtime.getRuntime().maxMemory()/384)
                        throw new IOException("Video index exceeds available memory");
                }
                r.seek(pos+length);
            }
        }
        if(video.isEmpty())throw new IOException("No video frames");
    }
    boolean hasAudio(){return !audio.isEmpty();}
    private static int floor(List<Block> track,long t) {
        int lo=0,hi=track.size();
        while(lo+1<hi) {
            int mid=(lo+hi)>>>1;
            if(track.get(mid).ms<=t)lo=mid;else hi=mid;
        }
        return lo;
    }
    long frameTime(long t){return video.get(floor(video,t)).ms;}
    Picture picture(long t) throws IOException {
        Block b=video.get(floor(video,t));
        byte[] data=new byte[b.length];
        try(var r=new RandomAccessFile(file.toFile(),"r")){r.seek(b.offset);r.readFully(data);}
        try(var input=new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var reader=ImageIO.getImageReadersByFormatName("jpeg").next();
            try {
                reader.setInput(input);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w>3840||h>4096||(long)w*h>9000000)throw new IOException("Frame too large");
                var img=reader.read(0);
                return new Picture(b.ms,w,h,img.getRGB(0,0,w,h,null,0,w));
            } finally {reader.dispose();}
        }
    }

    byte[] pcm(long ms,int length) throws IOException {
        byte[] data=new byte[length*192];
        if(audio.isEmpty())return data;
        try(var r=new RandomAccessFile(file.toFile(),"r")) {
            for(int i=floor(audio,ms);i<audio.size();i++) {
                Block b=audio.get(i);
                if(b.ms>=ms+length)break;
                long from=Math.max(ms,b.ms),to=Math.min(ms+length,b.ms+b.length/192);
                if(to<=from)continue;
                r.seek(b.offset+(from-b.ms)*192);
                r.readFully(data,(int)(from-ms)*192,(int)(to-from)*192);
            }
        }
        return data;
    }
}

