package com.chronofield.mixin;

import com.chronofield.core.TemporalTickScheduler;
import com.chronofield.watch.BlockActionCapture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Lets the Pocket Watch see what a block break changes and drops,
 * and lets Ghost Workers record safe block interactions (bonemeal, berries, hoe/shovel/axe).
 */
@Mixin(ServerPlayerGameMode.class)
public abstract class ServerPlayerGameModeMixin {
    @Unique
    private record PendingWorkerInteract(BlockPos pos, BlockState before, Item usedItem) {}

    @Unique
    private static final ThreadLocal<PendingWorkerInteract> CHRONOFIELD$PENDING_INTERACT = new ThreadLocal<>();

    @Shadow
    @Final
    protected ServerPlayer player;

    @Inject(method = "destroyBlock", at = @At("HEAD"))
    private void chronofield$beforeDestroy(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        BlockActionCapture.begin(this.player, ItemStack.EMPTY);
    }

    @Inject(method = "destroyBlock", at = @At("RETURN"))
    private void chronofield$afterDestroy(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        BlockActionCapture.end();
    }

    @Inject(method = "useItemOn", at = @At("HEAD"))
    private void chronofield$beforeUseItemOn(ServerPlayer player, Level level, ItemStack stack,
                                             InteractionHand hand, BlockHitResult hitResult,
                                             CallbackInfoReturnable<InteractionResult> cir) {
        CHRONOFIELD$PENDING_INTERACT.remove();
        if (level instanceof ServerLevel serverLevel) {
            BlockPos pos = hitResult.getBlockPos();
            if (TemporalTickScheduler.hasRecordingWorkerLoopAt(serverLevel, pos)
                    || com.chronofield.feature.EchoVials.isRecording(player.getUUID())) {
                CHRONOFIELD$PENDING_INTERACT.set(new PendingWorkerInteract(
                        pos.immutable(), serverLevel.getBlockState(pos), stack.getItem()));
            }
        }
    }

    @Inject(method = "useItemOn", at = @At("RETURN"))
    private void chronofield$afterUseItemOn(ServerPlayer player, Level level, ItemStack stack,
                                            InteractionHand hand, BlockHitResult hitResult,
                                            CallbackInfoReturnable<InteractionResult> cir) {
        PendingWorkerInteract pending = CHRONOFIELD$PENDING_INTERACT.get();
        if (pending == null) return;
        CHRONOFIELD$PENDING_INTERACT.remove();
        if (level instanceof ServerLevel serverLevel && cir.getReturnValue().consumesAction()) {
            BlockState after = serverLevel.getBlockState(pending.pos());
            TemporalTickScheduler.onPlayerWorkerInteract(serverLevel, player, pending.pos(), pending.before(), after, pending.usedItem());
        }
    }
}
