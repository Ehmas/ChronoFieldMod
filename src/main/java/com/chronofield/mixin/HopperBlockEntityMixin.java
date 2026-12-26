package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TemporalTickScheduler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Prevents hoppers from duplicating items across Rewind or looting/swallowing items in ephemeral Loops.
 */
@Mixin(HopperBlockEntity.class)
public abstract class HopperBlockEntityMixin {
    @Unique
    private static ItemStack chronofield$beforeSuck = ItemStack.EMPTY;

    @Inject(
            method = "addItem(Lnet/minecraft/world/Container;Lnet/minecraft/world/entity/item/ItemEntity;)Z",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void chronofield$beforeSuck(Container container, ItemEntity entity, CallbackInfoReturnable<Boolean> cir) {
        chronofield$beforeSuck = ItemStack.EMPTY;
        if (!(entity.level() instanceof ServerLevel level)) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return;
        if (TemporalTickScheduler.isContainerInEphemeralLoop(level, container)) {
            cir.setReturnValue(false);
            return;
        }
        if (manager.hasRecordingFields()) {
            chronofield$beforeSuck = entity.getItem().copy();
        }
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

    @Inject(method = "tryTakeInItemFromSlot", at = @At("HEAD"), cancellable = true)
    private static void chronofield$beforeTakeFromSlot(
            Hopper hopper, Container source, int slot, Direction direction, CallbackInfoReturnable<Boolean> cir
    ) {
        ServerLevel level = TemporalTickScheduler.resolveContainerLevel(source);
        if (level == null) level = TemporalTickScheduler.resolveContainerLevel(hopper);
        if (level == null) return;
        if (TemporalTickScheduler.isContainerInEphemeralLoop(level, source)
                || TemporalTickScheduler.isContainerInEphemeralLoop(level, hopper)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "tryTakeInItemFromSlot", at = @At("RETURN"))
    private static void chronofield$afterTakeFromSlot(
            Hopper hopper, Container source, int slot, Direction direction, CallbackInfoReturnable<Boolean> cir
    ) {
        if (!cir.getReturnValue()) return;
        ServerLevel level = TemporalTickScheduler.resolveContainerLevel(source);
        if (level == null) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasRecordingFields()) return;
        TemporalTickScheduler.forEachContainerPos(source, manager::forgetHistoryAt);
    }

    @Unique
    private static final ThreadLocal<Integer> CHRONOFIELD$ADD_ITEM_BEFORE_COUNT = new ThreadLocal<>();

    /** Droppers and crafters move items through this as well: block ephemeral loops and forget history on partial/full transfers. */
    @Inject(
            method = "addItem(Lnet/minecraft/world/Container;Lnet/minecraft/world/Container;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/Direction;)Lnet/minecraft/world/item/ItemStack;",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void chronofield$beforeAddItem(
            @Nullable Container from, Container into, ItemStack stack, @Nullable Direction direction,
            CallbackInfoReturnable<ItemStack> cir
    ) {
        CHRONOFIELD$ADD_ITEM_BEFORE_COUNT.set(stack.getCount());
        if (from != null) {
            ServerLevel level = TemporalTickScheduler.resolveContainerLevel(from);
            if (level != null) {
                ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
                if (manager != null && manager.hasAnyFields()
                        && (TemporalTickScheduler.isContainerInEphemeralLoop(level, from)
                        || TemporalTickScheduler.isContainerInEphemeralLoop(level, into))) {
                    CHRONOFIELD$ADD_ITEM_BEFORE_COUNT.remove();
                    cir.setReturnValue(stack);
                }
            }
        }
    }

    @Inject(
            method = "addItem(Lnet/minecraft/world/Container;Lnet/minecraft/world/Container;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/Direction;)Lnet/minecraft/world/item/ItemStack;",
            at = @At("RETURN")
    )
    private static void chronofield$afterAddItem(
            @Nullable Container from, Container into, ItemStack stack, @Nullable Direction direction,
            CallbackInfoReturnable<ItemStack> cir
    ) {
        Integer before = CHRONOFIELD$ADD_ITEM_BEFORE_COUNT.get();
        CHRONOFIELD$ADD_ITEM_BEFORE_COUNT.remove();
        if (from == null || before == null || cir.getReturnValue().getCount() >= before) return;
        ServerLevel level = TemporalTickScheduler.resolveContainerLevel(from);
        if (level == null) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasRecordingFields()) return;
        TemporalTickScheduler.forEachContainerPos(from, manager::forgetHistoryAt);
        TemporalTickScheduler.forEachContainerPos(into, manager::forgetHistoryAt);
    }

    @Inject(method = "ejectItems", at = @At("HEAD"), cancellable = true)
    private static void chronofield$beforeEjectItems(
            Level level, BlockPos pos, HopperBlockEntity hopper, CallbackInfoReturnable<Boolean> cir
    ) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        if (manager == null || !manager.hasAnyFields()) return;
        if (manager.isInEphemeralLoopAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)) {
            cir.setReturnValue(false);
            return;
        }
        BlockState state = hopper.getBlockState();
        if (state.hasProperty(HopperBlock.FACING)) {
            BlockPos target = pos.relative(state.getValue(HopperBlock.FACING));
            Container targetContainer = HopperBlockEntity.getContainerAt(level, target);
            boolean inLoop = targetContainer != null
                    ? TemporalTickScheduler.isContainerInEphemeralLoop(serverLevel, targetContainer)
                    : manager.isInEphemeralLoopAt(target.getX() + 0.5, target.getY() + 0.5, target.getZ() + 0.5);
            if (inLoop) {
                cir.setReturnValue(false);
            }
        }
    }

    @Inject(method = "ejectItems", at = @At("RETURN"))
    private static void chronofield$afterEjectItems(
            Level level, BlockPos pos, HopperBlockEntity hopper, CallbackInfoReturnable<Boolean> cir
    ) {
        if (!cir.getReturnValue() || !(level instanceof ServerLevel serverLevel)) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        if (manager == null || !manager.hasRecordingFields()) return;
        manager.forgetHistoryAt(pos);
        BlockState state = hopper.getBlockState();
        if (state.hasProperty(HopperBlock.FACING)) {
            BlockPos target = pos.relative(state.getValue(HopperBlock.FACING));
            Container targetContainer = HopperBlockEntity.getContainerAt(level, target);
            if (targetContainer != null) {
                TemporalTickScheduler.forEachContainerPos(targetContainer, manager::forgetHistoryAt);
            } else {
                manager.forgetHistoryAt(target);
            }
        }
    }
}
