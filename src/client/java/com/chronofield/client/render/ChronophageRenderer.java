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
import net.minecraft.util.Mth;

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
        if (entity.isFrozenInStasis()) {
            super.extractRenderState(entity, state, 0.0f);
            if (!entity.clientHasCapturedFrozenPose) {
                if (entity.clientHasRenderedUnfrozen) {
                    entity.clientFrozenAge = entity.clientLastAge;
                    entity.clientFrozenWalkPos = entity.clientLastWalkPos;
                    entity.clientFrozenWalkSpeed = entity.clientLastWalkSpeed;
                    entity.clientFrozenSwing = entity.clientLastSwing;
                    entity.clientFrozenBodyRot = entity.clientLastBodyRot;
                    entity.clientFrozenHeadRot = entity.clientLastHeadRot;
                    entity.clientFrozenXRot = entity.clientLastXRot;
                } else {
                    entity.clientFrozenAge = entity.getFrozenAge();
                    entity.clientFrozenWalkPos = entity.getFrozenWalkPos();
                    entity.clientFrozenWalkSpeed = entity.getFrozenWalkSpeed();
                    entity.clientFrozenSwing = entity.getFrozenSwing();
                    entity.clientFrozenBodyRot = entity.yBodyRot;
                    entity.clientFrozenHeadRot = entity.yHeadRot;
                    entity.clientFrozenXRot = entity.getXRot();
                }
                entity.clientHasCapturedFrozenPose = true;
            }
            state.frozenInStasis = true;
            state.ageInTicks = entity.clientFrozenAge;
            state.walkAnimationPos = entity.clientFrozenWalkPos;
            state.walkAnimationSpeed = entity.clientFrozenWalkSpeed;
            state.swingAnim = entity.clientFrozenSwing;
            state.bodyRot = entity.clientFrozenBodyRot;
            state.yRot = Mth.wrapDegrees(entity.clientFrozenHeadRot - entity.clientFrozenBodyRot);
            state.xRot = entity.clientFrozenXRot;
            return;
        }

        super.extractRenderState(entity, state, partialTick);
        state.frozenInStasis = false;
        state.swingAnim = entity.getSwingAnimation(partialTick);
        entity.clientHasRenderedUnfrozen = true;
        entity.clientHasCapturedFrozenPose = false;
        entity.clientLastAge = state.ageInTicks;
        entity.clientLastWalkPos = state.walkAnimationPos;
        entity.clientLastWalkSpeed = state.walkAnimationSpeed;
        entity.clientLastSwing = state.swingAnim;
        entity.clientLastBodyRot = state.bodyRot;
        entity.clientLastHeadRot = state.bodyRot + state.yRot;
        entity.clientLastXRot = state.xRot;
    }
}
