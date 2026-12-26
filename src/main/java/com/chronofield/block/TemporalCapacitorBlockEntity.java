package com.chronofield.block;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.world.level.storage.ValueOutput;
import org.jetbrains.annotations.Nullable;

/**
 * Temporal Capacitor BlockEntity:
 * Accumulates Temporal Flux passively over normal time flow, boosted by redstone signals
 * or player XP infusion, and supplies connected Chrono Anchors in Survival mode.
 */
public class TemporalCapacitorBlockEntity extends BlockEntity {
    public static final String KEY_STORED_FLUX = "StoredFlux";
    private static final Map<ServerLevel, Set<BlockPos>> LOADED_CAPACITORS = new WeakHashMap<>();

    private double storedFlux = 0.0;
    private int lastComparatorOutput = -1;
    private double cachedResonanceBonus = 0.0;
    private boolean resonanceInitialized = false;

    public static double getStoredFluxFromStack(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return 0.0;
        double val = data.copyTag().getDoubleOr(KEY_STORED_FLUX, 0.0);
        return Double.isFinite(val) && val > 0.0 ? val : 0.0;
    }

    public TemporalCapacitorBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.TEMPORAL_CAPACITOR_BE, pos, state);
    }

    @Override
    public void setLevel(Level level) {
        super.setLevel(level);
        if (level instanceof ServerLevel sl) {
            LOADED_CAPACITORS.computeIfAbsent(sl, k -> new HashSet<>()).add(this.worldPosition.immutable());
        }
    }

    @Override
    public void setRemoved() {
        if (this.level instanceof ServerLevel sl) {
            Set<BlockPos> set = LOADED_CAPACITORS.get(sl);
            if (set != null) {
                set.remove(this.worldPosition);
                if (set.isEmpty()) LOADED_CAPACITORS.remove(sl);
            }
        }
        super.setRemoved();
    }

    public static Set<BlockPos> getLoadedCapacitors(ServerLevel level) {
        Set<BlockPos> set = LOADED_CAPACITORS.get(level);
        return set == null ? Set.of() : set;
    }

    public static void clearLevel(ServerLevel level) {
        LOADED_CAPACITORS.remove(level);
    }

    public static void clearAll() {
        LOADED_CAPACITORS.clear();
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
        // Refresh passive neighbor resonance once per second (Amethyst Clusters / Budding Amethyst / End Rods)
        if (!be.resonanceInitialized || ((serverLevel.getGameTime() + pos.asLong()) % 20L) == 0L) {
            be.resonanceInitialized = true;
            be.cachedResonanceBonus = computeResonanceBonus(serverLevel, pos);
        }
        charge += be.cachedResonanceBonus;
        be.addFlux(charge);

        // Update lit visual state if needed
        boolean charged = be.getFillRatio() > 0.1;
        if (state.hasProperty(TemporalCapacitorBlock.CHARGED) && state.getValue(TemporalCapacitorBlock.CHARGED) != charged) {
            serverLevel.setBlock(pos, state.setValue(TemporalCapacitorBlock.CHARGED, charged), 3);
        }
    }

    /** Passive Flux/tick bonus from adjacent resonant blocks (Amethyst Cluster +1.5, Budding Amethyst +2.0, End Rod +1.0). */
    private static double computeResonanceBonus(ServerLevel level, BlockPos pos) {
        double bonus = 0.0;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (Direction dir : Direction.values()) {
            cursor.setWithOffset(pos, dir);
            if (!level.isLoaded(cursor)) continue;
            BlockState neighbor = level.getBlockState(cursor);
            if (neighbor.is(Blocks.BUDDING_AMETHYST)) {
                bonus += 2.0;
            } else if (neighbor.is(Blocks.AMETHYST_CLUSTER)) {
                bonus += 1.5;
            } else if (neighbor.is(Blocks.END_ROD)) {
                bonus += 1.0;
            }
        }
        return bonus;
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.putDouble(KEY_STORED_FLUX, storedFlux);
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        double loaded = input.getDoubleOr(KEY_STORED_FLUX, 0.0);
        this.storedFlux = Double.isFinite(loaded) ? Math.clamp(loaded, 0.0, getMaxFlux()) : 0.0;
    }

    @Override
    protected void collectImplicitComponents(DataComponentMap.Builder components) {
        super.collectImplicitComponents(components);
        if (storedFlux >= 1.0) {
            CompoundTag tag = new CompoundTag();
            tag.putDouble(KEY_STORED_FLUX, Math.floor(Math.min(storedFlux, getMaxFlux())));
            components.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        }
    }

    @Override
    protected void applyImplicitComponents(DataComponentGetter components) {
        super.applyImplicitComponents(components);
        CustomData data = components.get(DataComponents.CUSTOM_DATA);
        if (data != null) {
            double val = data.copyTag().getDoubleOr(KEY_STORED_FLUX, 0.0);
            if (Double.isFinite(val) && val > 0.0) {
                this.storedFlux = Math.clamp(val, 0.0, getMaxFlux());
            }
        }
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
