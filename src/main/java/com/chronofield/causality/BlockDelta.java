package com.chronofield.causality;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Represents a single block state / block-entity mutation recorded inside a ChronoField.
 */
public final class BlockDelta {
    private final BlockPos pos;
    private final BlockState oldState;
    private final BlockState newState;
    @Nullable
    private final CompoundTag oldBlockEntityNbt;
    @Nullable
    private final CompoundTag newBlockEntityNbt;
    private final int estimatedBytes;

    public BlockDelta(
            BlockPos pos,
            BlockState oldState,
            BlockState newState,
            @Nullable CompoundTag oldBlockEntityNbt,
            @Nullable CompoundTag newBlockEntityNbt
    ) {
        this.pos = pos.immutable();
        this.oldState = oldState;
        this.newState = newState;
        this.oldBlockEntityNbt = oldBlockEntityNbt != null ? oldBlockEntityNbt.copy() : null;
        this.newBlockEntityNbt = newBlockEntityNbt != null ? newBlockEntityNbt.copy() : null;
        int bytes = 64;
        if (this.oldBlockEntityNbt != null) bytes += Math.max(64, this.oldBlockEntityNbt.sizeInBytes());
        if (this.newBlockEntityNbt != null) bytes += Math.max(64, this.newBlockEntityNbt.sizeInBytes());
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

    public int estimatedBytes() {
        return estimatedBytes;
    }
}
