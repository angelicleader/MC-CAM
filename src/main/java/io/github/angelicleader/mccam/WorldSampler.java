package io.github.angelicleader.mccam;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import java.io.IOException;
import java.util.*;
import static io.github.angelicleader.mccam.Scene.*;

/** Reads only chunks already present on the client. A weak index allows the client to unload old chunks. */
final class WorldSampler {
    private final ClientLevel level;
    private final Writer sink;
    private final Map<BlockState,Character> palette=new IdentityHashMap<>();
    private final Set<LevelChunk> visited=Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<String,String> skins=new HashMap<>();
    private final List<Cell> offsets=new ArrayList<>();
    private int index,oldX=Integer.MIN_VALUE,oldZ;
    private long lastSkin = -2000;

    WorldSampler(ClientLevel level, Writer sink, int radius) {
        this.level=level; this.sink=sink;
        for(int x=-radius;x<=radius;x++) for(int z=-radius;z<=radius;z++) offsets.add(new Cell(x,0,z));
        offsets.sort(Comparator.comparingInt(c -> c.x()*c.x()+c.z()*c.z()));
    }
    private char encode(BlockState state) throws IOException {
        if(state.isAir()) return 0;
        Character id=palette.get(state);
        if(id!=null) return id;
        if(palette.size()>=65535) throw new IOException("Слишком много уникальных состояний блоков");
        char value=(char)(palette.size()+1);
        palette.put(state,value); sink.palette(state.toString());
        return value;
    }
    void changed(long ms,LevelChunk chunk, BlockPos pos,BlockState value) throws IOException {
        if(visited.contains(chunk)) sink.change(ms,new Cell(pos.getX(),pos.getY(),pos.getZ()),encode(value));
    }
    void scan(long ms,BlockPos pos) throws IOException {
        int cx=pos.getX()>>4,cz=pos.getZ()>>4;
        if(cx!=oldX || cz!=oldZ){ oldX=cx;oldZ=cz;index=0; }
        long deadline=System.nanoTime()+3_500_000;
        for(int n=0;n<Math.min(96,offsets.size());n++) {
            Cell off=offsets.get(index);
            index=(index+1)%offsets.size();
            int x=cx+off.x(),z=cz+off.z();
            LevelChunk chunk=level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false);
            if(chunk==null || !visited.add(chunk)) continue;
            for(int s=0;s<chunk.getSections().length;s++) {
                var section=chunk.getSection(s);
                if(section.hasOnlyAir()) continue;
                char[] data=new char[4096];
                for(int i=0;i<4096;i++) data[i]=encode(section.getBlockState(i&15,i>>8,(i>>4)&15));
                sink.section(ms,new Cell(x,chunk.getSectionYFromSectionIndex(s),z),data);
            }
            if(System.nanoTime()>=deadline) break;
        }
    }
    private Actor actor(AbstractClientPlayer p,long ms) throws IOException {
        String name=p.getName().getString();
        if(ms-lastSkin>=1500 || !skins.containsKey(name)) {
            var id=Assets.skin(p);
            if(!id.toString().equals(skins.get(name))) {
                Skin skin=Assets.readSkin(p,id);
                if(skin!=null) { sink.skin(name,skin); skins.put(name,id.toString()); }
            }
        }
        return new Actor(name,p.getX(),p.getEyeY(),p.getZ(),p.getYRot(),p.getXRot(),p.yBodyRot,p.isCrouching());
    }
    void track(long ms, AbstractClientPlayer local) throws IOException {
        List<Actor> list=new ArrayList<>();
        list.add(actor(local,ms));
        for(var player:level.players()) if(player!=local) list.add(actor(player,ms));
        if(ms-lastSkin>=1500) lastSkin=ms;
        sink.frame(ms,list);
    }
}
