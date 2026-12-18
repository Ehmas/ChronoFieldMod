package com.chronofield.mixin;

import com.chronofield.core.TemporalTickScheduler;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.ticks.TickPriority;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Scales scheduled block & fluid tick delays (repeaters, comparators, torches, observers,
 * pistons, buttons, pressure plates, lamps, fluids) according to the local ChronoField time scale.
 */
@Mixin(LevelAccessor.class)
public interface LevelAccessorMixin {
    @ModifyVariable(
            method = "createTick(Lnet/minecraft/core/BlockPos;Ljava/lang/Object;ILnet/minecraft/world/ticks/TickPriority;)Lnet/minecraft/world/ticks/ScheduledTick;",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private <T> int chronofield$scaleDelayWithPriority(int delay, BlockPos pos, T type, int originalDelay, TickPriority priority) {
        if ((Object) this instanceof ServerLevel serverLevel) {
            return TemporalTickScheduler.scaleScheduledTickDelay(serverLevel, pos, type, delay);
        }
        return delay;
    }

    @ModifyVariable(
            method = "createTick(Lnet/minecraft/core/BlockPos;Ljava/lang/Object;I)Lnet/minecraft/world/ticks/ScheduledTick;",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private <T> int chronofield$scaleDelay(int delay, BlockPos pos, T type, int originalDelay) {
        if ((Object) this instanceof ServerLevel serverLevel) {
            return TemporalTickScheduler.scaleScheduledTickDelay(serverLevel, pos, type, delay);
        }
        return delay;
    }
}
