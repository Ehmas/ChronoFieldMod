package com.chronofield.block;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.TimeMode;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * BlockEntity backing the arrow-triggered Temporal Bell:
 * - Modes: 0 = STASIS (0.0x), 1 = SLOW (0.2x), 2 = ACCEL (3.0x).
 * - Smoothly expands from 0.5 -> 16.0 blocks over 1.5 seconds (30 ticks).
 * - Exempts only the player who shot the triggering arrow.
 * - Stays active until the shooter closes it (shoot again / right-click) or 30s (600t) elapse.
 */
public class TemporalBellBlockEntity extends BlockEntity {
    public static final double START_RADIUS = 0.5;
    public static final double TARGET_RADIUS = 16.0;
    public static final int EXPAND_DURATION_TICKS = 30; // 1.5 seconds
    public static final int MAX_ACTIVE_TICKS = 600;     // 30 seconds hard cap
    public static final String BELL_FIELD_PREFIX = "bell_";

    public static final int MODE_STASIS = 0;
    public static final int MODE_SLOW = 1;
    public static final int MODE_ACCEL = 2;

    @Nullable
    private UUID owner;
    private int modeIndex = MODE_STASIS;

    @Nullable
    private UUID activeShooterId;
    private int activeTicksRemaining = 0;

    public TemporalBellBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.TEMPORAL_BELL_BE, pos, state);
    }

    public String getFieldId() {
        return BELL_FIELD_PREFIX + worldPosition.getX() + "_" + worldPosition.getY() + "_" + worldPosition.getZ();
    }

    @Nullable
    public UUID getOwner() {
        return owner;
    }

    public void setOwner(@Nullable UUID owner) {
        this.owner = owner;
        setChanged();
    }

    public int getModeIndex() {
        return modeIndex;
    }

    public void setModeIndex(int modeIndex) {
        this.modeIndex = Math.floorMod(modeIndex, 3);
        setChanged();
    }

    public boolean isRinging() {
        return activeTicksRemaining > 0;
    }

    @Nullable
    public UUID getActiveShooterId() {
        return activeShooterId;
    }

    public int getActiveTicksRemaining() {
        return activeTicksRemaining;
    }

    public boolean canClose(UUID playerId, boolean isOp) {
        return isOp || activeShooterId == null || activeShooterId.equals(playerId);
    }

    public static TimeMode modeForIndex(int index) {
        return switch (Math.floorMod(index, 3)) {
            case MODE_SLOW, MODE_ACCEL -> TimeMode.DILATION;
            default -> TimeMode.STASIS;
        };
    }

    public static double scaleForIndex(int index) {
        return switch (Math.floorMod(index, 3)) {
            case MODE_SLOW -> 0.2;
            case MODE_ACCEL -> 3.0;
            default -> 0.0;
        };
    }

    public static Component modeLabel(int index) {
        return Component.translatable(switch (Math.floorMod(index, 3)) {
            case MODE_SLOW -> "message.chronofield.bell_mode_slow";
            case MODE_ACCEL -> "message.chronofield.bell_mode_accel";
            default -> "message.chronofield.bell_mode_stasis";
        });
    }

    public void cycleMode(Player player) {
        setModeIndex(modeIndex + 1);
        player.sendOverlayMessage(Component.translatable("message.chronofield.bell_mode_set", modeLabel(modeIndex)));
    }

    public void onArrowHit(ServerLevel level, BlockPos pos, BlockState state, AbstractArrow arrow) {
        ServerPlayer shooter = arrow.getOwner() instanceof ServerPlayer sp ? sp : null;
        if (isRinging()) {
            // Shooter shooting the bell again closes it early; others cannot hijack it
            if (shooter != null && canClose(shooter.getUUID(), false)) {
                deactivate(level, pos, state, shooter);
            } else if (shooter == null && activeShooterId == null) {
                deactivate(level, pos, state, null);
            }
            return;
        }
        activate(level, pos, state, shooter);
    }

    public void activate(ServerLevel level, BlockPos pos, BlockState state, @Nullable ServerPlayer shooter) {
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        String fieldId = getFieldId();
        Vec3 center = Vec3.atCenterOf(pos);
        TimeMode mode = modeForIndex(modeIndex);
        double scale = scaleForIndex(modeIndex);

        ChronoField field = manager.createSphereField(fieldId, center, START_RADIUS, mode, scale, true);
        field.setTemporaryTicksRemaining(MAX_ACTIVE_TICKS + 5);
        field.startExpansion(START_RADIUS, TARGET_RADIUS, EXPAND_DURATION_TICKS);
        if (shooter != null) {
            field.setExemptionMode(ExemptionMode.LISTED_ONLY);
            field.addExemptPlayer(shooter.getUUID());
            this.activeShooterId = shooter.getUUID();
        } else {
            field.setExemptionMode(ExemptionMode.NONE);
            this.activeShooterId = null;
        }
        manager.reindexField(field);

        this.activeTicksRemaining = MAX_ACTIVE_TICKS;
        if (state.hasProperty(TemporalBellBlock.RINGING) && !state.getValue(TemporalBellBlock.RINGING)) {
            level.setBlock(pos, state.setValue(TemporalBellBlock.RINGING, true), Block.UPDATE_ALL);
        }
        level.updateNeighbourForOutputSignal(pos, state.getBlock());
        setChanged();

        level.playSound(null, pos, SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 1.5f, 0.85f);
        level.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.BLOCKS, 1.0f, 1.2f);
        level.sendParticles(ParticleTypes.END_ROD, center.x, center.y + 0.5, center.z, 18, 0.4, 0.4, 0.4, 0.08);
        if (shooter != null) {
            shooter.sendOverlayMessage(Component.translatable("message.chronofield.bell_activated",
                    modeLabel(modeIndex), MAX_ACTIVE_TICKS / 20));
        }
    }

    public void deactivate(ServerLevel level, BlockPos pos, BlockState state, @Nullable Player closer) {
        removeFieldOnly(level);
        this.activeTicksRemaining = 0;
        this.activeShooterId = null;
        if (level.isLoaded(pos) && state.is(ModRegistry.TEMPORAL_BELL_BLOCK)
                && state.hasProperty(TemporalBellBlock.RINGING) && state.getValue(TemporalBellBlock.RINGING)) {
            level.setBlock(pos, state.setValue(TemporalBellBlock.RINGING, false), Block.UPDATE_ALL);
        }
        level.updateNeighbourForOutputSignal(pos, state.getBlock());
        setChanged();

        level.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 1.0f, 0.6f);
        if (closer != null) {
            closer.sendOverlayMessage(Component.translatable("message.chronofield.bell_closed"));
        }
    }

    public void removeFieldOnly(ServerLevel level) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager != null) {
            manager.removeField(getFieldId());
        }
    }

    @Override
    public void setRemoved() {
        if (this.level instanceof ServerLevel serverLevel && activeTicksRemaining > 0) {
            removeFieldOnly(serverLevel);
            activeTicksRemaining = 0;
            activeShooterId = null;
        }
        super.setRemoved();
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, TemporalBellBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        if (be.activeTicksRemaining <= 0) {
            if (state.hasProperty(TemporalBellBlock.RINGING) && state.getValue(TemporalBellBlock.RINGING)) {
                level.setBlock(pos, state.setValue(TemporalBellBlock.RINGING, false), Block.UPDATE_ALL);
                level.updateNeighbourForOutputSignal(pos, state.getBlock());
            }
            return;
        }

        // If shooter disconnected, died, or left this dimension, close cleanly
        if (be.activeShooterId != null) {
            ServerPlayer shooter = serverLevel.getServer().getPlayerList().getPlayer(be.activeShooterId);
            if (shooter == null || !shooter.isAlive() || shooter.level() != serverLevel) {
                be.deactivate(serverLevel, pos, state, null);
                return;
            }
        }

        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        if (manager == null || manager.getField(be.getFieldId()) == null) {
            be.deactivate(serverLevel, pos, state, null);
            return;
        }

        be.activeTicksRemaining--;
        if (be.activeTicksRemaining <= 0) {
            be.deactivate(serverLevel, pos, state, null);
        }
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        if (owner != null) output.putString("Owner", owner.toString());
        output.putInt("ModeIndex", modeIndex);
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        String rawOwner = input.getStringOr("Owner", "");
        if (!rawOwner.isEmpty()) {
            try {
                this.owner = UUID.fromString(rawOwner);
            } catch (IllegalArgumentException ignored) {
                this.owner = null;
            }
        }
        this.modeIndex = Math.floorMod(input.getIntOr("ModeIndex", MODE_STASIS), 3);
    }
}
