package com.chronofield.client.render;

import com.chronofield.ChronoFieldMod;
import com.chronofield.entity.ChronophageEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.monster.endermite.EndermiteModel;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;

/** A Chronophage is an endermite-shaped bug, larger and in its own colours. */
public class ChronophageRenderer extends MobRenderer<ChronophageEntity, LivingEntityRenderState, EndermiteModel> {
    private static final Identifier TEXTURE = Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "textures/entity/chronophage.png");
    private static final float SCALE = 1.6f;

    public ChronophageRenderer(EntityRendererProvider.Context context) {
        super(context, new EndermiteModel(context.bakeLayer(ModelLayers.ENDERMITE)), 0.45f);
    }

    @Override
    protected float getFlipDegrees() {
        return 180.0f;
    }

    @Override
    protected void scale(LivingEntityRenderState state, PoseStack poseStack) {
        poseStack.scale(SCALE, SCALE, SCALE);
    }

    @Override
    public Identifier getTextureLocation(LivingEntityRenderState state) {
        return TEXTURE;
    }

    @Override
    public LivingEntityRenderState createRenderState() {
        return new LivingEntityRenderState();
    }
}
