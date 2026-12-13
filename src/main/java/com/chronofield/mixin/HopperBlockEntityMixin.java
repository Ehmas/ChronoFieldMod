package com.chronofield.mixin;

import com.chronofield.core.TemporalTickScheduler;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Items sucked up by hoppers are recorded like picked up ones, so that a rewind cannot copy them. */
@Mixin(HopperBlockEntity.class)
public abstract class HopperBlockEntityMixin {
    @Unique
    private static ItemStack chronofield$beforeSuck = ItemStack.EMPTY;

    @Inject(
            method = "addItem(Lnet/minecraft/world/Container;Lnet/minecraft/world/entity/item/ItemEntity;)Z",
            at = @At("HEAD")
    )
    private static void chronofield$beforeSuck(Container container, ItemEntity entity, CallbackInfoReturnable<Boolean> cir) {
        chronofield$beforeSuck = entity.getItem().copy();
    }

    @Inject(
            method = "addItem(Lnet/minecraft/world/Container;Lnet/minecraft/world/entity/item/ItemEntity;)Z",
            at = @At("RETURN")
    )
    private static void chronofield$afterSuck(Container container, ItemEntity entity, CallbackInfoReturnable<Boolean> cir) {
        ItemStack before = chronofield$beforeSuck;
        chronofield$beforeSuck = ItemStack.EMPTY;
        if (before.isEmpty() || !(entity.level() instanceof ServerLevel level)) return;
        int left = entity.isRemoved() || entity.getItem().isEmpty() ? 0 : entity.getItem().getCount();
        int taken = before.getCount() - left;
        if (taken <= 0) return;
        if (container instanceof BlockEntity blockEntity) {
            TemporalTickScheduler.onItemEntityPickedUp(
                    level, entity, null, blockEntity.getBlockPos(), before.copyWithCount(taken));
        } else {
            TemporalTickScheduler.onEntityConsumed(level, entity);
        }
    }
}
