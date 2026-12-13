package com.chronofield.mixin;

import com.chronofield.core.TemporalTickScheduler;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents pressure plates from firing instantaneously on skipped ticks inside Stasis, Rewind,
 * or Slow Dilation fields.
 */
@Mixin(BasePressurePlateBlock.class)
public abstract class BasePressurePlateBlockMixin {
    @Inject(method = "entityInside", at = @At("HEAD"), cancellable = true)
    private void chronofield$delayPressurePlateTrigger(
            BlockState state, Level level, BlockPos pos, Entity entity,
            InsideBlockEffectApplier effectApplier, boolean moved, CallbackInfo ci
    ) {
        if (level instanceof ServerLevel serverLevel
                && TemporalTickScheduler.shouldDelayInstantRedstone(serverLevel, pos)) {
            ci.cancel();
        }
    }
}
