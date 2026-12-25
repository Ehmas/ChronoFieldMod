package com.chronofield.causality;

import net.minecraft.core.BlockPos;

/** Where a block broke, appeared or exploded, so Rewind can play its effects there. */
public record WorldEventDelta(BlockPos pos) {
    public int estimatedBytes() {
        return 32;
    }
}
