package io.github.angelicleader.mccam;

import java.awt.*;
import java.awt.image.*;
import java.nio.file.*;
import java.util.concurrent.*;
import static io.github.angelicleader.mccam.Scene.*;

/** Own playback cursor and independent camera. The original MKV is never overwritten. */
final class Export {
    volatile float progress;
    volatile boolean cancelled,done;
    volatile String message="Подготовка…";
    final int height,fps;
    Export(Path file,Models models,int preset) {
        height=new int[]{480,720,1080,1080}[preset];
        fps=new int[]{24,30,30,60}[preset];
        CompletableFuture.runAsync(()->run(file,models));
    }
    void cancel() { cancelled=true; }
    private void run(Path file,Models models) {
        Path tmp=null;
        try {
            Scene scene=Scene.read(file);
            Project p=Project.load(file,scene);
            int width=(height*16/9)&~1;
            var view=new Viewport(scene,p,models,width,height);
            long duration=Math.max(1,p.out-p.in);
            Mixer mix=p.sound && !scene.sounds.isEmpty()?new Mixer(Effects::decode):null;
            if(mix!=null) mix.range(scene.sounds,p.in,p.out);
            tmp=Files.createTempFile(file.getParent(),".export-",".tmp");
            var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
            int[] canvas=((DataBufferInt)image.getRaster().getDataBuffer()).getData();
            try(Movie writer=new Movie(tmp,fps,height,.93f,mix)) {
                for(long i=0;i*1000L<duration*fps && !cancelled;i++) {
                    long t=i*1000L/fps;
                    view.render(p.in+t);
                    System.arraycopy(view.pixels,0,canvas,0,canvas.length);
                    var g=image.createGraphics();
                    try {
                        g.setFont(new Font(Font.SANS_SERIF,Font.BOLD,Math.max(14,height/43)));
                        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                        if(p.names) for(var a:view.actors) {
                            if(!p.hidden.contains(a.name()) && !(p.follow && !p.path && a.name().equals(p.actor)))
                                label(g,view.project(a.x(),a.y()+.46,a.z()),a.name(),Color.WHITE);
                        }
                        if(p.markers) for(var pin:p.pins) if(pin.pos()!=null) {
                            var k=pin.pos();label(g,view.project(k.x()+.5,k.y()+1.1,k.z()+.5),pin.label(),new Color(0x61f5ca));
                        }
                    } finally { g.dispose(); }
                    writer.frame(t,width,height,canvas);
                    progress=(float)(t+1)/duration;message="Экспорт  "+Math.min(100,(int)(progress*100))+"%";
                }
                if(!cancelled) writer.finish(duration);
            }
            if(!cancelled) {
                String name="Export-"+java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))+".mkv";
                Files.move(tmp,file.resolveSibling(name)); message="Готово · "+name;
            }
        } catch(Exception e) {
            if(!cancelled) { McCam.LOG.error("Export failed",e);message="Ошибка экспорта · "+e.getMessage(); }
        } finally {
            if(cancelled) message="Экспорт отменён";
            if(tmp!=null) try { Files.deleteIfExists(tmp); } catch(Exception ignored) {}
            done=true;
        }
    }
    private static void label(Graphics2D g,Viewport.Point pt,String label,Color c) {
        if(pt==null) return;
        var f=g.getFontMetrics();int w=f.stringWidth(label);
        g.setColor(new Color(8,15,20,190));
        g.fillRoundRect(pt.x()-w/2-7,pt.y()-f.getAscent()-4,w+14,f.getHeight()+6,7,7);
        g.setColor(c);g.drawString(label,pt.x()-w/2,pt.y());
    }
}
