package com.chronofield.loop;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * One thing a player did while recording a Ghost Worker loop.
 *
 * @param pos    the block acted on, or the block the victim stood in for ATTACK
 * @param before block at {@code pos} before the player acted (air for ATTACK)
 * @param after  placed block (only meaningful for PLACE)
 * @param item   tool or weapon used, or block item consumed to place; air for bare hands
 * @param origin where the attacker stood (ATTACK only)
 * @param damage damage dealt (ATTACK only)
 * @param victim kind of entity hit (ATTACK only)
 */
public record WorkerAction(Kind kind, BlockPos pos, BlockState before, BlockState after, Item item,
                           @Nullable Vec3 origin, float damage, @Nullable EntityType<?> victim) {
    public enum Kind {
        BREAK,
        PLACE,
        ATTACK
    }

    public static WorkerAction breaking(BlockPos pos, BlockState state, Item tool) {
        return new WorkerAction(Kind.BREAK, pos, state, state, tool, null, 0.0f, null);
    }

    public static WorkerAction placing(BlockPos pos, BlockState before, BlockState after, Item item) {
        return new WorkerAction(Kind.PLACE, pos, before, after, item, null, 0.0f, null);
    }

    public static WorkerAction attacking(BlockPos pos, BlockState air, Item weapon, Vec3 origin, float damage, EntityType<?> victim) {
        return new WorkerAction(Kind.ATTACK, pos, air, air, weapon, origin, damage, victim);
    }
}
