package io.github.angelicleader.mccam;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import static io.github.angelicleader.mccam.Scene.*;
import static io.github.angelicleader.mccam.Project.*;

/** Textured ray traversal over recorded chunk sections, with geometry from the active resource pack. */
final class Viewport {
    record Hit(Cell cell, Cell adjacent, int id) {}
    record Point(int x,int y,double distance) {}
    private static final ForkJoinPool RENDER=new ForkJoinPool(Math.clamp(Runtime.getRuntime().availableProcessors()-1,1,6));
    private static final int GRID=19, FAR=128;
    private static final float[] LIGHT={.52f,1f,.77f,.84f,.72f,.89f};
    private final char[][] grid=new char[GRID*GRID*GRID][];
    private int ox,oy,oz;
    final Scene scene;
    final Project project;
    final Models models;
    final int w,h;
    final int[] pixels;
    final float[] depth;
    List<Actor> actors;
    double x,y,z;
    float yaw,pitch;
    int fov;
    private double sy,cy,sp,cp,focal,light,sunX,sunY;
    private int horizon,zenith;
    private long clock;
    private final Map<Cell,char[]> modified=new HashMap<>();
    private boolean refresh=true;

    Viewport(Scene scene,Project project,Models models,int width,int height) {
        this.scene=scene;this.project=project;this.models=models;
        w=width; h=height; pixels=new int[w*h]; depth=new float[w*h];
        actors=scene.actors(0);
        fov=project.fov;
        follow(actors.getFirst());
        if(project.camera!=null && !project.follow) set(project.camera);
    }
    void invalidate() { refresh=true; }
    private void updateGrid() {
        int a=((int)Math.floor(x)>>4)-9,b=((int)Math.floor(y)>>4)-9,c=((int)Math.floor(z)>>4)-9;
        if(!refresh && a==ox && b==oy && c==oz && scene.dirty.isEmpty()) return;
        ox=a;oy=b;oz=c; refresh=false;
        modified.clear(); scene.dirty.clear();
        for(var e:project.modifications.entrySet()) {
            Cell pos=e.getKey();
            char[] section=modified.computeIfAbsent(pos.section(),k->{
                char[] original=scene.map.get(k);
                return original==null?new char[4096]:original.clone();
            });
            section[pos.index()]=(char)models.resolve(e.getValue());
        }
        for(int i=0;i<grid.length;i++) {
            Cell k=new Cell(ox+i%GRID,oy+i/(GRID*GRID),oz+i/GRID%GRID);
            grid[i]=modified.getOrDefault(k,scene.map.get(k));
        }
    }
    private char[] section(int bx,int by,int bz) {
        int i=(bx>>4)-ox,j=(by>>4)-oy,k=(bz>>4)-oz;
        if((i|j|k)<0 || i>=GRID || j>=GRID || k>=GRID) return null;
        return grid[i+(k+j*GRID)*GRID];
    }
    private int block(int bx,int by,int bz) {
        char[] sec=section(bx,by,bz);
        return sec==null?0:sec[(bx&15)|((bz&15)<<4)|((by&15)<<8)];
    }
    private void follow(Actor a) { x=a.x();y=a.y();z=a.z();yaw=a.yaw();pitch=a.pitch(); }
    void set(Key k) { x=k.x();y=k.y();z=k.z();yaw=k.yaw();pitch=k.pitch();fov=k.fov(); }
    Key key(long ms) { return new Key(ms,x,y,z,yaw,pitch,fov); }
    void move(double forward,double right,double up,double turn,double tilt) {
        project.follow=false;project.path=false;
        yaw+=turn;pitch=Math.clamp(pitch+(float)tilt,-89.9f,89.9f);
        double a=Math.toRadians(yaw);
        x-=forward*Math.sin(a)+right*Math.cos(a);
        z+=forward*Math.cos(a)-right*Math.sin(a); y+=up;
    }
    /** Search around the tracked player instead of sending the camera through a wall. */
    void orbit() {
        updateGrid();
        project.follow=false;project.path=false;
        Actor target=actors.stream().filter(a->a.name().equals(project.actor)).findFirst().orElse(actors.getFirst());
        double tx=target.x(),ty=target.y()-.68,tz=target.z(),best=-Double.MAX_VALUE;
        Key choice=key(clock);
        for(double dist:new double[]{2.85,3.8,2.1,1.35}) for(int turn=0;turn<16;turn++) {
            float heading=target.body()+155+turn*22.5f;
            double a=Math.toRadians(heading),dx=Math.sin(a)*dist,dz=-Math.cos(a)*dist;
            for(double dy:new double[]{.65,1.55,.05,2.9}) {
                double score=-Math.abs(dist-2.85)*1.6-Math.abs(dy-.65)*1.8-Math.min(turn,16-turn)*.22;
                for(int step=1;step<=18;step++) {
                    double t=step/18.;
                    double cx=tx+dx*t,cz=tz+dz*t;
                    for(double height:new double[]{-.54,0,.68}) {
                        double cy=ty+dy*t+height*(1-t);
                        if(occupied(cx,cy,cz)) score-=height==0?18:4;
                    }
                }
                for(double i:new double[]{-.26,.26}) for(double j:new double[]{-.26,.26})
                    if(occupied(tx+dx+i,ty+dy,tz+dz+j))score-=10;
                for(double back=1;back<=10;back+=.7) {
                    if(occupied(tx-dx*back/dist,ty+.6,tz-dz*back/dist)) {score-=4/back;break;}
                }
                if(score>best) {
                    best=score;
                    choice=new Key(clock,tx+dx,ty+dy,tz+dz,heading,(float)Math.toDegrees(Math.atan2(dy,dist)),fov);
                }
            }
        }
        set(choice);
    }
    private boolean occupied(double x,double y,double z) {
        return block((int)Math.floor(x),(int)Math.floor(y),(int)Math.floor(z))!=0;
    }
    void render(long ms) {
        clock=ms; scene.seek(ms); actors=scene.actors(ms);
        fov=project.fov;
        if(project.path && !project.keys.isEmpty()) set(project.sample(ms));
        else if(project.follow) {
            for(var a:actors) if(a.name().equals(project.actor)) { follow(a); break; }
        }
        updateGrid();
        sy=Math.sin(Math.toRadians(yaw));cy=Math.cos(Math.toRadians(yaw));
        sp=Math.sin(Math.toRadians(pitch));cp=Math.cos(Math.toRadians(pitch));
        focal=h*.5/Math.tan(Math.toRadians(fov*.5));
        boolean night=project.time==3,sunset=project.time==2,rain=project.weather==2;
        horizon=night?0x293750:sunset?0xffbd83:rain?0xafbcca:0xc2e0fa;
        zenith=night?0x08102b:sunset?0x6666ae:rain?0x627588:0x508de8;
        light=(night?.40:sunset?.84:1)*(rain?.76:1);
        sunX=sunset?-.98:.48;sunY=sunset?.12:.87;
        RENDER.submit(()->IntStream.range(0,(h+7)/8).parallel().forEach(b->{
            Ray r=new Ray();
            for(int j=b*8;j<Math.min(h,b*8+8);j++) {
                for(int i=0;i<w;i++) {
                    int p=j*w+i;
                    pixels[p]=r.trace(i,j,false);
                    depth[p]=(float)r.depth;
                }
            }
        })).join();
        for(var a:actors) {
            if(project.hidden.contains(a.name()) || (project.follow && !project.path && project.actor.equals(a.name()))) continue;
            drawActor(a,ms);
        }
        if(rain) for(int i=0;i<w*h/220;i++) {
            int u=(i*827+12)%w,v=(int)((ms*h/520+i*139L)%(h-8));
            for(int j=0;j<7;j++) pixels[(v+j)*w+u]=blend(pixels[(v+j)*w+u],0xb8deff,.38);
        }
    }
    Hit pick(int u,int v) {
        Ray r=new Ray(); r.trace(u,v,true);
        return r.hit;
    }
    Point project(double px,double py,double pz) {
        double dx=px-x,dy=py-y,dz=pz-z,front=dz*cy-dx*sy,d=front*cp-dy*sp;
        if(d<=.03) return null;
        return new Point((int)(w*.5-(dx*cy+dz*sy)*focal/d),(int)(h*.5-(dy*cp+front*sp)*focal/d),d);
    }
    private int sky(double dx,double dy,double dz) {
        double inv=1/Math.sqrt(dx*dx+dy*dy+dz*dz);
        dx*=inv;dy*=inv;dz*=inv;
        int color=blend(horizon,zenith,Math.clamp(dy*1.6,0,1));
        if(dy<=.02 || project.weather==2) return color;
        if(Math.abs(dz)<.083 && Math.abs(dx-sunX)<.084 && Math.abs(dy-sunY)<.09)
            return project.time==3?0xffe6f4fa:0xfffffcdc;
        int a=(int)Math.floor((x+dx*85/dy+clock*.0005)/11),b=(int)Math.floor((z+dz*85/dy)/11);
        int noise=(a*747796405 ^ b*1597334677);
        if(dy>.11 && ((noise^(noise>>>13))&15)<3)
            return blend(color,project.time==3?0x536178:0xffffff,Math.min(.74,dy*2));
        return color;
    }
    private static int tint(int col,int tint) {
        return ((col>>16&255)*(tint>>16&255)/255)<<16 | ((col>>8&255)*(tint>>8&255)/255)<<8 | (col&255)*(tint&255)/255;
    }
    static int shade(int col,double f) {
        return 0xff000000 | (int)((col>>16&255)*f)<<16 | (int)((col>>8&255)*f)<<8 | (int)((col&255)*f);
    }
    static int blend(int a,int b,double t) {
        return 0xff000000 | ((shade(a,1-t)&0xffffff)+(shade(b,t)&0xffffff));
    }
    private final class Ray {
        double dx,dy,dz,depth;
        Hit hit;
        int trace(int u,int v,boolean picking) {
            double right=(u+.5-w*.5)/focal,up=(h*.5-v-.5)/focal;
            double front=cp+up*sp;
            dx=-sy*front-right*cy;dy=-sp+up*cp;dz=cy*front-right*sy;
            int ix=(int)Math.floor(x),iy=(int)Math.floor(y),iz=(int)Math.floor(z);
            int sx=dx>0?1:-1,sy=dy>0?1:-1,sz=dz>0?1:-1;
            double ax=1/Math.max(1e-12,Math.abs(dx)),ay=1/Math.max(1e-12,Math.abs(dy)),az=1/Math.max(1e-12,Math.abs(dz));
            double tx=ax*(sx>0?ix+1-x:x-ix),ty=ay*(sy>0?iy+1-y:y-iy),tz=az*(sz>0?iz+1-z:z-iz);
            double entry=.022;
            int side=-1;
            boolean submerged=false;
            while(entry<FAR) {
                char[] sec=section(ix,iy,iz);
                if(sec==null) {
                    double ex=tx+ax*(sx>0?15-(ix&15):ix&15);
                    double ey=ty+ay*(sy>0?15-(iy&15):iy&15);
                    double ez=tz+az*(sz>0?15-(iz&15):iz&15);
                    entry=Math.min(ex,Math.min(ey,ez));
                    if(entry>=FAR) break;
                    side=entry==ex?(sx>0?4:5):entry==ey?(sy>0?0:1):(sz>0?2:3);
                    ix=(int)Math.floor(x+dx*(entry+1e-7));
                    iy=(int)Math.floor(y+dy*(entry+1e-7));
                    iz=(int)Math.floor(z+dz*(entry+1e-7));
                    tx=ax*(sx>0?ix+1-x:x-ix);ty=ay*(sy>0?iy+1-y:y-iy);tz=az*(sz>0?iz+1-z:z-iz);
                    continue;
                }
                int id=sec[(ix&15)|((iz&15)<<4)|((iy&15)<<8)];
                if(id!=0) {
                    var mat=models.items[id];
                    int rgb=0,normal=side;
                    double near=Double.POSITIVE_INFINITY;
                    if(mat.faces().length==0) {
                        if(mat.water() && !picking) submerged=true;
                        else if(side>=0) { rgb=mat.color();near=entry; }
                    } else {
                        double rx=ix-x,ry=iy-y,rz=iz-z;
                        for(var face:mat.faces()) {
                            if(face.side!=6 && face.side!=side && mat.solid()) continue;
                            double denom=dx*face.nx+dy*face.ny+dz*face.nz;
                            if(Math.abs(denom)<1e-10) continue;
                            double t=((rx+face.x)*face.nx+(ry+face.y)*face.ny+(rz+face.z)*face.nz)/denom;
                            if(t<entry-.00001 || t>near+.000001) continue;
                            double a=dx*t-rx-face.x,b=dy*t-ry-face.y,c=dz*t-rz-face.z;
                            double s=a*face.ax+b*face.ay+c*face.az;
                            if(s<-.00001 || s>1.00001) continue;
                            double q=a*face.bx+b*face.by+c*face.bz;
                            if(q<-.00001 || q>1.00001) continue;
                            int pixel=face.texture.sample(face.u+s*face.ua+q*face.ub,face.v+s*face.va+q*face.vb);
                            if((pixel>>>24)<64) continue;
                            rgb=face.tint?tint(pixel,mat.color()):pixel;
                            near=t; normal=face.normal;
                        }
                    }
                    if(near<Double.POSITIVE_INFINITY) {
                        depth=near;
                        int nx=normal==4?-1:normal==5?1:0,ny=normal==0?-1:normal==1?1:0,nz=normal==2?-1:normal==3?1:0;
                        if(picking) {
                            Cell pos=new Cell(ix,iy,iz);
                            hit=new Hit(pos,pos.offset(nx,ny,nz),id);
                        }
                        double lighting=LIGHT[normal]*light;
                        if(near<48) {
                            double hx=x+dx*near-ix,hy=y+dy*near-iy,hz=z+dz*near-iz;
                            int bx=ix+nx,by=iy+ny,bz=iz+nz;
                            if(nx==0) lighting*=ao(hx,bx,by,bz,1,0,0);
                            if(ny==0) lighting*=ao(hy,bx,by,bz,0,1,0);
                            if(nz==0) lighting*=ao(hz,bx,by,bz,0,0,1);
                        }
                        int col=shade(rgb,Math.max(lighting,mat.glow()/15.));
                        if(submerged) col=blend(col,0x2969b4,.57);
                        return project.fog?blend(col,horizon,Math.min(.99,near*near/(FAR*FAR))):col;
                    }
                }
                if(tx<ty && tx<tz) { ix+=sx;entry=tx;tx+=ax;side=sx>0?4:5; }
                else if(ty<tz) { iy+=sy;entry=ty;ty+=ay;side=sy>0?0:1; }
                else { iz+=sz;entry=tz;tz+=az;side=sz>0?2:3; }
            }
            depth=FAR;
            return submerged?0xff387abd:sky(dx,dy,dz);
        }
        private double ao(double t,int bx,int by,int bz,int i,int j,int k) {
            if(t>.38 && t<.62) return 1;
            int s=t<.5?-1:1;
            int id=block(bx+i*s,by+j*s,bz+k*s);
            return id==0 || !models.items[id].solid()?1:1-.23*Math.clamp((Math.abs(t-.5)-.12)/.38,0,1);
        }
    }

    /** Project a soft contact shadow only onto nearby terrain visible in the depth buffer. */
    private void shadow(Actor a,Point center) {
        double foot=a.y()-(a.crouch()?1.27:1.62);
        int bx=(int)Math.floor(a.x()), bz=(int)Math.floor(a.z());
        double ground=Math.floor(foot+.04);
        int material=0;
        for(int d=0;d<3;d++,ground--) {
            material=block(bx,(int)ground-1,bz);
            if(material!=0) break;
        }
        if(material==0 || models.items[material].water() || foot-ground>1.8) return;
        Point q=project(a.x(),ground,a.z());
        if(q==null || center.distance()>64) return;
        int span=(int)Math.ceil(.72*focal/Math.max(.15,q.distance()-.65));
        double strength=.39*Math.clamp(1-(foot-ground)*.52,0,1);
        for(int j=Math.max(0,q.y()-span);j<=Math.min(h-1,q.y()+span);j++) {
            double up=(h*.5-j-.5)/focal,front=cp+up*sp;
            for(int i=Math.max(0,q.x()-span);i<=Math.min(w-1,q.x()+span);i++) {
                int index=j*w+i;
                double d=depth[index];
                if(Math.abs(y+(-sp+up*cp)*d-ground)>.045) continue;
                double right=(i+.5-w*.5)/focal;
                double u=x+(-sy*front-right*cy)*d-a.x(),v=z+(cy*front-right*sy)*d-a.z();
                double falloff=1-(u*u+v*v)/.28;
                if(falloff>0) pixels[index]=shade(pixels[index],1-strength*falloff*falloff);
            }
        }
    }

    private void drawActor(Actor a,long ms) {
        Point center=project(a.x(),a.y()-.65,a.z());
        if(center==null || center.distance()>FAR) return;
        int r=(int)Math.ceil(1.7*focal/Math.max(.15,center.distance()-.7));
        if(center.x() < -r || center.x()>=w+r || center.y() < -r || center.y()>=h+r) return;
        Skin skin=scene.skins.get(a.name());
        boolean marked=project.silhouettes.contains(a.name());
        var next=scene.actors(ms+90).stream().filter(p->p.name().equals(a.name())).findFirst().orElse(a);
        double stride=Math.min(.76,Math.hypot(next.x()-a.x(),next.z()-a.z())*2)*Math.sin(ms*.012);
        shadow(a,center);
        var body=new Avatar(a,skin,stride,marked);
        for(int j=Math.max(0,center.y()-r);j<Math.min(h,center.y()+r);j++) {
            double up=(h*.5-j-.5)/focal,front=cp+up*sp;
            for(int i=Math.max(0,center.x()-r);i<Math.min(w,center.x()+r);i++) {
                int pos=j*w+i;
                double right=(i+.5-w*.5)/focal;
                body.trace(this,pos,-sy*front-right*cy,-sp+up*cp,cy*front-right*sy);
            }
        }
    }
}
