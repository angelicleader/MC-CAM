package io.github.angelicleader.mccam;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

final class LibraryScreen extends Panel {
    private final Panel parent;
    private List<Path> files=List.of();
    private final Map<Path,int[]> covers=new ConcurrentHashMap<>();
    private int page,top,left,w,list;
    private String status;
    private boolean loading;
    private int[] previous;

    LibraryScreen(Panel parent) {
        super("MC-CAM · Библиотека");
        this.parent=parent;
        try {
            Files.createDirectories(Recording.LIBRARY);
            try(var dirs=Files.list(Recording.LIBRARY)) {
                files=dirs.filter(p->!p.getFileName().toString().startsWith("."))
                        .map(p->p.resolve("Game.mccam")).filter(Files::isRegularFile)
                        .sorted(Comparator.reverseOrder()).toList();
            }
            status=files.isEmpty()?"Сцен пока нет · Начните запись через Esc":"Видео / MC-CAM";
        } catch(IOException e) {status="Не удалось открыть папку MC-CAM";}
    }
    private int[] cover(Path scene) {
        Path movie=scene.resolveSibling("Video.mkv");
        int[] pixels=new int[320*180];
        Arrays.fill(pixels,0xff121b22);
        if(!Files.isRegularFile(movie))return pixels;
        try(var stream=Files.newInputStream(movie)) {
            byte[] data=stream.readNBytes(1024*1024);
            for(int i=0;i<data.length-3;i++) {
                if((data[i]&255)!=255 || (data[i+1]&255)!=216 || (data[i+2]&255)!=255)continue;
                try(var input=ImageIO.createImageInputStream(new ByteArrayInputStream(data,i,data.length-i))) {
                    var reader=ImageIO.getImageReadersByFormatName("jpeg").next();
                    try {
                        reader.setInput(input);
                        if(reader.getWidth(0)>3840 || reader.getHeight(0)>2160) return pixels;
                        var source=reader.read(0);
                        var thumb=new BufferedImage(320,180,BufferedImage.TYPE_INT_RGB);
                        var g=thumb.createGraphics();
                        try { g.drawImage(source,0,0,320,180,null); } finally { g.dispose(); }
                        thumb.getRGB(0,0,320,180,pixels,0,320);
                    } finally {reader.dispose();}
                }
                break;
            }
        } catch(Exception e) { McCam.LOG.debug("Thumbnail unavailable",e); }
        return pixels;
    }
    @Override protected void init() {
        top=(height-200)/2;w=Math.min(480,width-18);left=(width-w)/2;
        list=Math.max(138,(w-19)*45/100);
        previous=null;
        List<Path> current=files.subList(page*5,Math.min(files.size(),page*5+5));
        for(int i=0;i<current.size();i++) {
            Path file=current.get(i);
            String date=file.getParent().getFileName().toString().replace('_',' ');
            if(date.length()>=19) date=date.substring(0,11)+date.substring(11,19).replace('-',':')+date.substring(19);
            button(left+6,top+36+23*i,list,date,()->load(file)).active=!loading;
        }
        CompletableFuture.runAsync(()->current.forEach(f->covers.computeIfAbsent(f,this::cover)));
        button(left+6,top+156,32,"<",()->{page--;rebuildWidgets();}).active=page>0&&!loading;
        button(left+41,top+156,list-70,"Назад",this::onClose);
        button(left+list-26,top+156,32,">",()->{page++;rebuildWidgets();}).active=(page+1)*5<files.size()&&!loading;
    }

    private void load(Path path) {
        loading=true;status="Загрузка сцены…";rebuildWidgets();
        CompletableFuture.supplyAsync(()->{
            try {return Scene.read(path);}
            catch(IOException e) {throw new CompletionException(e);}
        }).whenComplete((scene,error)->minecraft.execute(()->{
            loading=false;
            if(Platform.screen(minecraft)!=this)return;
            try {
                if(error!=null) throw new IOException(error);
                status="Видео / MC-CAM";
                Platform.open(minecraft,new EditorScreen(this,scene,path,Project.load(path,scene)));
            } catch(Exception e) {
                status="Ошибка чтения проекта";
                McCam.LOG.error(status,e);rebuildWidgets();
            }
        }));
    }

    @Override void paint() {
        background();fill(left,top,w,182,PANEL);
        brand(left+6,top+9);text("СЦЕНЫ  /  "+files.size(),left+88,top+11,ACCENT);
        String pages=(page+1)+" / "+Math.max(1,(files.size()+4)/5);
        text(pages,left+w-font.width(pages)-6,top+11,MUTED);line(left,top+28,w,LINE);
        int x=left+list+13,span=w-list-19;
        int idx=page*5;
        if(mx>=left+6&&mx<=left+6+list&&my>=top+36&&my<top+151)
            idx=Math.min(files.size()-1,idx+(my-top-36)/23);
        if(!files.isEmpty()) {
            Path file=files.get(idx);
            int[] img=covers.get(file);
            int h=Math.min(112,span*9/16);
            fill(x,top+36,span,h,INK);
            if(img!=null) {image(img,320,180,x,top+36,span,h,img!=previous);previous=img;}
            text(Files.isRegularFile(file.resolveSibling("Project.json"))?"ПРОЕКТ":"ИСХОДНИК",x,top+44+h,ACCENT);
            text(fit(file.getParent().getFileName().toString(),span),x,top+57+h,MUTED);
        }
        center(status,top+190,MUTED);
    }
    @Override public void onClose() {Platform.open(minecraft,parent);}
}
