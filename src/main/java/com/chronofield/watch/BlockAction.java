package com.chronofield.watch;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Everything one block break or placement did to the world, so the Pocket Watch can take it back.
 */
final class BlockAction {
    final ServerLevel level;
    /** Sequence number of the first player sample taken after this action; negative if the Pocket Watch skips it. */
    final long sequence;
    /** Item to hand back when a placement is undone; empty for breaks and creative mode. */
    final ItemStack refund;

    final Map<BlockPos, BlockState> before = new LinkedHashMap<>();
    final Map<BlockPos, BlockState> after = new LinkedHashMap<>();
    /** Items the action dropped: entity id and the stack as it was dropped. */
    final Map<UUID, ItemStack> drops = new LinkedHashMap<>();
    /** Experience orbs the action dropped: entity id and their value. */
    final Map<UUID, Integer> experience = new LinkedHashMap<>();
    /** Total XP awarded directly during this action (accurate even when orbs merge!). */
    int awardedXp;
    /** True if the action spawned a non-drop entity (e.g. PrimedTnt) and cannot be safely undone. */
    boolean unsafe;

    BlockAction(ServerLevel level, long sequence, ItemStack refund) {
        this.level = level;
        this.sequence = sequence;
        this.refund = refund;
    }
}
