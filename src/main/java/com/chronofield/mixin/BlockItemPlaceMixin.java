package com.chronofield.mixin;

import com.chronofield.core.TemporalTickScheduler;
import com.chronofield.watch.BlockActionCapture;
import net.minecraft.world.item.ItemStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Reports successful player block placements to Ghost Worker recordings.
 */
@Mixin(BlockItem.class)
public abstract class BlockItemPlaceMixin {
    // Only ever written from the server thread (client-side calls return early)
    @Unique
    private BlockState chronofield$stateBeforePlace;

    @Inject(method = "place", at = @At("HEAD"))
    private void chronofield$beforePlace(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (context.getLevel() instanceof ServerLevel level) {
            chronofield$stateBeforePlace = level.getBlockState(context.getClickedPos());
            if (context.getPlayer() instanceof ServerPlayer player) {
                ItemStack refund = player.getAbilities().instabuild
                        ? ItemStack.EMPTY
                        : context.getItemInHand().copyWithCount(1);
                BlockActionCapture.begin(player, refund);
            }
        }
    }

    @Inject(method = "place", at = @At("RETURN"))
    private void chronofield$afterPlace(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (!(context.getLevel() instanceof ServerLevel level)) return;
        if (context.getPlayer() instanceof ServerPlayer) {
            BlockActionCapture.end();
        }
        BlockState before = chronofield$stateBeforePlace;
        chronofield$stateBeforePlace = null;
        if (before == null || !cir.getReturnValue().consumesAction()
                || !(context.getPlayer() instanceof ServerPlayer)) {
            return;
        }
        BlockPos pos = context.getClickedPos();
        BlockState after = level.getBlockState(pos);
        BlockItem self = (BlockItem) (Object) this;
        if (after.is(self.getBlock())) {
            TemporalTickScheduler.onPlayerPlaceBlock(level, pos, before, after, self);
        }
    }
}
