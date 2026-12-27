package io.github.angelicleader.mccam;

import net.minecraft.client.gui.components.*;
import net.minecraft.network.chat.Component;
import java.util.*;

abstract class Panel extends CanvasScreen {
    static final int PAPER=0xfff0f5f8, MUTED=0xffa3b2c1, ACCENT=0xff60efcb, INK=0xff0a1419,
            PANEL=0xff162329, LINE=0xff32424a, SOFT=0xff1e3038, CORAL=0xffff8877;
    private final Set<Button> strong=Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Button> activeTab=Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<Button,String> hints=new WeakHashMap<>();
    Panel(String title) { super(title); }
    Button button(int x,int y,int w,String name,Runnable action) { return button(x,y,w,20,name,action); }
    Button button(int x,int y,int w,int h,String name,Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(name),b->action.run()).bounds(x,y,w,h).build());
    }
    Button primary(Button b) { strong.add(b);return b; }
    Button tab(Button b,boolean selected) { if(selected) activeTab.add(b);return b; }
    Button hint(Button b,String label) { hints.put(b,label);return b; }
    void center(String s,int y,int color) { centered(s,width/2,y,color); }
    void centered(String s,int x,int y,int color) { text(s,x-font.width(s)/2,y,color); }
    void line(int x,int y,int w,int color) { fill(x,y,w,1,color); }
    String fit(String s,int w) { return font.width(s)>w ? font.plainSubstrByWidth(s,Math.max(1,w-7))+"…":s; }
    void background() {
        fill(0,0,width,height,0xf3091116);
        for(int i=0;i<height;i+=20) line(0,i,width,0x0b9ccbd4);
        for(int i=0;i<width;i+=20) fill(i,0,1,height,0x089ccbd4);
    }
    void brand(int x,int y) {
        fill(x,y,15,12,ACCENT);fill(x+3,y+3,9,6,INK);
        fill(x+6,y+4,3,4,ACCENT);fill(x+16,y+2,3,8,ACCENT);
        text("MC-CAM",x+25,y+2,PAPER);
    }
    @Override void controls() {
        String help=null;
        for(var child:children()) {
            if(child instanceof EditBox e) { field(e); continue; }
            if(!(child instanceof Button b) || !b.visible) continue;
            int x=b.getX(), y=b.getY(), w=b.getWidth(),h=b.getHeight();
            boolean hot=b.isMouseOver(mx,my), a=strong.contains(b), selected=activeTab.contains(b);
            if(hot && hints.containsKey(b)) help=hints.get(b);
            int bg=!b.active?0xff152126:a?(hot?0xff98ffe4:ACCENT):hot?0xff34505c:selected?0xff22483f:SOFT;
            fill(x,y,w,h,bg);
            if(!a) line(x,y,w,b.active && (hot||selected)?ACCENT:LINE);
            if(b.isFocused() && !hot) fill(x,y+h-1,w,1,a?INK:ACCENT);
            String label=fit(b.getMessage().getString(),w-6);
            centered(label,x+w/2,y+(h-8)/2,!b.active?0xff6a7984:a?INK:selected?ACCENT:PAPER);
        }
        if(help!=null) {
            String label=fit(help,width-20);
            int w=font.width(label)+10,x=Math.clamp(mx-w/2,2,width-w-2),y=my>26?my-20:my+12;
            fill(x,y,w,15,0xff040a0f);text(label,x+5,y+4,ACCENT);
        }
    }
}
