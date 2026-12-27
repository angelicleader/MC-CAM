package io.github.angelicleader.mccam;

import net.minecraft.client.gui.components.*;
import net.minecraft.network.chat.Component;
import java.util.*;

abstract class Panel extends CanvasScreen {
    static final int PAPER=0xffffffff, MUTED=0xffc1c1c1, ACCENT=0xffffff55, INK=0xff121215,
            PANEL=0xde171719, LINE=0xff989898, SOFT=0xff555557, CORAL=0xffff7865;
    private final Set<Button> activeTab=Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Button,String> hints=new WeakHashMap<>();
    private final Map<Button,String> icons=new WeakHashMap<>();
    Panel(String title) { super(title); }
    Button button(int x,int y,int w,String name,Runnable action) { return button(x,y,w,20,name,action); }
    Button button(int x,int y,int w,int h,String name,Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(name),b->action.run()).bounds(x,y,w,h).build());
    }
    Button primary(Button b) { return b; }
    Button tab(Button b,boolean selected) { if(selected) activeTab.add(b);return b; }
    Button hint(Button b,String label) { hints.put(b,label);return b; }
    Button icon(int x,int y,String name,String glyph,String help,Runnable run) {
        Button b=hint(button(x,y,18,18,name,run),help);icons.put(b,glyph);return b;
    }
    void center(String s,int y,int color) { centered(s,width/2,y,color); }
    void shadow(String s,int x,int y,int color) {
        text(s,x+1,y+1,0xff000000|((color&0xfcfcfc)>>2));text(s,x,y,color);
    }
    void centered(String s,int x,int y,int color) { shadow(s,x-font.width(s)/2,y,color); }
    void line(int x,int y,int w,int color) { fill(x,y,w,1,color); }
    String fit(String s,int w) { return font.width(s)>w ? font.plainSubstrByWidth(s,Math.max(1,w-7))+"…":s; }
    void background() { fill(0,0,width,height,0xbd09090c); }
    void box(int x,int y,int w,int h,int color) {
        line(x,y,w,color);line(x,y+h-1,w,color);fill(x,y,1,h,color);fill(x+w-1,y,1,h,color);
    }
    void box(int x,int y,int w,int h,int bg,int border) {
        fill(x,y,w,h,bg); box(x,y,w,h,border);
    }
    void bevel(int x,int y,int w,int h,boolean hot,boolean enabled) {
        fill(x,y,w,h,hot?PAPER:0xff060606);
        fill(x+1,y+1,w-2,h-2,enabled?(hot?0xff8989bc:0xff77777a):0xff39393b);
        int hi=enabled?(hot?0xffbabaf3:0xffadadb0):0xff595959;
        line(x+1,y+1,w-2,hi);fill(x+1,y+1,1,h-2,hi);
        line(x+1,y+h-3,w-2,0xff444446);line(x+1,y+h-2,w-2,0xff373739);
        fill(x+w-2,y+2,1,h-4,0xff49494b);
    }
    void tip(String help,int x,int y) {
        String label=fit(help,width-20);
        int w=font.width(label)+10,left=Math.clamp(x-w/2,2,width-w-2);
        int top=Math.clamp(y,2,height-18);
        fill(left,top,w,16,0xfa11091a);box(left+1,top+1,w-2,14,0xff532392);
        shadow(label,left+5,top+4,PAPER);
    }
    void diamond(int x,int y,int r,int color) {
        for(int i=-r;i<=r;i++) {int s=r-Math.abs(i);line(x-s,y+i,2*s+1,color);}
    }
    void glyph(String type,int x,int y,boolean enabled) {
        int c=enabled?0xff111113:0xff28282b;
        switch(type) {
            case "play","path" -> {
                for(int i=0;i<10;i++) {int d=(9-i)/2;fill(x-4+i,y-d,1,1+d*2,c);}
                if(type.equals("path")) line(x-5,y+5,11,0xff97ff88);
            }
            case "pause" -> { fill(x-4,y-5,3,10,c);fill(x+1,y-5,3,10,c); }
            case "render" -> {
                fill(x-5,y-5,11,11,c);fill(x-4,y-4,9,5,0xffd0d0d0);
                fill(x-3,y+2,7,4,0xff898989);fill(x+1,y+3,2,3,c);
            }
            case "key","delete" -> {diamond(x,y,6,c);diamond(x,y,4,type.equals("key")?0xff60f561:CORAL);}
            case "time","unset" -> {
                line(x-5,y-5,11,c);line(x-5,y+5,11,c);
                for(int j=-4;j<=4;j++) {int r=Math.abs(j);line(x-r,y+j,r*2+1,c);
                    if(r>1)line(x-r+1,y+j,r*2-1,type.equals("time")?0xffffeb6e:CORAL);}
            }
            case "menu" -> {for(int j=-4;j<=4;j+=4)fill(x-5,y+j-1,11,2,c);}
            case "camera" -> {fill(x-6,y-4,9,8,c);fill(x-4,y-2,5,4,0xffd3d3d3);
                for(int i=0;i<4;i++)fill(x+i+3,y-1-i,1,2+2*i,c);}
        }
    }
    String symbol(Button button,String icon) {return icon;}
    @Override void controls() {
        String help=null;
        for(var child:children()) {
            if(child instanceof EditBox e) { field(e); continue; }
            if(!(child instanceof Button b) || !b.visible) continue;
            int x=b.getX(), y=b.getY(), w=b.getWidth(),h=b.getHeight();
            boolean hot=b.active && b.isMouseOver(mx,my);
            if(hot && hints.containsKey(b)) help=hints.get(b);
            boolean selected=activeTab.contains(b);
            bevel(x,y,w,h,hot||selected,b.active);
            if(icons.containsKey(b)) glyph(symbol(b,icons.get(b)),x+w/2,y+h/2-1,b.active);
            else centered(fit(b.getMessage().getString(),w-4),x+w/2,y+(h-8)/2,!b.active?0xffaaaaaa:hot||selected?ACCENT:PAPER);
        }
        if(help!=null)tip(help,mx,my<60?my+16:my-21);
    }
}
