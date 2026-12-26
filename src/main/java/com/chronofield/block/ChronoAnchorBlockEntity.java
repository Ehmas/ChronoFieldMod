package com.chronofield.block;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.AnchorAccess;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.TimeMode;
import com.chronofield.entity.ChronophageEntity;
import com.chronofield.network.ModNetworking;
import com.chronofield.network.OpenAnchorScreenPayload;
import com.chronofield.network.UpdateAnchorPayload;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Chrono Anchor BlockEntity:
 * Owns and synchronizes a ChronoField bound to its world position, manages Redstone behavior
 * (Off / Toggle / Analog Speed / Rewind Pulse), and draws Temporal Flux from adjacent
 * Temporal Capacitors in Survival mode.
 */
public class ChronoAnchorBlockEntity extends BlockEntity {
    public static final int REDSTONE_IGNORE = 0;
    public static final int REDSTONE_TOGGLE = 1;
    public static final int REDSTONE_ANALOG_SPEED = 2;
    public static final int REDSTONE_REWIND_PULSE = 3;
    public static final double STRUCTURE_STASIS_RADIUS = 12.0;

    private String fieldId = "";
    private int redstoneMode = REDSTONE_IGNORE;
    private boolean lastRedstonePowered = false;
    private boolean creativeOwner = false;
    private boolean structureStasis = false;
    @Nullable
    private UUID owner;
    private final TemporalCapacitorBlockEntity[] capacitorScratch = new TemporalCapacitorBlockEntity[6];
    private final List<TemporalCapacitorBlockEntity> wirelessCapacitorCache = new ArrayList<>();
    private final List<BlockPos> wirelessRelayBeamSources = new ArrayList<>();
    private int cachedRelayNetworkVersion = -1;
    private long lastRelayScanTick = -100L;

    public ChronoAnchorBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.CHRONO_ANCHOR_BE, pos, state);
        this.fieldId = defaultFieldId(pos);
    }

    public static String defaultFieldId(BlockPos pos) {
        return "anchor_" + pos.getX() + "_" + pos.getY() + "_" + pos.getZ();
    }

    public String getFieldId() {
        return fieldId;
    }

    public int getRedstoneMode() {
        return redstoneMode;
    }

    public void initializeField(ServerLevel level, @Nullable ServerPlayer placer) {
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        this.creativeOwner = placer != null && placer.isCreative();
        if (placer != null) this.owner = placer.getUUID();
        this.fieldId = defaultFieldId(worldPosition);

        ChronoField field = manager.getField(fieldId);
        if (field == null) {
            field = manager.createSphereField(
                    fieldId,
                    Vec3.atCenterOf(worldPosition),
                    6.0,
                    TimeMode.DILATION,
                    0.25,
                    creativeOwner
            );
            field.setAnchorPos(worldPosition);
            field.setExemptionMode(ExemptionMode.LISTED_ONLY);
            if (placer != null) {
                field.addExemptPlayer(placer.getUUID());
            }
            manager.markDirtyAndSync(field);
        }
        if (placer != null && !creativeOwner && ChronoFieldConfig.get().requireFluxInSurvival) {
            double availableFlux = measureAvailableFlux(level, worldPosition);
            if (availableFlux < field.computeFluxCostPerTick()) {
                field.setStarvedOfFlux(true);
                manager.onFieldOperationalStateChanged(field);
            }
            boolean hasCapacitor = availableFlux > 0.0;
            if (!hasCapacitor) {
                for (Direction dir : Direction.values()) {
                    BlockPos neighbor = worldPosition.relative(dir);
                    if (level.isLoaded(neighbor) && level.getBlockEntity(neighbor) instanceof TemporalCapacitorBlockEntity) {
                        hasCapacitor = true;
                        break;
                    }
                }
            }
            if (!hasCapacitor) {
                placer.sendOverlayMessage(Component.translatable("message.chronofield.anchor_needs_capacitor"));
            }
        }
        setChanged();
    }

    private static double measureAvailableFlux(ServerLevel level, BlockPos pos) {
        double total = 0.0;
        Set<BlockPos> seen = new HashSet<>();
        for (Direction dir : Direction.values()) {
            BlockPos neighbor = pos.relative(dir);
            if (level.isLoaded(neighbor) && level.getBlockEntity(neighbor) instanceof TemporalCapacitorBlockEntity cap) {
                seen.add(neighbor.immutable());
                total += cap.getStoredFlux();
            }
        }
        if (FluxRelayBlockEntity.hasAnyRelays(level)) {
            List<TemporalCapacitorBlockEntity> wireless = new ArrayList<>();
            FluxRelayBlockEntity.collectWirelessCapacitors(level, pos, seen, wireless, null);
            for (TemporalCapacitorBlockEntity cap : wireless) {
                total += cap.getStoredFlux();
            }
        }
        return total;
    }

    /** Creates the free, all-players-exempt Stasis field for a structure-spawned watchtower Anchor. */
    public void ensureStructureStasisField(ServerLevel level) {
        if (!structureStasis) return;
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        if (manager.getField(fieldId) != null) return;
        ChronoField field = manager.createSphereField(
                fieldId,
                Vec3.atCenterOf(worldPosition),
                STRUCTURE_STASIS_RADIUS,
                TimeMode.STASIS,
                0.0,
                false
        );
        field.setAnchorPos(worldPosition);
        field.setExemptionMode(ExemptionMode.ALL_PLAYERS);
        field.setStructurePowered(true);
        manager.markDirtyAndSync(field);
    }

    public boolean isStructureStasis() {
        return structureStasis;
    }

    @Nullable
    public ChronoField getOrCreateField(ServerLevel level) {
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        ChronoField field = manager.getField(fieldId);
        if (field == null) {
            if (structureStasis) {
                ensureStructureStasisField(level);
                return manager.getField(fieldId);
            }
            field = manager.createSphereField(fieldId, Vec3.atCenterOf(worldPosition), 6.0, TimeMode.DILATION, 0.25, creativeOwner);
            field.setAnchorPos(worldPosition);
        }
        return field;
    }

    public boolean hasLivingBoundChronophage(ServerLevel level) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        ChronoField field = manager != null ? manager.getField(fieldId) : null;
        if (field == null || !field.isOperational()) return false;
        AABB search = field.getBoundingBox().inflate(1.0);
        for (ChronophageEntity mob : level.getEntitiesOfClass(ChronophageEntity.class, search)) {
            if (mob.isAlive() && mob.isInsideField(field)) return true;
        }
        return false;
    }

    /** Spawn protection, ownership, living Chronophage lock, and active Rift override. */
    public boolean mayConfigure(ServerPlayer player) {
        boolean allowed = player.level().mayInteract(player, worldPosition) && AnchorAccess.mayConfigure(
                owner, player.getUUID(), player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER),
                ChronoFieldConfig.get().anchorOwnerOnly);
        if (!allowed) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.anchor_locked"));
            return false;
        }
        ServerLevel level = player.level();
        if (hasLivingBoundChronophage(level)) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.anchor_locked_chronophage"));
            return false;
        }
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        ChronoField field = manager != null ? manager.getField(fieldId) : null;
        if (field != null && field.isSuppressedByRift()) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.anchor_locked_rift"));
            return false;
        }
        return true;
    }

    public boolean applyCustomBoxBounds(ServerLevel level, BlockPos p1, BlockPos p2, ServerPlayer player) {
        if (!mayConfigure(player)) return false;
        ChronoField field = getOrCreateField(level);
        if (field == null) return false;
        double minX = Math.min(p1.getX(), p2.getX());
        double minY = Math.min(p1.getY(), p2.getY());
        double minZ = Math.min(p1.getZ(), p2.getZ());
        double maxX = Math.max(p1.getX(), p2.getX()) + 1.0;
        double maxY = Math.max(p1.getY(), p2.getY()) + 1.0;
        double maxZ = Math.max(p1.getZ(), p2.getZ()) + 1.0;

        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        double maxSpan = (player.isCreative() || field.isCreativeMode())
                ? cfg.maxCreativeRadius * 2.0
                : cfg.maxSurvivalRadius * 2.0;

        if ((maxX - minX) > maxSpan) maxX = minX + maxSpan;
        if ((maxY - minY) > maxSpan) maxY = minY + maxSpan;
        if ((maxZ - minZ) > maxSpan) maxZ = minZ + maxSpan;

        AABB bounds = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
        // Without this a survival player could freeze or loop any place in the world from afar
        double reach = cfg.maxSurvivalRadius;
        if (!player.isCreative() && !field.isCreativeMode()
                && bounds.distanceToSqr(Vec3.atCenterOf(worldPosition)) > reach * reach) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.bounds_too_far"));
            return false;
        }

        beforeBoundsChange(player.level(), field, FieldShape.BOX, bounds);
        field.setBoxBounds(bounds);
        ChronoFieldManager.get(level).reindexField(field);
        setChanged();
        return true;
    }

    /**
     * A recording belongs to the place it was made in: played or rewound from a field that has moved off it,
     * it would keep restoring blocks nothing there protects from being taken for good.
     */
    private static void beforeBoundsChange(ServerLevel level, ChronoField field, FieldShape shape, AABB next) {
        AABB now = field.getBoundingBox();
        if (field.getShape() == shape && now.getMinPosition().distanceToSqr(next.getMinPosition()) < 1.0e-6
                && now.getMaxPosition().distanceToSqr(next.getMaxPosition()) < 1.0e-6) return;
        field.getLoopRecorder().forget(level);
        field.getCausalityRecorder().forget(level);
    }

    public void openScreenFor(ServerPlayer player) {
        if (!mayConfigure(player)) return;
        ServerLevel level = player.level();
        ChronoField field = getOrCreateField(level);
        if (field == null) return;

        // Reconfiguring a structure-spawned Anchor converts it into a normal Survival Anchor (no free flux exploit)
        if (this.structureStasis || field.isStructurePowered()) {
            this.structureStasis = false;
            field.setStructurePowered(false);
        }

        ChronoFieldManager manager = ChronoFieldManager.get(level);
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        boolean isCreative = field.isCreativeMode() || player.isCreative();
        int maxRadius = Math.max(3, isCreative ? cfg.maxCreativeRadius : cfg.maxSurvivalRadius);
        OpenAnchorScreenPayload payload = new OpenAnchorScreenPayload(
                worldPosition,
                field.getId(),
                field.getMode(),
                field.getShape(),
                field.getRadius(),
                field.getConfiguredTimeScale(),
                field.getExemptionMode(),
                field.getExemptPlayers().contains(player.getUUID()),
                redstoneMode,
                field.isActive(),
                isCreative,
                field.getLoopRecorder().getDurationTicks(),
                field.getLastReportedFlux(),
                field.getLastReportedMaxFlux(),
                field.getCausalityRecorder().recordedTickCount(),
                field.getMaxRewindTicks(),
                field.getRewindSpeed(),
                field.isAutoRewindOnExplosion(),
                field.getPriority(),
                field.getLoopRecorder().getRecordedLayerCount(),
                field.getLoopRecorder().getMaxLayers(),
                field.getLoopRecorder().getState().name(),
                field.getVisibility(),
                field.getFilterMode(),
                List.copyOf(field.getFilteredEntityTypes()),
                field.getLinkedRedstoneFieldId() != null ? field.getLinkedRedstoneFieldId() : "",
                manager.countLinkedFollowers(field.getId()),
                field.getLoopRecorder().isWorkerMode(),
                maxRadius,
                field.getPulseScaleA(),
                field.getPulseScaleB(),
                field.getPulseIntervalTicks(),
                field.getAnchorOffset()
        );
        ModNetworking.sendToPlayer(player, payload);
    }

    public void handleConfigUpdate(ServerPlayer player, UpdateAnchorPayload payload) {
        if (!mayConfigure(player)) return;
        ServerLevel level = player.level();
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        ChronoField field = getOrCreateField(level);
        if (field == null) return;

        // Reconfiguring a structure-spawned Anchor converts it into a normal Survival Anchor (no free flux exploit)
        if (this.structureStasis || field.isStructurePowered()) {
            this.structureStasis = false;
            field.setStructurePowered(false);
        }

        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        int maxRadius = (player.isCreative() || field.isCreativeMode()) ? cfg.maxCreativeRadius : cfg.maxSurvivalRadius;
        double requestedRadius = Double.isFinite(payload.radius()) ? payload.radius() : field.getRadius();
        double clampedRadius = Math.max(2.0, Math.min(maxRadius, requestedRadius));

        this.redstoneMode = Math.floorMod(payload.redstoneMode(), 4);
        if (!payload.active() && field.getMode() == TimeMode.REWIND) {
            field.getCausalityRecorder().releaseRewoundEntities(level);
            field.finishRewind();
        }
        field.setActive(payload.active());
        field.setExemptionMode(payload.exemptionMode());
        field.getLoopRecorder().setDurationTicks(payload.loopDurationTicks());
        field.getLoopRecorder().setMaxLayers(payload.loopMaxLayers(), level);
        field.setMaxRewindTicks(payload.maxRewindTicks());
        field.setRewindSpeed(payload.rewindSpeed());
        field.setAutoRewindOnExplosion(payload.autoRewindOnExplosion());
        field.setPriority(Math.clamp(payload.priority(), -5, 10));
        field.setVisibility(payload.visibility());
        field.setFilterMode(payload.filterMode());
        List<net.minecraft.resources.Identifier> validFilters = new java.util.ArrayList<>(payload.filteredEntities().size());
        for (net.minecraft.resources.Identifier id : payload.filteredEntities()) {
            if (net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.containsKey(id)) {
                validFilters.add(id);
            }
        }
        field.setFilteredEntityTypes(validFilters);
        if (Double.isFinite(payload.pulseScaleA())) field.setPulseScaleA(payload.pulseScaleA());
        if (Double.isFinite(payload.pulseScaleB())) field.setPulseScaleB(payload.pulseScaleB());
        field.setPulseIntervalTicks(payload.pulseIntervalTicks());

        Vec3i offset = payload.offset();
        if (payload.shape() == FieldShape.SPHERE) {
            Vec3i o = ChronoField.clampAnchorOffset(FieldShape.SPHERE, offset, clampedRadius, clampedRadius, clampedRadius);
            Vec3 center = Vec3.atCenterOf(worldPosition.offset(o));
            double size = clampedRadius * 2.0;
            beforeBoundsChange(level, field, FieldShape.SPHERE, AABB.ofSize(center, size, size, size));
            field.setSphereBounds(center, clampedRadius);
        } else if (field.getShape() != FieldShape.BOX
                || (Math.abs(field.getRadius() - requestedRadius) > 0.01 && Math.abs(field.getRadius() - clampedRadius) > 0.01)
                || field.getRadius() > maxRadius + 0.01) {
            Vec3i o = ChronoField.clampAnchorOffset(FieldShape.BOX, offset, clampedRadius, clampedRadius, clampedRadius);
            double size = clampedRadius * 2.0;
            AABB box = AABB.ofSize(Vec3.atCenterOf(worldPosition.offset(o)), size, size, size);
            beforeBoundsChange(level, field, FieldShape.BOX, box);
            field.setBoxBounds(box);
        } else if (!offset.equals(field.getAnchorOffset())) {
            // A Phase Caliper box keeps its exact shape: it is only translated by whole blocks
            AABB box = field.getBoundingBox();
            Vec3i o = ChronoField.clampAnchorOffset(FieldShape.BOX, offset,
                    box.getXsize() * 0.5, box.getYsize() * 0.5, box.getZsize() * 0.5);
            Vec3i move = o.subtract(field.getAnchorOffset());
            AABB moved = box.move(move.getX(), move.getY(), move.getZ());
            beforeBoundsChange(level, field, FieldShape.BOX, moved);
            field.setBoxBounds(moved);
        }

        // Anchor GUI can never assign the special ANOMALY mode (Temporal Rift only)
        TimeMode requestedMode = payload.mode() == TimeMode.ANOMALY ? field.getMode() : payload.mode();

        switch (payload.action()) {
            case APPLY_SETTINGS -> {
                if (field.getMode() == TimeMode.LOOP && requestedMode != TimeMode.LOOP) {
                    field.getLoopRecorder().stop(level);
                }
                if (field.getMode() == TimeMode.REWIND && requestedMode != TimeMode.REWIND) {
                    field.getCausalityRecorder().releaseRewoundEntities(level);
                }
                if (requestedMode != TimeMode.REWIND && requestedMode != TimeMode.ANOMALY) {
                    field.setMode(requestedMode);
                    if (requestedMode == TimeMode.PULSE) {
                        field.updatePulsePhase(level.getGameTime());
                        field.syncPulseEffectiveScaleImmediate();
                    }
                    if (Double.isFinite(payload.timeScale())) field.setConfiguredTimeScale(payload.timeScale());
                    manager.propagateChainModeAndStatus(field);
                } else {
                    manager.propagateChainModeAndStatus(field);
                }
            }
            case TRIGGER_REWIND -> {
                int recorded = field.getCausalityRecorder().recordedTickCount();
                if (recorded <= 0) {
                    player.sendOverlayMessage(Component.translatable("message.chronofield.rewind_empty"));
                    break;
                }
                if (field.getMode() == TimeMode.LOOP) {
                    field.getLoopRecorder().stop(level);
                }
                double speed = field.getRewindSpeed();
                int rewindTicks = Math.max(1, (int) Math.ceil(recorded / Math.abs(speed)));
                field.setActive(true);
                field.startRewind(rewindTicks, speed);
                int chainCount = manager.propagateChainRewind(field, rewindTicks, speed);
                if (chainCount > 0) {
                    player.sendOverlayMessage(Component.translatable("message.chronofield.chain_rewind_triggered", chainCount + 1));
                }
            }
            case CLEAR_REWIND_HISTORY -> {
                if (field.getMode() == TimeMode.REWIND) {
                    field.getCausalityRecorder().releaseRewoundEntities(level);
                    field.finishRewind();
                }
                field.cancelPendingAutoRewind();
                field.getCausalityRecorder().clear();
                manager.propagateChainClearHistory(field);
                player.sendOverlayMessage(Component.translatable("message.chronofield.rewind_cleared"));
            }
            case LOOP_RECORD -> {
                if (field.getMode() == TimeMode.REWIND) {
                    field.getCausalityRecorder().releaseRewoundEntities(level);
                }
                field.setActive(true);
                field.setMode(TimeMode.LOOP);
                field.getLoopRecorder().startRecording(level, field, payload.loopDurationTicks());
            }
            case LOOP_PLAY -> {
                if (field.getMode() == TimeMode.REWIND) {
                    field.getCausalityRecorder().releaseRewoundEntities(level);
                }
                field.setActive(true);
                field.setMode(TimeMode.LOOP);
                field.getLoopRecorder().startPlayback(level, field);
            }
            case LOOP_STOP -> {
                field.getLoopRecorder().stop(level);
            }
            case TOGGLE_GHOST_WORKERS ->
                    field.getLoopRecorder().setWorkerMode(!field.getLoopRecorder().isWorkerMode(), level);
            case TOGGLE_SELF_EXEMPT -> {
                if (field.getExemptPlayers().contains(player.getUUID())) {
                    field.removeExemptPlayer(player.getUUID());
                } else {
                    field.addExemptPlayer(player.getUUID());
                }
            }
        }

        if (cfg.requireFluxInSurvival && !field.isCreativeMode()) {
            double cost = field.computeFluxCostPerTick();
            field.setStarvedOfFlux(cost > 0.0 && measureAvailableFlux(level, worldPosition) < cost);
        } else {
            field.setStarvedOfFlux(false);
        }

        manager.reindexField(field);
        setChanged();
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, ChronoAnchorBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        ChronoFieldManager manager = ChronoFieldManager.get(serverLevel);
        ChronoField field = manager.getField(be.fieldId);
        if (field == null) {
            field = be.getOrCreateField(serverLevel);
            if (field == null) return;
        }

        // 1. Redstone control (unless controlled externally by a Chrono-Link, overridden by a Rift, or locked by a Chronophage)
        int signal = serverLevel.getBestNeighborSignal(pos);
        boolean powered = signal > 0;
        boolean wouldAct = switch (be.redstoneMode) {
            case REDSTONE_TOGGLE -> field.isActive() != powered;
            case REDSTONE_ANALOG_SPEED -> signal != field.getRedstoneOverridePower();
            case REDSTONE_REWIND_PULSE -> powered && !be.lastRedstonePowered;
            default -> false;
        };
        if (field.getLinkedRedstoneFieldId() == null && !field.isSuppressedByRift()) {
            if (be.redstoneMode == REDSTONE_IGNORE) {
                field.setRedstoneOverridePower(-1);
            } else if (wouldAct && !be.hasLivingBoundChronophage(serverLevel)) {
                switch (be.redstoneMode) {
                    case REDSTONE_TOGGLE -> {
                        field.setRedstoneOverridePower(-1);
                        if (!powered && field.getMode() == TimeMode.REWIND) {
                            field.getCausalityRecorder().releaseRewoundEntities(serverLevel);
                            field.finishRewind();
                        }
                        field.setActive(powered);
                        manager.markDirtyAndSync(field);
                        manager.propagateChainModeAndStatus(field);
                    }
                    case REDSTONE_ANALOG_SPEED -> field.setRedstoneOverridePower(signal);
                    case REDSTONE_REWIND_PULSE -> {
                        field.setRedstoneOverridePower(-1);
                        int rec = field.getCausalityRecorder().recordedTickCount();
                        if (rec > 5) {
                            if (field.getMode() == TimeMode.LOOP) {
                                field.getLoopRecorder().stop(serverLevel);
                            }
                            double speed = field.getRewindSpeed();
                            int rewindTicks = Math.max(1, (int) Math.ceil(rec / Math.abs(speed)));
                            field.setActive(true);
                            field.startRewind(rewindTicks, speed);
                            manager.broadcastFieldSync(field);
                            manager.propagateChainRewind(field, rewindTicks, speed);
                        }
                    }
                }
            } else if (!wouldAct && be.redstoneMode != REDSTONE_ANALOG_SPEED && field.getRedstoneOverridePower() != -1) {
                field.setRedstoneOverridePower(-1);
            }
        }
        be.lastRedstonePowered = powered;

        // 2. Survival Temporal Flux consumption from adjacent AND wirelessly relayed Temporal Capacitors
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        double totalFlux = 0.0;
        double maxFlux = 0.0;
        int capCount = 0;
        for (Direction dir : Direction.values()) {
            BlockPos neighbor = pos.relative(dir);
            if (!serverLevel.isLoaded(neighbor)) continue;
            BlockEntity neighborBe = serverLevel.getBlockEntity(neighbor);
            if (neighborBe instanceof TemporalCapacitorBlockEntity cap) {
                be.capacitorScratch[capCount++] = cap;
                totalFlux += cap.getStoredFlux();
                maxFlux += cap.getMaxFlux();
            }
        }
        long gameTime = serverLevel.getGameTime();
        if (FluxRelayBlockEntity.hasAnyRelays(serverLevel)) {
            int netVer = FluxRelayBlockEntity.getNetworkVersion(serverLevel);
            if (netVer != be.cachedRelayNetworkVersion || (gameTime - be.lastRelayScanTick) >= 20L) {
                be.cachedRelayNetworkVersion = netVer;
                be.lastRelayScanTick = gameTime;
                be.wirelessCapacitorCache.clear();
                be.wirelessRelayBeamSources.clear();
                Set<BlockPos> seen = new HashSet<>();
                for (int i = 0; i < capCount; i++) {
                    seen.add(be.capacitorScratch[i].getBlockPos());
                }
                FluxRelayBlockEntity.collectWirelessCapacitors(
                        serverLevel, pos, seen, be.wirelessCapacitorCache, be.wirelessRelayBeamSources);
            }
            for (int i = be.wirelessCapacitorCache.size() - 1; i >= 0; i--) {
                TemporalCapacitorBlockEntity wcap = be.wirelessCapacitorCache.get(i);
                if (wcap.isRemoved() || !serverLevel.isLoaded(wcap.getBlockPos())) {
                    be.wirelessCapacitorCache.remove(i);
                    be.wirelessRelayBeamSources.remove(i);
                    continue;
                }
                totalFlux += wcap.getStoredFlux();
                maxFlux += wcap.getMaxFlux();
            }
        } else if (!be.wirelessCapacitorCache.isEmpty()) {
            be.wirelessCapacitorCache.clear();
            be.wirelessRelayBeamSources.clear();
            be.cachedRelayNetworkVersion = -1;
        }
        field.setFluxTelemetry(totalFlux, maxFlux);

        boolean wasStarved = field.isStarvedOfFlux();
        if (cfg.requireFluxInSurvival && !field.isCreativeMode()) {
            double cost = field.computeFluxCostPerTick();
            if (cost > 0.0) {
                if (totalFlux >= cost) {
                    double remaining = cost;
                    for (int i = 0; i < capCount && remaining > 0.0; i++) {
                        remaining -= be.capacitorScratch[i].drainFlux(remaining);
                    }
                    boolean showBeam = (gameTime % 10L == 0L);
                    for (int i = 0; i < be.wirelessCapacitorCache.size() && remaining > 0.0; i++) {
                        TemporalCapacitorBlockEntity wcap = be.wirelessCapacitorCache.get(i);
                        double taken = wcap.drainFlux(remaining);
                        if (taken > 0.0) {
                            remaining -= taken;
                            BlockPos relayPos = be.wirelessRelayBeamSources.get(i);
                            if (serverLevel.isLoaded(relayPos)
                                    && serverLevel.getBlockEntity(relayPos) instanceof FluxRelayBlockEntity relay) {
                                relay.markTransfer(gameTime);
                            }
                            if (showBeam) {
                                FluxRelayBlockEntity.spawnTransferBeam(serverLevel, wcap.getBlockPos(), relayPos);
                                FluxRelayBlockEntity.spawnTransferBeam(serverLevel, relayPos, pos);
                            }
                        }
                    }
                    field.setStarvedOfFlux(false);
                } else {
                    field.setStarvedOfFlux(true);
                }
            } else {
                field.setStarvedOfFlux(false);
            }
        } else {
            field.setStarvedOfFlux(false);
        }
        if (field.isStarvedOfFlux() != wasStarved) {
            if (!field.isOperational() && field.getCausalityRecorder().hasHeldRewoundEntities()) {
                field.getCausalityRecorder().releaseRewoundEntities(serverLevel);
            }
            manager.onFieldOperationalStateChanged(field);
        }
        for (int i = 0; i < capCount; i++) {
            be.capacitorScratch[i] = null;
        }

        // 3. Sync blockstate ACTIVE property for lighting/visuals
        boolean visuallyActive = field.isOperational();
        if (state.hasProperty(ChronoAnchorBlock.ACTIVE) && state.getValue(ChronoAnchorBlock.ACTIVE) != visuallyActive) {
            serverLevel.setBlock(pos, state.setValue(ChronoAnchorBlock.ACTIVE, visuallyActive), 3);
        }
    }

    public int getComparatorOutput(ServerLevel level) {
        ChronoField field = ChronoFieldManager.get(level).getField(fieldId);
        if (field == null || !field.isOperational()) return 0;
        return switch (field.getMode()) {
            case STASIS -> 15;
            case REWIND -> 12;
            case ANOMALY -> 15;
            case LOOP -> Math.max(1, (int) Math.round(field.getLoopRecorder().getProgress() * 15.0));
            case PULSE -> field.getEffectiveTimeScale() <= 0.0 ? 15
                    : Math.max(1, Math.min(15, (int) Math.round(field.getEffectiveTimeScale() * 4.0)));
            case KINETIC, DILATION -> Math.max(1, Math.min(15, (int) Math.round(field.getEffectiveTimeScale() * 4.0)));
        };
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.putString("FieldId", fieldId);
        output.putInt("RedstoneMode", redstoneMode);
        output.putBoolean("CreativeOwner", creativeOwner);
        if (structureStasis) output.putBoolean("StructureStasis", true);
        if (owner != null) output.putString("Owner", owner.toString());
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        String loadedId = input.getStringOr("FieldId", "");
        this.fieldId = loadedId.isEmpty() ? defaultFieldId(worldPosition) : loadedId;
        this.redstoneMode = input.getIntOr("RedstoneMode", REDSTONE_IGNORE);
        this.creativeOwner = input.getBooleanOr("CreativeOwner", false);
        this.structureStasis = input.getBooleanOr("StructureStasis", false);
        try {
            String stored = input.getStringOr("Owner", "");
            this.owner = stored.isEmpty() ? null : UUID.fromString(stored);
        } catch (IllegalArgumentException e) {
            this.owner = null;
        }
        if (this.structureStasis && this.level instanceof ServerLevel serverLevel) {
            ensureStructureStasisField(serverLevel);
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderGetter.Provider registries) {
        CompoundTag tag = saveWithoutMetadata(registries);
        tag.remove("Owner");
        return tag;
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
