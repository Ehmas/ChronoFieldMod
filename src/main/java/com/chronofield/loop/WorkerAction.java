package com.chronofield.loop;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * One thing a player did while recording a Ghost Worker loop.
 *
 * @param pos      the block acted on, or the block the victim/shooter stood in for ATTACK/SHOOT
 * @param before   block at {@code pos} before the player acted (air for ATTACK/SHOOT)
 * @param after    resulting block (PLACE and INTERACT)
 * @param item     tool/weapon/bow used, or block/bonemeal item consumed; air for bare hands
 * @param origin   where the attacker/shooter stood (ATTACK / SHOOT)
 * @param damage   damage dealt (ATTACK) or base arrow damage (SHOOT)
 * @param victim   kind of entity hit (ATTACK only)
 * @param velocity launch velocity vector (SHOOT only)
 * @param ammo     arrow item consumed (SHOOT only; air otherwise)
 */
public record WorkerAction(Kind kind, BlockPos pos, BlockState before, BlockState after, Item item,
                           @Nullable Vec3 origin, float damage, @Nullable EntityType<?> victim,
                           @Nullable Vec3 velocity, Item ammo) {
    public enum Kind {
        BREAK,
        PLACE,
        ATTACK,
        SHOOT,
        INTERACT
    }

    public WorkerAction(Kind kind, BlockPos pos, BlockState before, BlockState after, Item item,
                        @Nullable Vec3 origin, float damage, @Nullable EntityType<?> victim) {
        this(kind, pos, before, after, item, origin, damage, victim, null, Items.AIR);
    }

    public static WorkerAction breaking(BlockPos pos, BlockState state, Item tool) {
        return new WorkerAction(Kind.BREAK, pos, state, state, tool, null, 0.0f, null, null, Items.AIR);
    }

    public static WorkerAction placing(BlockPos pos, BlockState before, BlockState after, Item item) {
        return new WorkerAction(Kind.PLACE, pos, before, after, item, null, 0.0f, null, null, Items.AIR);
    }

    public static WorkerAction attacking(BlockPos pos, BlockState air, Item weapon, Vec3 origin, float damage, EntityType<?> victim) {
        return new WorkerAction(Kind.ATTACK, pos, air, air, weapon, origin, damage, victim, null, Items.AIR);
    }

    public static WorkerAction shooting(BlockPos pos, Item bow, Item ammo, Vec3 origin, Vec3 velocity, float baseDamage) {
        BlockState air = Blocks.AIR.defaultBlockState();
        return new WorkerAction(Kind.SHOOT, pos, air, air, bow, origin, baseDamage, null, velocity, ammo);
    }

    public static WorkerAction interacting(BlockPos pos, BlockState before, BlockState after, Item item) {
        return new WorkerAction(Kind.INTERACT, pos, before, after, item, null, 0.0f, null, null, Items.AIR);
    }
}
