package com.chronofield.block;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

public class TemporalSensorBlockEntity extends BlockEntity {
    /** Reads every other tick: quick enough for redstone, cheap enough to have many. */
    private static final int INTERVAL = 2;

    public TemporalSensorBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.TEMPORAL_SENSOR_BE, pos, state);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, TemporalSensorBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel) || (serverLevel.getGameTime() + pos.asLong()) % INTERVAL != 0) return;
        int power = reading(serverLevel, pos);
        if (power != state.getValue(TemporalSensorBlock.POWER)) {
            serverLevel.setBlock(pos, state.setValue(TemporalSensorBlock.POWER, power), Block.UPDATE_ALL);
        }
    }

    public static int reading(ServerLevel level, BlockPos pos) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return 0;
        ChronoFieldManager.ResolvedFieldState state = manager.resolveAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, null);
        if (state.primaryField() == null) return 0;
        return signalFor(state.effectiveMode(), state.effectiveScale());
    }

    public static int signalFor(TimeMode mode, double scale) {
        return switch (mode) {
            case STASIS -> 15;
            case REWIND -> 14;
            case LOOP -> 13;
            case ANOMALY -> 15;
            case KINETIC, DILATION, PULSE -> scale <= 0.0 ? 15 : Math.clamp((int) Math.round(1.0 + (Math.min(scale, 4.0) - 0.05) / 3.95 * 10.0), 1, 11);
        };
    }
}
