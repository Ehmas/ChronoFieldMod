package com.chronofield.causality;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Represents a single block state / block-entity mutation recorded inside a ChronoField.
 * Optionally stores the non-creative player who placed the block and the item stack to refund
 * when Rewind turns the placed block back to its previous state.
 */
public final class BlockDelta {
    private final BlockPos pos;
    private final BlockState oldState;
    private final BlockState newState;
    @Nullable
    private final CompoundTag oldBlockEntityNbt;
    @Nullable
    private final CompoundTag newBlockEntityNbt;
    @Nullable
    private final UUID placerId;
    @Nullable
    private final ItemStack placedItemRefund;
    private final int estimatedBytes;

    public BlockDelta(
            BlockPos pos,
            BlockState oldState,
            BlockState newState,
            @Nullable CompoundTag oldBlockEntityNbt,
            @Nullable CompoundTag newBlockEntityNbt
    ) {
        this(pos, oldState, newState, oldBlockEntityNbt, newBlockEntityNbt, null, null);
    }

    public BlockDelta(
            BlockPos pos,
            BlockState oldState,
            BlockState newState,
            @Nullable CompoundTag oldBlockEntityNbt,
            @Nullable CompoundTag newBlockEntityNbt,
            @Nullable UUID placerId,
            @Nullable ItemStack placedItemRefund
    ) {
        this.pos = pos.immutable();
        this.oldState = oldState;
        this.newState = newState;
        this.oldBlockEntityNbt = oldBlockEntityNbt != null ? oldBlockEntityNbt.copy() : null;
        this.newBlockEntityNbt = newBlockEntityNbt != null ? newBlockEntityNbt.copy() : null;
        this.placerId = placerId;
        this.placedItemRefund = (placedItemRefund != null && !placedItemRefund.isEmpty()) ? placedItemRefund.copy() : null;
        int bytes = 64;
        if (this.oldBlockEntityNbt != null) bytes += Math.max(64, this.oldBlockEntityNbt.sizeInBytes());
        if (this.newBlockEntityNbt != null) bytes += Math.max(64, this.newBlockEntityNbt.sizeInBytes());
        if (this.placedItemRefund != null) bytes += 48;
        this.estimatedBytes = bytes;
    }

    public BlockPos pos() {
        return pos;
    }

    public BlockState oldState() {
        return oldState;
    }

    public BlockState newState() {
        return newState;
    }

    @Nullable
    public CompoundTag oldBlockEntityNbt() {
        return oldBlockEntityNbt != null ? oldBlockEntityNbt.copy() : null;
    }

    @Nullable
    public CompoundTag newBlockEntityNbt() {
        return newBlockEntityNbt != null ? newBlockEntityNbt.copy() : null;
    }

    @Nullable
    public UUID placerId() {
        return placerId;
    }

    @Nullable
    public ItemStack placedItemRefund() {
        return placedItemRefund != null ? placedItemRefund.copy() : null;
    }

    public int estimatedBytes() {
        return estimatedBytes;
    }
}
