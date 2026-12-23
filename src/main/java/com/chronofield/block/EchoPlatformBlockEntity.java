package com.chronofield.block;

import com.chronofield.feature.EchoSteps;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Counts down an Echo Platform's remaining lifetime once per local-time tick.
 * Because this block is not immune to ChronoFields, Stasis freezes the countdown indefinitely
 * and 0.25x Dilation quadruples its real-world duration to ~8 seconds.
 */
public class EchoPlatformBlockEntity extends BlockEntity {
    public static final int DEFAULT_LIFETIME_TICKS = 40; // 2.0s at 1.0x, 8.0s at 0.25x

    private int remainingTicks = DEFAULT_LIFETIME_TICKS;
    @Nullable
    private UUID ownerId;

    public EchoPlatformBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.ECHO_PLATFORM_BE, pos, state);
    }

    public int getRemainingTicks() {
        return remainingTicks;
    }

    public void setOwner(@Nullable UUID ownerId) {
        this.ownerId = ownerId;
        setChanged();
    }

    public static int stageFor(int remainingTicks) {
        if (remainingTicks > 30) return 0;
        if (remainingTicks > 20) return 1;
        if (remainingTicks > 10) return 2;
        return 3;
    }

    public void expire(ServerLevel level) {
        if (level.getBlockState(worldPosition).is(ModRegistry.ECHO_PLATFORM_BLOCK)) {
            level.setBlock(worldPosition, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            double x = worldPosition.getX() + 0.5;
            double y = worldPosition.getY() + 0.8;
            double z = worldPosition.getZ() + 0.5;
            level.sendParticles(ParticleTypes.END_ROD, x, y, z, 6, 0.35, 0.1, 0.35, 0.02);
            level.playSound(null, worldPosition, SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.BLOCKS, 0.35f, 1.7f);
        }
        if (ownerId != null) {
            EchoSteps.onPlatformRemoved(ownerId, worldPosition);
        }
    }

    @Override
    public void setRemoved() {
        if (ownerId != null && this.level instanceof ServerLevel) {
            EchoSteps.onPlatformRemoved(ownerId, worldPosition);
        }
        super.setRemoved();
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, EchoPlatformBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        be.remainingTicks--;
        if (be.remainingTicks <= 0) {
            be.expire(serverLevel);
            return;
        }
        int targetStage = stageFor(be.remainingTicks);
        if (state.hasProperty(EchoPlatformBlock.STAGE) && state.getValue(EchoPlatformBlock.STAGE) != targetStage) {
            serverLevel.setBlock(pos, state.setValue(EchoPlatformBlock.STAGE, targetStage), Block.UPDATE_CLIENTS);
        }
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.putInt("RemainingTicks", remainingTicks);
        if (ownerId != null) {
            output.putString("Owner", ownerId.toString());
        }
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        this.remainingTicks = Math.clamp(input.getIntOr("RemainingTicks", DEFAULT_LIFETIME_TICKS), 1, DEFAULT_LIFETIME_TICKS);
        try {
            String raw = input.getStringOr("Owner", "");
            this.ownerId = raw.isEmpty() ? null : UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            this.ownerId = null;
        }
    }
}
