package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.angelicleader.mccam.mixin.SpriteAccess;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import java.util.*;

final class Models {
    record Texture(int w,int h,int[] pixels) {
        int sample(double u,double v) {
            return pixels[Math.clamp((int)(v*h),0,h-1)*w+Math.clamp((int)(u*w),0,w-1)];
        }
    }
    /** Precomputed dual basis maps world-space hits to a baked quad's texture coordinates. */
    static final class Face {
        final int side,normal;
        final double x,y,z,nx,ny,nz,ax,ay,az,bx,by,bz,u,v,ua,va,ub,vb;
        final Texture texture;
        final boolean tint;
        Face(int side,int normal,float[] p,Texture texture,boolean tint) {
            this.side=side; this.normal=normal; this.texture=texture; this.tint=tint;
            x=p[0];y=p[1];z=p[2];u=p[3];v=p[4];
            double ix=p[5]-x,iy=p[6]-y,iz=p[7]-z,jx=p[15]-x,jy=p[16]-y,jz=p[17]-z;
            nx=iy*jz-iz*jy; ny=iz*jx-ix*jz; nz=ix*jy-iy*jx;
            double scale=1/Math.max(1e-14,nx*nx+ny*ny+nz*nz);
            ax=(jy*nz-jz*ny)*scale; ay=(jz*nx-jx*nz)*scale; az=(jx*ny-jy*nx)*scale;
            bx=(ny*iz-nz*iy)*scale; by=(nz*ix-nx*iz)*scale; bz=(nx*iy-ny*ix)*scale;
            ua=p[8]-u; va=p[9]-v; ub=p[18]-u; vb=p[19]-v;
        }
    }
    record Material(String name,Face[] faces,int color,int glow,boolean solid,boolean water) {}
    record Choice(String name,String id,String state) {}
    final List<Choice> choices=new ArrayList<>();
    private final Map<String,BlockState> states=new HashMap<>();
    private final Map<String,Integer> ids=new HashMap<>();
    private final Map<String,Texture> textures=new HashMap<>();
    final Material[] items=new Material[65536];
    private int count=1;
    Models() {}
    Models(Scene scene,Project project) {
        var needed=new HashSet<>(scene.palette);
        needed.addAll(project.modifications.values());
        for(var block:BuiltInRegistries.BLOCK) {
            var def=block.defaultBlockState();
            if(def.isAir()) continue;
            String id=BuiltInRegistries.BLOCK.getKey(block).toString();
            String name=block.getName().getString();
            choices.add(new Choice(name,id,def.toString()));
            states.put(def.toString(),def);
            for(BlockState state:block.getStateDefinition().getPossibleStates())
                if(needed.contains(state.toString())) states.put(state.toString(),state);
        }
        choices.sort(Comparator.comparing(Choice::name));
        ids.put("air",0);
        for(int i=1;i<scene.palette.size();i++) resolve(scene.palette.get(i));
        for(String state:project.modifications.values()) resolve(state);
        resolve(project.brush);
    }
    static Scene.Skin skin(NativeImage img,boolean slim) {
        int[] pixels=new int[4096];
        for(int i=0;i<4096;i++) pixels[i]=img.getPixel((i%64)*img.getWidth()/64,(i/64)*img.getHeight()/64);
        return new Scene.Skin(slim,pixels);
    }
    Texture texture(TextureAtlasSprite sprite) {
        var src=sprite.contents();
        return textures.computeIfAbsent(src.name().toString(),k->{
            var source=((SpriteAccess)(Object)src).mccamImage();
            int w=Math.min(src.width(),64),h=Math.min(src.height(),64);
            int[] pixels=new int[w*h];
            for(int j=0;j<h;j++) for(int i=0;i<w;i++)
                pixels[j*w+i]=source.getPixel(i*src.width()/w,j*src.height()/h);
            return new Texture(w,h,pixels);
        });
    }
    int resolve(String key) {
        Integer old=ids.get(key);
        if(old!=null) return old;
        if(count>=items.length) return 0;
        int id=count++;
        ids.put(key,id);
        BlockState state=states.get(key);
        if(state==null) {
            int color=0x9ea6ad;
            if(key.startsWith("legacy:")) color=MapColor.byId(Integer.parseInt(key.substring(7))).col;
            items[id]=new Material(key,new Face[0],color,0,true,false);
            return id;
        }
        var faces=new ArrayList<Face>();
        try { Assets.bake(state,this,faces); }
        catch(RuntimeException ex) { McCam.LOG.debug("Model unavailable {}",key,ex); }
        int tint=key.contains("leaves")?0x79ad50:key.contains("redstone")?0xd1422c:
                key.contains("water")?0x3977c6:key.contains("lava")?0xff7010:0x91bd59;
        if(faces.isEmpty() && !key.contains("water") && !key.contains("lava")) {
            try { tint=state.getMapColor(net.minecraft.world.level.EmptyBlockGetter.INSTANCE,
                        net.minecraft.core.BlockPos.ZERO).col; } catch(Exception ignored) { tint=0x937557; }
        }
        items[id]=new Material(state.getBlock().getName().getString(),faces.toArray(Face[]::new),
                tint,state.getLightEmission(),state.isSolidRender(),key.startsWith("Block{minecraft:water}"));
        return id;
    }
}
