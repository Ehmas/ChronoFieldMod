package com.chronofield.client.mixin;

import com.chronofield.client.render.ChronoFieldWorldRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks LevelRenderer#submitFeatures to submit ChronoField refractive shells,
 * animated boundary rings, and Phase Caliper selection boxes cleanly into MC 26.4's render pipeline.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(method = "submitFeatures", at = @At("RETURN"))
    private void chronofield$onSubmitFeatures(
            LevelRenderState renderState,
            SubmitNodeCollector submitNodeCollector,
            boolean isMainPass,
            CallbackInfo ci
    ) {
        ChronoFieldWorldRenderer.submitFieldVisuals(renderState, submitNodeCollector);
    }
}
