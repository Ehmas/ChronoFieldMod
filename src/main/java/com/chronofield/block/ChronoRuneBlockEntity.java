package com.chronofield.block;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Chrono Rune BlockEntity:
 * Manages pocket-field triggering (reuses deterministic fieldId per rune pos so Creative runes
 * never leak duplicate fields), Survival Flux drawing (adjacent or relayed Capacitors), and exact
 * 5-second Survival cooldowns.
 */
public class ChronoRuneBlockEntity extends BlockEntity {
    public record RuneSpec(TimeMode mode, double scale, double radius, int durationTicks, double fluxCost) {}

    @Nullable
    private UUID owner;
    private boolean creativeOwner = false;
    private boolean ownerExempt = true;
    private int cooldownTicks = 0;
    private int fizzleCooldown = 0;
    private boolean lastRedstonePowered = false;

    public ChronoRuneBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.CHRONO_RUNE_BE, pos, state);
    }

    public static String fieldIdFor(BlockPos pos) {
        return ChronoFieldManager.RUNE_PREFIX + pos.getX() + "_" + pos.getY() + "_" + pos.getZ();
    }

    public static RuneSpec specFor(int runeMode) {
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        return switch (runeMode) {
            case ChronoRuneBlock.MODE_SLOW -> new RuneSpec(TimeMode.DILATION, 0.15, 4.0, 100, cfg.chronoRuneFluxCostDilation);
            case ChronoRuneBlock.MODE_ACCEL -> new RuneSpec(TimeMode.DILATION, 3.0, 4.0, 100, cfg.chronoRuneFluxCostDilation);
            default -> new RuneSpec(TimeMode.STASIS, 0.0, 3.5, 50, cfg.chronoRuneFluxCostStasis);
        };
    }

    @Nullable
    public UUID getOwner() {
        return owner;
    }

    public int getCooldownTicks() {
        return cooldownTicks;
    }

    public void initialize(ServerLevel level, @Nullable ServerPlayer placer) {
        this.creativeOwner = placer != null && placer.isCreative();
        if (placer != null) this.owner = placer.getUUID();
        BlockState state = level.getBlockState(worldPosition);
        int mode = state.hasProperty(ChronoRuneBlock.MODE) ? state.getValue(ChronoRuneBlock.MODE) : ChronoRuneBlock.MODE_STASIS;
        this.ownerExempt = (mode == ChronoRuneBlock.MODE_STASIS);
        setChanged();
    }

    public void setMode(ServerLevel level, BlockState state, int mode) {
        int clamped = Math.clamp(mode, 0, 2);
        this.ownerExempt = (clamped == ChronoRuneBlock.MODE_STASIS);
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
        if (mgr != null) mgr.removeField(fieldIdFor(worldPosition));
        level.setBlock(worldPosition, state.setValue(ChronoRuneBlock.MODE, clamped), Block.UPDATE_ALL);
        setChanged();
        level.playSound(null, worldPosition, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.6f, 0.9f + clamped * 0.25f);
    }

    public boolean toggleOwnerExempt() {
        this.ownerExempt = !this.ownerExempt;
        setChanged();
        return this.ownerExempt;
    }

    public boolean requiresFlux() {
        return !creativeOwner && ChronoFieldConfig.get().requireFluxInSurvival;
    }

    public boolean tryTrigger(ServerLevel level, BlockState state, @Nullable LivingEntity stepper) {
        if (stepper != null && ownerExempt && owner != null && owner.equals(stepper.getUUID())) {
            return false;
        }
        int runeMode = state.hasProperty(ChronoRuneBlock.MODE) ? state.getValue(ChronoRuneBlock.MODE) : ChronoRuneBlock.MODE_STASIS;
        RuneSpec spec = specFor(runeMode);

        if (requiresFlux()) {
            if (cooldownTicks > 0) return false;
            if (!consumeFlux(level, worldPosition, spec.fluxCost())) {
                if (fizzleCooldown <= 0) {
                    fizzleCooldown = 15;
                    level.sendParticles(ParticleTypes.SMOKE, worldPosition.getX() + 0.5, worldPosition.getY() + 0.2,
                            worldPosition.getZ() + 0.5, 4, 0.2, 0.05, 0.2, 0.01);
                    level.playSound(null, worldPosition, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.25f, 1.8f);
                }
                return false;
            }
            cooldownTicks = Math.max(0, ChronoFieldConfig.get().chronoRuneCooldownTicks);
            if (cooldownTicks > 0 && state.hasProperty(ChronoRuneBlock.READY) && state.getValue(ChronoRuneBlock.READY)) {
                level.setBlock(worldPosition, state.setValue(ChronoRuneBlock.READY, false), Block.UPDATE_CLIENTS);
            }
            setChanged();
        }

        UUID exemptId = (ownerExempt && owner != null) ? owner : null;
        Vec3 center = new Vec3(worldPosition.getX() + 0.5, worldPosition.getY() + 1.0, worldPosition.getZ() + 0.5);
        ChronoFieldManager.get(level).triggerOrRefreshRuneField(
                fieldIdFor(worldPosition), center, spec.radius(), spec.mode(), spec.scale(), spec.durationTicks(), exemptId);

        if (fizzleCooldown <= 0) {
            fizzleCooldown = 8;
            level.sendParticles(runeMode == ChronoRuneBlock.MODE_STASIS ? ParticleTypes.SNOWFLAKE
                            : (runeMode == ChronoRuneBlock.MODE_ACCEL ? ParticleTypes.FLAME : ParticleTypes.REVERSE_PORTAL),
                    worldPosition.getX() + 0.5, worldPosition.getY() + 0.35, worldPosition.getZ() + 0.5,
                    12, 0.45, 0.2, 0.45, 0.04);
            level.playSound(null, worldPosition, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS,
                    0.8f, runeMode == ChronoRuneBlock.MODE_ACCEL ? 1.5f : (runeMode == ChronoRuneBlock.MODE_SLOW ? 0.65f : 1.0f));
        }
        return true;
    }

    private static boolean consumeFlux(ServerLevel level, BlockPos pos, double cost) {
        if (cost <= 0.0) return true;
        List<TemporalCapacitorBlockEntity> sources = new ArrayList<>();
        List<BlockPos> sourceRelays = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        double total = 0.0;

        for (Direction dir : Direction.values()) {
            BlockPos neighbor = pos.relative(dir);
            if (level.isLoaded(neighbor) && level.getBlockEntity(neighbor) instanceof TemporalCapacitorBlockEntity cap) {
                seen.add(neighbor.immutable());
                sources.add(cap);
                sourceRelays.add(null);
                total += cap.getStoredFlux();
            }
        }
        if (total < cost && FluxRelayBlockEntity.hasAnyRelays(level)) {
            List<TemporalCapacitorBlockEntity> wireless = new ArrayList<>();
            List<BlockPos> beamSources = new ArrayList<>();
            FluxRelayBlockEntity.collectWirelessCapacitors(level, pos, seen, wireless, beamSources);
            for (int i = 0; i < wireless.size(); i++) {
                TemporalCapacitorBlockEntity cap = wireless.get(i);
                sources.add(cap);
                sourceRelays.add(i < beamSources.size() ? beamSources.get(i) : null);
                total += cap.getStoredFlux();
            }
        }
        if (total < cost) return false;

        long gameTime = level.getGameTime();
        double remaining = cost;
        for (int i = 0; i < sources.size() && remaining > 0.0; i++) {
            TemporalCapacitorBlockEntity cap = sources.get(i);
            double taken = cap.drainFlux(remaining);
            if (taken > 0.0) {
                remaining -= taken;
                BlockPos relayPos = sourceRelays.get(i);
                if (relayPos != null && level.isLoaded(relayPos)
                        && level.getBlockEntity(relayPos) instanceof FluxRelayBlockEntity relay) {
                    relay.markTransfer(gameTime);
                    FluxRelayBlockEntity.spawnTransferBeam(level, cap.getBlockPos(), relayPos);
                    FluxRelayBlockEntity.spawnTransferBeam(level, relayPos, pos);
                }
            }
        }
        return true;
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, ChronoRuneBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        if (be.fizzleCooldown > 0) be.fizzleCooldown--;
        if (be.cooldownTicks > 0) {
            be.cooldownTicks--;
            if (be.cooldownTicks == 0) {
                if (state.hasProperty(ChronoRuneBlock.READY) && !state.getValue(ChronoRuneBlock.READY)) {
                    serverLevel.setBlock(pos, state.setValue(ChronoRuneBlock.READY, true), Block.UPDATE_CLIENTS);
                }
                serverLevel.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.35f, 1.4f);
                be.setChanged();
            }
        }
        // Redstone rising edge also triggers the rune (great for parkour & traps)
        boolean powered = serverLevel.hasNeighborSignal(pos);
        if (powered && !be.lastRedstonePowered) {
            be.tryTrigger(serverLevel, state, null);
        }
        be.lastRedstonePowered = powered;
    }

    @Override
    public void setRemoved() {
        if (this.level instanceof ServerLevel serverLevel) {
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(serverLevel);
            if (mgr != null) mgr.removeField(fieldIdFor(worldPosition));
        }
        super.setRemoved();
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.putBoolean("CreativeOwner", creativeOwner);
        output.putBoolean("OwnerExempt", ownerExempt);
        output.putInt("Cooldown", cooldownTicks);
        if (owner != null) {
            output.putString("Owner", owner.toString());
        }
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        this.creativeOwner = input.getBooleanOr("CreativeOwner", false);
        this.ownerExempt = input.getBooleanOr("OwnerExempt", true);
        this.cooldownTicks = Math.clamp(input.getIntOr("Cooldown", 0), 0, 1200);
        try {
            String raw = input.getStringOr("Owner", "");
            this.owner = raw.isEmpty() ? null : UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            this.owner = null;
        }
    }
}
