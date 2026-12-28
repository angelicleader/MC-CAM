package io.github.angelicleader.mccam;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

final class LibraryScreen extends Panel {
    private final net.minecraft.client.gui.screens.Screen parent;
    private List<Path> files=List.of();
    private final Map<Path,int[]> covers=new ConcurrentHashMap<>();
    private int first,selected,left,w,count;
    private long lastClick;
    private boolean scrolling;
    private int[] atlas;
    private int visibleCount;
    private final Map<Path,String> durations=new ConcurrentHashMap<>();
    private final Map<Path,String> labels=new HashMap<>();
    private final Map<Path,Long> sizes=new HashMap<>();
    private int imagePage=-1;
    private String status;
    private boolean loading;
    private int packMode;
    private static final String[] PACK_MODES={"Авто", "Из кэша", "Выкл."};


    LibraryScreen(net.minecraft.client.gui.screens.Screen parent) {
        super("MC-CAM · Библиотека");
        this.parent=parent;
        try {
            Files.createDirectories(Recording.LIBRARY);
            try(var dirs=Files.list(Recording.LIBRARY)) {
                files=dirs.filter(p->!p.getFileName().toString().startsWith("."))
                        .map(p->p.resolve("Game.mccam")).filter(Files::isRegularFile)
                        .sorted(Comparator.reverseOrder()).toList();
            }
            for(Path file:files) {
                String date=file.getParent().getFileName().toString().replace('_',' ');
                if(date.length()>=19)date=date.substring(0,11)+date.substring(11,19).replace('-',':')+date.substring(19);
                labels.put(file,date);
                try {sizes.put(file,Files.size(file));}catch(IOException ignored){}
            }
            status=files.isEmpty()?"Сцен пока нет · Начните запись через Esc":"Видео / MC-CAM";
        } catch(IOException e) {status="Не удалось открыть папку MC-CAM";}
    }
    private int[] cover(Path scene) {
        Path movie=scene.resolveSibling("Video.mkv");
        int[] pixels=new int[320*180];
        Arrays.fill(pixels,0xff121b22);
        Path thumbnail=scene.resolveSibling("thumb.png");
        boolean haveThumbnail=false;
        if(Files.isRegularFile(thumbnail)) {
            try {
                BufferedImage img=ImageIO.read(thumbnail.toFile());
                if(img!=null) {
                    var small=new BufferedImage(320,180,BufferedImage.TYPE_INT_RGB);
                    var g=small.createGraphics();
                    try {g.drawImage(img,0,0,320,180,null);} finally {g.dispose();}
                    small.getRGB(0,0,320,180,pixels,0,320);
                    haveThumbnail=true;
                }
            } catch(IOException ignored) {}
        }
        if(!Files.isRegularFile(movie))return pixels;
        try(var stream=Files.newInputStream(movie)) {
            byte[] data=stream.readNBytes(1024*1024);
            for(int i=0;i<Math.min(512,data.length-10);i++) {
                if((data[i]&255)==0x44 && (data[i+1]&255)==0x89 && (data[i+2]&255)==0x88) {
                    var ms=(long)java.nio.ByteBuffer.wrap(data,i+3,8).getDouble();
                    durations.put(scene,ReplayScreen.stamp(ms).split("[.]")[0]);break;
                }
            }
            if(haveThumbnail)return pixels;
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
        w=Math.min(280,width-36); left=(width-w)/2;
        count=Math.max(1,(height-(minecraft.level!=null?98:84))/33);
        first=Math.clamp(first,0,Math.max(0,files.size()-count));
        button(left,height-49,w/2-2,"Загрузить",()->load(files.get(selected))).active=!files.isEmpty()&&!loading;
        button(left+w/2+2,height-49,w/2-2,"Настройки",()->Platform.open(minecraft,new OptionsScreen(this)));
        button(left,height-25,w/2-2,"Открыть папку",()->Platform.openFolder(Recording.LIBRARY));
        button(left+w/2+2,height-25,w/2-2,"Назад",this::onClose);
        request();
    }
    private void request() {
        imagePage=-1;
        List<Path> current=files.subList(first,Math.min(first+count,files.size()));
        CompletableFuture.runAsync(()->current.forEach(f->covers.computeIfAbsent(f,this::cover)));
    }
    private void page(int value) {
        int now=Math.clamp(value,0,Math.max(0,files.size()-count));
        if(first!=now){first=now;request();}
    }
    private void scrollTo(double y) {
        page((int)Math.round((y-28)/(height-84)*files.size()-count*.5));
    }
    @Override boolean scroll(double x,double y,double delta) {page(first+(delta<0?1:-1));return true;}
    @Override boolean click(double x,double y,int b) {
        if(loading || y<28 || y>=height-55)return false;
        if(x>left+w && x<=left+w+12 && files.size()>count){scrolling=true;scrollTo(y);return true;}
        if(x<left || x>=left+w)return false;
        int n=(int)(y-28)/33+first;
        if(n<files.size() && n<first+count) {
            long now=System.nanoTime();
            if(selected==n && now-lastClick<360000000L)load(files.get(n));
            selected=n;lastClick=now;
        }
        return true;
    }
    @Override boolean drag(double x,double y,int b,double dx,double dy) {
        if(!scrolling)return false;scrollTo(y);return true;
    }
    @Override boolean release(double x,double y,int b) {scrolling=false;return false;}
    @Override boolean key(int key,boolean press) {
        if(!press||loading||files.isEmpty())return false;
        if(key==com.mojang.blaze3d.platform.InputConstants.KEY_R){packMode=(packMode+1)%PACK_MODES.length;return true;}
        if(key==com.mojang.blaze3d.platform.InputConstants.KEY_RETURN){load(files.get(selected));return true;}
        if(key==com.mojang.blaze3d.platform.InputConstants.KEY_UP) selected=Math.max(0,selected-1);
        else if(key==com.mojang.blaze3d.platform.InputConstants.KEY_DOWN) selected=Math.min(files.size()-1,selected+1);
        else return false;
        if(selected<first)page(selected);
        else if(selected>=first+count)page(selected-count+1);
        return true;
    }
    private void load(Path path) {
        if (McCam.active() || loading) return;
        loading=true;status="Загрузка сцены…";rebuildWidgets();
        CompletableFuture.supplyAsync(()->{
            try {
                Scene data=Scene.read(path);
                if(packMode!=0) data.packRefs.clear();
                if(packMode==1)data.packRefs.addAll(ReplayPacks.previous(path));
                Path video=path.resolveSibling("Video.mkv");
                if(Files.isRegularFile(video)) {
                    try {data.media=new SourceMedia(video);}
                    catch(IOException e) {McCam.LOG.warn("Original footage unavailable",e);}
                }
                return data;
            }
            catch(IOException e) {throw new CompletionException(e);}
        }).whenComplete((scene,error)->minecraft.execute(()->{
            loading=false;
            if(Platform.screen(minecraft)!=this)return;
            try {
                if(error!=null) throw new IOException(error);
                status="Видео / MC-CAM";
                var session=ReplaySession.open(minecraft,path,scene,Project.load(path,scene));
                var screen=new ReplayScreen(session);
                Platform.open(minecraft,screen);
                if(!session.packs.mount(minecraft,scene.packRefs) || (packMode==1 && scene.packRefs.isEmpty()))
                    screen.note("Ресурспак не найден в кэше");
            } catch(Exception e) {
                status="Ошибка чтения проекта";
                McCam.LOG.error(status,e);
                if (ReplaySession.active()) ReplaySession.current().close();
                if (Platform.screen(minecraft)!=this) {
                    var library = new LibraryScreen(new net.minecraft.client.gui.screens.TitleScreen());
                    library.status=status;
                    Platform.open(minecraft,library);
                } else rebuildWidgets();
            }
        }));
    }

    @Override void paint() {
        background();
        fill(0,26,width,height-80,0xbf060606);
        line(0,25,width,0xff121212);line(0,height-54,width,0xff111111);
        center(fit("Повторы    R · Ресурспак: "+PACK_MODES[packMode],width-8),9,PAPER);
        if(minecraft.level!=null && !files.isEmpty() && !loading)
            center(fit("Загрузка повтора закроет текущий мир",width-12),height-64,MUTED);
        if(files.isEmpty()||loading) center(status,height/2-12,loading?ACCENT:PAPER);
        else if(status.startsWith("Ошибка")) {
            fill(0,0,width,25,INK);
            center(status,9,CORAL);
        }
        if(!files.isEmpty() && !loading) {
            int n=Math.min(count,files.size()-first);
            if(imagePage!=first || visibleCount!=covers.size()) {
                imagePage=first;visibleCount=covers.size();atlas=new int[160*99*n];
                for(int r=0;r<n;r++){
                    int[] cover=covers.get(files.get(first+r));if(cover==null)continue;
                    for(int j=0;j<90;j++)for(int i=0;i<160;i++)atlas[(r*99+4+j)*160+i]=cover[640*j+i*2];
                }
                image(atlas,160,99*n,left+3,28,53,33*n,true);
            } else image(atlas,160,99*n,left+3,28,53,33*n,false);
            for(int r=0;r<n;r++){
                Path f=files.get(first+r);
                int y=28+33*r;
                if(first+r==selected)box(left,y,w,33,PAPER);
                else if(mx>=left&&mx<left+w&&my>=y&&my<y+33)box(left,y,w,33,MUTED);
                String date=labels.get(f);
                String label=fit(date,w-72);
                shadow(label,left+61,y+3,PAPER);
                line(left+61,y+11,font.width(label),PAPER);
                shadow(Files.isRegularFile(f.resolveSibling("Project.json"))?"Проект MC-CAM":"Запись MC-CAM",left+61,y+13,MUTED);
                shadow(String.format(Locale.ROOT,"Game.mccam   %.2f MB",sizes.getOrDefault(f,0L)/1048576.),left+61,y+23,0xffaaaaaa);
                String duration=durations.get(f);
                if(duration!=null) {
                    int tw=font.width(duration);fill(left+53-tw,y+20,tw+3,11,0xc5000000);
                    shadow(duration,left+55-tw,y+22,PAPER);
                }
            }
            if(files.size()>count) {
                int bar=height-84;
                fill(left+w+3,28,6,bar,0xff000000);
                int thumb=Math.max(9,bar*count/files.size());
                bevel(left+w+3,28+first*(bar-thumb)/(files.size()-count),6,thumb,false,true);
            }
        }
    }
    @Override public void onClose() {Platform.open(minecraft,parent);}
}
