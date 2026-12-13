package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldManager;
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

    // Stack size to hand back after placing into a loop that is being overdubbed, or -1
    @Unique
    private int chronofield$virtualStackSize = -1;

    @Inject(method = "place", at = @At("HEAD"), cancellable = true)
    private void chronofield$beforePlace(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (context.getLevel() instanceof ServerLevel level) {
            chronofield$stateBeforePlace = level.getBlockState(context.getClickedPos());
            if (context.getPlayer() instanceof ServerPlayer player) {
                ChronoFieldManager manager = ChronoFieldManager.get(level);
                if (manager.isOverwrittenByLoop(context.getClickedPos())) {
                    // The client already took the item out of its hand: tell it otherwise
                    player.containerMenu.sendAllDataToRemote();
                    cir.setReturnValue(InteractionResult.FAIL);
                    return;
                }
                chronofield$virtualStackSize = !player.getAbilities().instabuild && manager.isOverdubbedAt(context.getClickedPos())
                        ? context.getItemInHand().getCount()
                        : -1;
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
        if (context.getPlayer() instanceof ServerPlayer player) {
            BlockActionCapture.end();
            if (chronofield$virtualStackSize >= 0 && cir.getReturnValue().consumesAction()) {
                context.getItemInHand().setCount(chronofield$virtualStackSize);
                player.containerMenu.sendAllDataToRemote();
            }
            chronofield$virtualStackSize = -1;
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
        // Wall torches, wall signs... are a different block that still belongs to the item
        if (after.is(self.getBlock()) || after.getBlock().asItem() == self) {
            TemporalTickScheduler.onPlayerPlaceBlock(level, pos, before, after, self);
        }
    }
}
