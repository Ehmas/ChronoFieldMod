package com.chronofield.causality;

import net.minecraft.core.BlockPos;

/**
 * Records visual/audio world events (block breaks, explosions, interactions)
 * so Rewind can play reverse implosion particles and temporal audio feedback.
 */
public record WorldEventDelta(EventType type, BlockPos pos, int data) {
    public enum EventType {
        BLOCK_BREAK,
        BLOCK_PLACE,
        EXPLOSION,
        INTERACT
    }

    public int estimatedBytes() {
        return 32;
    }
}
