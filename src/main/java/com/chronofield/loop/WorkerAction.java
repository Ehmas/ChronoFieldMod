package com.chronofield.loop;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;

/**
 * One block break or placement performed by a player while recording a Ghost Worker loop.
 *
 * @param before block at {@code pos} before the player acted
 * @param after  placed block (only meaningful for PLACE)
 * @param item   tool used to break, or block item consumed to place
 */
public record WorkerAction(Kind kind, BlockPos pos, BlockState before, BlockState after, Item item) {
    public enum Kind {
        BREAK,
        PLACE
    }
}
