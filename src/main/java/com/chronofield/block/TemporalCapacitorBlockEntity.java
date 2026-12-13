package com.chronofield.block;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jetbrains.annotations.Nullable;

/**
 * Temporal Capacitor BlockEntity:
 * Accumulates Temporal Flux passively over normal time flow, boosted by redstone signals
 * or player XP infusion, and supplies connected Chrono Anchors in Survival mode.
 */
public class TemporalCapacitorBlockEntity extends BlockEntity {
    private double storedFlux = 2000.0; // Start with modest initial charge for immediate testing
    private int lastComparatorOutput = -1;

    public TemporalCapacitorBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.TEMPORAL_CAPACITOR_BE, pos, state);
    }

    public double getStoredFlux() {
        return storedFlux;
    }

    public double getMaxFlux() {
        return Math.max(100.0, ChronoFieldConfig.get().capacitorMaxFlux);
    }

    public double getFillRatio() {
        return Math.max(0.0, Math.min(1.0, storedFlux / getMaxFlux()));
    }

    public int getComparatorOutput() {
        return (int) Math.round(getFillRatio() * 15.0);
    }

    private void markFluxChanged() {
        int comp = getComparatorOutput();
        if (comp != lastComparatorOutput) {
            lastComparatorOutput = comp;
            setChanged();
        } else if (this.level != null) {
            // Mark chunk dirty for persistence without triggering comparator updates every tick
            this.level.blockEntityChanged(this.worldPosition);
        }
    }

    public double addFlux(double amount) {
        if (amount <= 0.0) return 0.0;
        double max = getMaxFlux();
        double before = storedFlux;
        storedFlux = Math.min(max, storedFlux + amount);
        double added = storedFlux - before;
        if (added > 0.0) {
            markFluxChanged();
        }
        return added;
    }

    public double drainFlux(double requested) {
        if (requested <= 0.0 || storedFlux <= 0.0) return 0.0;
        double taken = Math.min(storedFlux, requested);
        storedFlux -= taken;
        if (taken > 0.0) {
            markFluxChanged();
        }
        return taken;
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, TemporalCapacitorBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        ChronoFieldConfig cfg = ChronoFieldConfig.get();

        double charge = cfg.capacitorPassiveChargePerTick;
        int redstonePower = serverLevel.getBestNeighborSignal(pos);
        if (redstonePower > 0) {
            charge += redstonePower * cfg.capacitorRedstoneBonusPerPower;
        }
        be.addFlux(charge);

        // Update lit visual state if needed
        boolean charged = be.getFillRatio() > 0.1;
        if (state.hasProperty(TemporalCapacitorBlock.CHARGED) && state.getValue(TemporalCapacitorBlock.CHARGED) != charged) {
            serverLevel.setBlock(pos, state.setValue(TemporalCapacitorBlock.CHARGED, charged), 3);
        }
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.putDouble("StoredFlux", storedFlux);
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        this.storedFlux = Math.max(0.0, input.getDoubleOr("StoredFlux", 0.0));
    }

    @Override
    public CompoundTag getUpdateTag(HolderGetter.Provider registries) {
        return saveWithoutMetadata(registries);
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
