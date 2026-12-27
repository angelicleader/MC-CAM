package io.github.angelicleader.mccam;

import java.util.ArrayList;
import java.util.List;

/** Articulated player with separate head/body yaw, crouch, slim arms and the second skin layer. */
final class Avatar {
    private final Scene.Skin skin;
    private final boolean highlight;
    private final List<Part> parts=new ArrayList<>(12);
    private final Scene.Actor actor;
    private final double cs,sn;
    private double nearest;
    private int color;

    Avatar(Scene.Actor a,Scene.Skin skin,double stride,boolean highlight) {
        this.actor=a; this.skin=skin; this.highlight=highlight;
        sn=Math.sin(Math.toRadians(a.body()));cs=Math.cos(Math.toRadians(a.body()));
        int arm=skin!=null && skin.slim()?3:4;
        double drop=a.crouch()?2:0;
        add(0,0,0,8,8,8,a.yaw(),Math.toRadians(a.pitch()),0,0,32,0,0xe5b78c);
        add(0,-10,-drop,8,12,4,a.body(),a.crouch()?.36:0,16,16,16,32,0x218e96);
        double offset=4+arm*.5;
        add(-offset,-10,-drop,arm,12,4,a.body(),stride,40,16,40,32,0x39acac);
        add(offset,-10,-drop,arm,12,4,a.body(),-stride,32,48,48,48,0x39acac);
        add(-2,-22+drop,-drop*1.6,4,12,4,a.body(),-stride,0,16,0,32,0x344c91);
        add(2,-22+drop,-drop*1.6,4,12,4,a.body(),stride,16,48,0,48,0x344c91);
    }
    private void add(double x,double y,double z,int w,int h,int d,float yaw,double angle,
                     int u,int v,int u2,int v2,int fallback) {
        if(Math.abs(x)>0) { z-=Math.sin(angle)*5; y+=5*(1-Math.cos(angle)); }
        double px=actor.x()+(x*cs-z*sn)/16,py=actor.y()+y/16,pz=actor.z()+(x*sn+z*cs)/16;
        parts.add(new Part(px,py,pz,w,h,d,yaw,angle,u,v,0,fallback));
        if(skin!=null) parts.add(new Part(px,py,pz,w,h,d,yaw,angle,u2,v2,h==8?.48:.24,0));
    }
    void trace(Viewport view,int pixel,double dx,double dy,double dz) {
        nearest=highlight?Double.MAX_VALUE:view.depth[pixel];
        color=0;
        for(var part:parts) part.trace(view,dx,dy,dz);
        if(color==0) return;
        if(highlight) {
            view.pixels[pixel]=Viewport.blend(view.pixels[pixel],0x41ffe1,nearest<view.depth[pixel]?.86:.4);
        } else {
            view.depth[pixel]=(float)nearest;
            view.pixels[pixel]=color;
        }
    }

    private final class Part {
        final double x,y,z,c,s,cp,sp,rx,ry,rz;
        final int w,h,d,u,v,base;
        Part(double x,double y,double z,int w,int h,int d,float yaw,double angle,int u,int v,double pad,int base) {
            this.x=x;this.y=y;this.z=z;this.w=w;this.h=h;this.d=d;this.u=u;this.v=v;this.base=base;
            rx=(w*.5+pad)/16;ry=(h*.5+pad)/16;rz=(d*.5+pad)/16;
            c=Math.cos(Math.toRadians(yaw));s=Math.sin(Math.toRadians(yaw));
            cp=Math.cos(angle);sp=Math.sin(angle);
        }
        void trace(Viewport view,double dx,double dy,double dz) {
            double xx=view.x-x,yy=view.y-y,zz=view.z-z;
            double px=xx*c+zz*s,pz=zz*c-xx*s,py=yy*cp+pz*sp;
            pz=pz*cp-yy*sp;
            double vx=dx*c+dz*s,vz=dz*c-dx*s,vy=dy*cp+vz*sp;
            vz=vz*cp-dy*sp;
            double ax=(-rx-px)/vx,bx=(rx-px)/vx,ay=(-ry-py)/vy,by=(ry-py)/vy,
                    az=(-rz-pz)/vz,bz=(rz-pz)/vz;
            double tx=Math.min(ax,bx),ty=Math.min(ay,by),tz=Math.min(az,bz);
            double t=Math.max(tx,Math.max(ty,tz));
            if(!(t>.02 && t<nearest) || t>Math.min(Math.max(ax,bx),Math.min(Math.max(ay,by),Math.max(az,bz)))) return;
            double a=.5+(px+vx*t)/(2*rx),b=.5-(py+vy*t)/(2*ry),q=.5+(pz+vz*t)/(2*rz);
            int i,j;
            if(t==tz) { i=u+d+(vz>0?w+d:0)+coord(vz>0?1-a:a,w); j=v+d+coord(b,h); }
            else if(t==tx) { i=u+(vx<0?d+w:0)+coord(vx>0?q:1-q,d); j=v+d+coord(b,h); }
            else { i=u+d+(vy>0?w:0)+coord(a,w);j=v+coord(q,d); }
            int pixel=skin==null?0xff000000|base:skin.pixels()[(j&63)*64+(i&63)];
            if((pixel>>>24)<64) return;
            nearest=t; color=Viewport.shade(pixel,t==ty?1:t==tx?.75:.94);
        }
        int coord(double a,int length) { return Math.clamp((int)(a*length),0,length-1); }
    }
}
