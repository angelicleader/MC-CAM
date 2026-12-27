package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import java.util.*;

final class Assets {
    static ResourceLocation id(String path) { return ResourceLocation.parse(path); }
    static ResourceLocation skin(AbstractClientPlayer player) { return player.getSkin().texture(); }
    static Scene.Skin readSkin(AbstractClientPlayer player,ResourceLocation path) {
        var mc=Minecraft.getInstance();
        boolean slim=player.getSkin().model().name().equals("SLIM");
        try {
            var resource=mc.getResourceManager().getResource(path);
            if(resource.isPresent()) {
                try(var stream=resource.get().open(); var image=NativeImage.read(stream)) {
                    return Models.skin(image,slim);
                }
            }
            if(mc.getTextureManager().getTexture(path) instanceof DynamicTexture texture && texture.getPixels()!=null)
                return Models.skin(texture.getPixels(),slim);
        } catch(Exception e) { McCam.LOG.debug("Skin unavailable {}",path,e); }
        return null;
    }
    static void bake(BlockState state,Models models,List<Models.Face> faces) {
        var mc=Minecraft.getInstance();
        var random=RandomSource.create(42L);
        var model=mc.getBlockRenderer().getBlockModel(state);
        for(int side=0;side<7;side++) {
            var direction=side==6?null:Direction.values()[side];
            for(var quad:model.getQuads(state,direction,random)) {
                var sprite=quad.getSprite();
                float[] vertices=new float[20];
                for(int i=0;i<4;i++) {
                    int[] data=quad.getVertices();
                    int k=i*(data.length/4);
                    for(int j=0;j<3;j++) vertices[5*i+j]=Float.intBitsToFloat(data[k+j]);
                    float u=Float.intBitsToFloat(data[k+4]),v=Float.intBitsToFloat(data[k+5]);
                    vertices[5*i+3]=(u-sprite.getU0())/(sprite.getU1()-sprite.getU0());
                    vertices[5*i+4]=(v-sprite.getV0())/(sprite.getV1()-sprite.getV0());
                }
                faces.add(new Models.Face(side,quad.getDirection().ordinal(),vertices,
                        models.texture(sprite),quad.getTintIndex()>=0));
            }
        }
    }
}
