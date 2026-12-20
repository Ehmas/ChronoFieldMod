package com.chronofield.client.render;

import com.chronofield.entity.ChronophageEntity;
import com.chronofield.registry.ModRegistry;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.EyesLayer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;

/**
 * Renders the Chronophage at true 1:1 Enderman scale (~2.9 blocks tall) with an emissive
 * overlay layer for its glowing chest hourglass core and wrist shackle runes.
 */
public class ChronophageRenderer extends MobRenderer<ChronophageEntity, ChronophageRenderer.ChronophageRenderState, ChronophageModel> {
    private static final Identifier TEXTURE = ModRegistry.id("textures/entity/chronophage.png");
    private static final Identifier EMISSIVE_TEXTURE = ModRegistry.id("textures/entity/chronophage_emissive.png");

    public static class ChronophageRenderState extends LivingEntityRenderState {
        public float swingAnim;
        public boolean frozenInStasis;
    }

    public ChronophageRenderer(EntityRendererProvider.Context context) {
        super(context, new ChronophageModel(context.bakeLayer(ChronophageModel.LAYER)), 0.65f);
        this.addLayer(new EyesLayer<>(this) {
            private static final RenderType EMISSIVE = RenderTypes.eyes(EMISSIVE_TEXTURE);

            @Override
            public RenderType renderType() {
                return EMISSIVE;
            }
        });
    }

    @Override
    public Identifier getTextureLocation(ChronophageRenderState state) {
        return TEXTURE;
    }

    @Override
    public ChronophageRenderState createRenderState() {
        return new ChronophageRenderState();
    }

    @Override
    public void extractRenderState(ChronophageEntity entity, ChronophageRenderState state, float partialTick) {
        super.extractRenderState(entity, state, partialTick);
        state.frozenInStasis = entity.isFrozenInStasis();
        state.swingAnim = state.frozenInStasis ? 0.0f : entity.getSwingAnimation(partialTick);
        if (state.frozenInStasis) {
            state.walkAnimationSpeed = 0.0f;
        }
    }
}
