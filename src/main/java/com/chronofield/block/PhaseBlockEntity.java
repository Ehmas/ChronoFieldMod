package com.chronofield.block;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Holds no data: it exists to tick the {@link PhaseBlock}. */
public class PhaseBlockEntity extends BlockEntity {
    private static final int INTERVAL = 2;

    public PhaseBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.PHASE_BLOCK_BE, pos, state);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, PhaseBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel) || (serverLevel.getGameTime() + pos.asLong()) % INTERVAL != 0) return;
        boolean solid = (phaseAt(serverLevel, pos) == state.getValue(PhaseBlock.PHASE)) != state.getValue(PhaseBlock.INVERTED);
        if (solid == state.getValue(PhaseBlock.SOLID) || (solid && isOccupied(serverLevel, pos))) return;
        // No neighbour or shape updates: it never conducts redstone, and attached blocks must not pop off on every flip
        serverLevel.setBlock(pos, state.setValue(PhaseBlock.SOLID, solid), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
    }

    private static PhaseBlock.Phase phaseAt(ServerLevel level, BlockPos pos) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return PhaseBlock.Phase.NORMAL;
        ChronoFieldManager.ResolvedFieldState state = manager.resolveAtBlock(pos);
        if (state.primaryField() == null) return PhaseBlock.Phase.NORMAL;
        return PhaseBlock.Phase.of(state.effectiveMode(), state.effectiveScale());
    }

    private static boolean isOccupied(ServerLevel level, BlockPos pos) {
        AABB cube = new AABB(pos);
        return !level.getEntitiesOfClass(LivingEntity.class, cube.inflate(5.0), entity -> {
            if (entity.isSpectator() || !entity.isAlive()) return false;
            AABB body = entity.getBoundingBox();
            // A player's client is ahead of the server by its ping: closing just in front of them would rubber-band them
            if (entity instanceof ServerPlayer player && player.connection != null) {
                double ticksAhead = 2.0 + Math.min(10.0, player.connection.latency() / 50.0);
                body = body.expandTowards(player.getKnownMovement().scale(ticksAhead));
            }
            return body.intersects(cube);
        }).isEmpty();
    }
}
