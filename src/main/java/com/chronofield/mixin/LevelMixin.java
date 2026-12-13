package com.chronofield.mixin;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TemporalTickScheduler;
import com.chronofield.watch.BlockActionCapture;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

@Mixin(Level.class)
public abstract class LevelMixin {
    @Unique
    private record PendingMutation(BlockPos pos, BlockState oldState, CompoundTag oldBeNbt) {}

    @Unique
    private static final PendingMutation CHRONOFIELD$NONE = new PendingMutation(null, null, null);

    // Re-entrant stack so nested setBlock calls (e.g. Redstone -> TntBlock.neighborChanged -> Air,
    // Pistons, Doors, Beds) never overwrite the outer mutation frame!
    @Unique
    private static final ThreadLocal<Deque<PendingMutation>> CHRONOFIELD$MUTATION_STACK =
            ThreadLocal.withInitial(ArrayDeque::new);

    @Redirect(
            method = "tickBlockEntities",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/entity/TickingBlockEntity;tick()V"
            )
    )
    private void chronofield$redirectBlockEntityTick(TickingBlockEntity ticker) {
        TemporalTickScheduler.tickBlockEntityWithTemporalControl((Level) (Object) this, ticker);
    }

    @Inject(
            method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("HEAD")
    )
    private void chronofield$captureForPocketWatch(BlockPos pos, BlockState newState, int flags, int recursionLeft, CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof ServerLevel serverLevel) {
            BlockActionCapture.onSetBlock(serverLevel, pos);
        }
    }

    @Inject(
            method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("HEAD")
    )
    private void chronofield$onSetBlockHead(BlockPos pos, BlockState newState, int flags, int recursionLeft, CallbackInfoReturnable<Boolean> cir) {
        if (!((Object) this instanceof ServerLevel serverLevel)) return;

        Deque<PendingMutation> stack = CHRONOFIELD$MUTATION_STACK.get();

        // O(1) fast path: skip completely if no recording ChronoFields exist at this block!
        List<ChronoField> candidates = ChronoFieldManager.get(serverLevel).getSpatialIndex().getFieldsAtChunkOf(pos);
        if (candidates == null || candidates.isEmpty()) {
            stack.push(CHRONOFIELD$NONE);
            return;
        }

        boolean needsRecord = false;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (!f.isOperational() || f.isTemporary() || !f.affectsBlocks() || !f.contains(pos)) continue;
            if ((f.getMode() != com.chronofield.core.TimeMode.REWIND && !f.getCausalityRecorder().isApplyingRewind()
                    && !f.getLoopRecorder().isApplyingReset())
                    || (f.getMode() == com.chronofield.core.TimeMode.LOOP && !f.getLoopRecorder().isApplyingReset())) {
                needsRecord = true;
                break;
            }
        }
        if (!needsRecord) {
            stack.push(CHRONOFIELD$NONE);
            return;
        }

        BlockState oldState = serverLevel.getBlockState(pos);
        if (oldState.equals(newState)) {
            stack.push(CHRONOFIELD$NONE);
            return;
        }

        CompoundTag oldBeNbt = null;
        BlockEntity oldBe = serverLevel.getBlockEntity(pos);
        if (oldBe != null) {
            try {
                TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, serverLevel.registryAccess());
                oldBe.saveWithFullMetadata(out);
                oldBeNbt = out.buildResult();
            } catch (Exception ignored) {
            }
        }
        stack.push(new PendingMutation(pos.immutable(), oldState, oldBeNbt));
    }

    @Inject(
            method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("RETURN")
    )
    private void chronofield$onSetBlockReturn(BlockPos pos, BlockState newState, int flags, int recursionLeft, CallbackInfoReturnable<Boolean> cir) {
        if (!((Object) this instanceof ServerLevel serverLevel)) return;

        Deque<PendingMutation> stack = CHRONOFIELD$MUTATION_STACK.get();
        if (stack.isEmpty()) return;
        PendingMutation pending = stack.pop();
        if (pending == CHRONOFIELD$NONE) return;

        if (cir.getReturnValue()) {
            TemporalTickScheduler.onBlockMutated(serverLevel, pending.pos(), pending.oldState(), newState, pending.oldBeNbt());
        }
    }
}
