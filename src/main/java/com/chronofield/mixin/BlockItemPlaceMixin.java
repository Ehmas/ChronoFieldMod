package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TemporalTickScheduler;
import com.chronofield.watch.BlockActionCapture;
import net.minecraft.world.item.ItemStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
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
    @Unique
    private record PendingPlace(BlockState before, ItemStack virtualRestore) {}

    @Unique
    private static final ThreadLocal<PendingPlace> CHRONOFIELD$PENDING_PLACE = new ThreadLocal<>();

    @Inject(method = "place", at = @At("HEAD"), cancellable = true)
    private void chronofield$beforePlace(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (context.getLevel() instanceof ServerLevel level) {
            BlockPos clicked = context.getClickedPos();
            ItemStack virtualRestore = ItemStack.EMPTY;
            if (context.getPlayer() instanceof ServerPlayer player) {
                ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
                if (manager != null && manager.hasAnyFields()) {
                    if (manager.isOverwrittenByLoop(clicked)) {
                        // The client already took the item out of its hand: tell it otherwise
                        player.containerMenu.sendAllDataToRemote();
                        cir.setReturnValue(InteractionResult.FAIL);
                        return;
                    }
                    if (!player.getAbilities().instabuild && manager.isOverdubbedAt(clicked)) {
                        var block = ((BlockItem) (Object) this).getBlock();
                        if (block.defaultBlockState().is(com.chronofield.core.ChronoFieldTags.IMMUNE_BLOCKS)
                                || block instanceof net.minecraft.world.level.block.FallingBlock
                                || block instanceof net.minecraft.world.level.block.DoublePlantBlock
                                || block instanceof net.minecraft.world.level.block.DoorBlock
                                || block instanceof net.minecraft.world.level.block.BedBlock) {
                            player.containerMenu.sendAllDataToRemote();
                            cir.setReturnValue(InteractionResult.FAIL);
                            return;
                        }
                        virtualRestore = context.getItemInHand().copy();
                    }
                }
                // Never refund virtually-restored overdub placements into Pocket Watch or overlapping ChronoFields!
                ItemStack refund = (player.getAbilities().instabuild || !virtualRestore.isEmpty())
                        ? ItemStack.EMPTY
                        : context.getItemInHand().copyWithCount(1);
                BlockActionCapture.begin(player, refund);
                if (!refund.isEmpty() && !refund.has(DataComponents.CONTAINER) && !refund.has(DataComponents.BLOCK_ENTITY_DATA)) {
                    TemporalTickScheduler.beginPlayerBlockPlacement(player.getUUID(), clicked, refund);
                }
            }
            CHRONOFIELD$PENDING_PLACE.set(new PendingPlace(level.getBlockState(clicked), virtualRestore));
        }
    }

    @Inject(method = "place", at = @At("RETURN"))
    private void chronofield$afterPlace(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
        if (!(context.getLevel() instanceof ServerLevel level)) return;
        PendingPlace pending = CHRONOFIELD$PENDING_PLACE.get();
        CHRONOFIELD$PENDING_PLACE.remove();
        if (context.getPlayer() instanceof ServerPlayer player) {
            TemporalTickScheduler.endPlayerBlockPlacement();
            BlockActionCapture.end();
            if (pending != null && !pending.virtualRestore().isEmpty() && cir.getReturnValue().consumesAction()) {
                ItemStack inHand = context.getItemInHand();
                if (inHand.isEmpty()) {
                    player.setItemInHand(context.getHand(), pending.virtualRestore());
                } else {
                    inHand.setCount(pending.virtualRestore().getCount());
                }
                player.containerMenu.sendAllDataToRemote();
            }
        }
        if (pending == null || pending.before() == null || !cir.getReturnValue().consumesAction()
                || !(context.getPlayer() instanceof ServerPlayer)) {
            return;
        }
        BlockPos pos = context.getClickedPos();
        BlockState after = level.getBlockState(pos);
        BlockItem self = (BlockItem) (Object) this;
        // Wall torches, wall signs... are a different block that still belongs to the item
        if (after.is(self.getBlock()) || after.getBlock().asItem() == self) {
            TemporalTickScheduler.onPlayerPlaceBlock(level, (ServerPlayer) context.getPlayer(), pos, pending.before(), after, self);
        }
    }
}
