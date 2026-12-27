package io.github.angelicleader.mccam;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import java.util.*;

final class Assets {
    static Identifier id(String path) { return Identifier.parse(path); }
    static Identifier skin(AbstractClientPlayer player) { return player.getSkin().body().texturePath(); }
    static Scene.Skin readSkin(AbstractClientPlayer player,Identifier path) {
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
        var model=mc.getModelManager().getBlockStateModelSet().get(state);
        var parts=new ArrayList<BlockStateModelPart>();
        model.collectParts(random,parts);
        for(var part:parts) for(int side=0;side<7;side++) {
            var direction=side==6?null:Direction.values()[side];
            for(var quad:part.getQuads(direction)) {
                var sprite=quad.materialInfo().sprite();
                float[] vertices=new float[20];
                for(int i=0;i<4;i++) {
                    var p=quad.position(i);
                    vertices[5*i]=p.x(); vertices[5*i+1]=p.y(); vertices[5*i+2]=p.z();
                    float u=UVPair.unpackU(quad.packedUV(i)),v=UVPair.unpackV(quad.packedUV(i));
                    vertices[5*i+3]=(u-sprite.getU0())/(sprite.getU1()-sprite.getU0());
                    vertices[5*i+4]=(v-sprite.getV0())/(sprite.getV1()-sprite.getV0());
                }
                faces.add(new Models.Face(side,quad.direction().ordinal(),vertices,
                        models.texture(sprite),quad.materialInfo().tintIndex()>=0));
            }
        }
    }
}
