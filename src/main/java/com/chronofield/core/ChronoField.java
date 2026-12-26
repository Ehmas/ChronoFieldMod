package com.chronofield.core;

import com.chronofield.ChronoFieldMod;
import com.chronofield.causality.CausalityRecorder;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.loop.LoopRecorder;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Core data & runtime state of a single Chrono-Field.
 */
public final class ChronoField {
    private final String id;
    private final long createdOrder;

    // Geometry
    private FieldShape shape;
    private Vec3 center;
    private double radius;
    private double radiusSq;
    private double cx, cy, cz;
    private double minX, minY, minZ, maxX, maxY, maxZ;
    private AABB box;

    // Temporal configuration
    private TimeMode mode;
    private double configuredTimeScale; // 0.05..4.0 for DILATION, 0.0 for STASIS, -1.0..-2.0 for REWIND, 1.0 for LOOP
    private double effectiveTimeScale;  // After redstone link, flux availability, and TPS budget throttling
    private boolean active = true;
    private boolean creativeMode = false; // Creative / command fields bypass survival flux & volume limits
    private boolean structurePowered = false; // Worldgen structure-spawned Stasis: no flux/stress, cleared on player edit
    private int priority = 0;
    private FieldVisibility visibility = FieldVisibility.FULL;

    // Exemption
    private ExemptionMode exemptionMode = ExemptionMode.LISTED_ONLY;
    private final Set<UUID> exemptPlayers = new HashSet<>();

    // Target Entity Filter (defaults to ALL -> zero-cost short-circuit)
    public static final int MAX_FILTERED_ENTITY_TYPES = 64;
    private TargetFilterMode filterMode = TargetFilterMode.ALL;
    private final Set<Identifier> filteredEntityTypes = new LinkedHashSet<>();
    // Entity-only pocket fields (e.g. Fast-Forward Arrow bubble) leave blocks at normal 1.0x speed
    private boolean entityOnly = false;

    // Optional binding to a ChronoAnchor block and Chrono-Link
    @Nullable
    private BlockPos anchorPos;
    @Nullable
    private String linkedRedstoneFieldId;
    private int redstoneOverridePower = -1; // -1 = none, 0..15 from direct analog or Chrono-Link

    // Fractional Tick Accumulator (server-side)
    private double tickAccumulator = 0.0;
    private int ticksToRunThisServerTick = 1;

    // Rewind runtime & per-field settings
    private int rewindRemainingTicks = 0;
    private double rewindAccumulator = 0.0;
    /** Rewinds since a Chronophage last came for this field, up to five; not saved. */
    private int rewindsSinceChronophage;
    /** Accumulated temporal stress (0..100) from non-1.0x modes; 1.0x Dilation never adds stress. Not saved. */
    private double temporalStress = 0.0;
    private int maxRewindTicks = Math.clamp(ChronoFieldConfig.get().maxRingBufferTicks, 100, 3600);
    private double rewindSpeed = -1.0;
    private boolean autoRewindOnExplosion = false;
    private int autoRewindDelayTicks = -1;
    private long autoRewindFirstExplosionTick = -1L;
    private int autoRewindCooldownTicks = 0;
    private TimeMode postRewindMode = TimeMode.DILATION;
    private double postRewindTimeScale = 1.0;

    // Temporary pocket field lifetime (-1 = permanent, >= 0 = auto-expire countdown; skips causality recording!)
    private int temporaryTicksRemaining = -1;

    // Chaotic Temporal Rift (TimeMode.ANOMALY) state
    private long anomalySeed = 0L;
    private int anomalyTick = 0;
    private double anomalyBaseRadius = 8.0;
    // Kinetic (motion-linked / Superhot) dynamic effective scale
    private double kineticEffectiveScale = 0.05;
    // Pulse (metronome) mode: deterministically alternates between phase A and phase B every interval ticks
    private double pulseScaleA = 0.0;
    private double pulseScaleB = 2.0;
    private int pulseIntervalTicks = 60;
    private boolean pulseInPhaseB = false;
    private int pulseTicksUntilSwitch = 60;
    // Smooth radius expansion (Temporal Bell: 0.5 -> 16.0 over 30 ticks)
    private int expandElapsedTicks = 0;
    private int expandDurationTicks = 0;
    private double expandStartRadius = 0.5;
    private double expandTargetRadius = 16.0;
    @Nullable
    private String suppressedByRiftId = null;
    @Nullable
    private String suppressedAnchorFieldId = null;

    // Chunk safety & TPS budget telemetry
    private boolean pausedUnloadedChunk = false;
    private boolean chunkStatusDirty = true;
    private boolean starvedOfFlux = false;
    private boolean overloaded = false;
    private long nanosSpentThisTick = 0L;
    private float lastTickMs = 0.0f;
    private double lastReportedFlux = 0.0;
    private double lastReportedMaxFlux = 0.0;
    @Nullable
    private ChronoFieldManager.ResolvedFieldState cachedResolvedState;

    // Subsystems
    private final CausalityRecorder causalityRecorder = new CausalityRecorder();
    private final LoopRecorder loopRecorder = new LoopRecorder();

    public ChronoField(String id, long createdOrder, FieldShape shape, Vec3 center, double radius, AABB box, TimeMode mode, double timeScale) {
        this.id = id;
        this.createdOrder = createdOrder;
        this.shape = shape;
        this.center = center;
        this.radius = Math.max(1.0, radius);
        this.box = shape == FieldShape.SPHERE
                ? new AABB(center.x - this.radius, center.y - this.radius, center.z - this.radius,
                center.x + this.radius, center.y + this.radius, center.z + this.radius)
                : box;
        syncGeometryCache();
        this.mode = mode;
        this.configuredTimeScale = clampScaleForMode(mode, timeScale);
        this.effectiveTimeScale = this.configuredTimeScale;
        this.causalityRecorder.setMaxTicks(this.maxRewindTicks);
    }

    public static ChronoField createSphere(String id, long order, Vec3 center, double radius, TimeMode mode, double scale) {
        return new ChronoField(id, order, FieldShape.SPHERE, center, radius, AABB.ofSize(center, radius * 2, radius * 2, radius * 2), mode, scale);
    }

    public static ChronoField createBox(String id, long order, AABB box, TimeMode mode, double scale) {
        Vec3 center = box.getCenter();
        double halfDiag = Math.max(1.0, Math.max(box.getXsize(), Math.max(box.getYsize(), box.getZsize())) * 0.5);
        return new ChronoField(id, order, FieldShape.BOX, center, halfDiag, box, mode, scale);
    }

    public static double clampScaleForMode(TimeMode mode, double scale) {
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        return switch (mode) {
            case STASIS -> 0.0;
            case REWIND -> Math.max(-2.0, Math.min(-0.5, scale < 0 ? scale : -1.0));
            case LOOP -> 1.0;
            case ANOMALY -> 1.0;
            case KINETIC -> Math.max(0.5, Math.min(cfg.maxTimeScale, scale));
            case PULSE -> clampPulseScale(scale);
            case DILATION -> Math.max(cfg.minTimeScale, Math.min(cfg.maxTimeScale, scale));
        };
    }

    public static double clampPulseScale(double scale) {
        if (!Double.isFinite(scale) || scale <= 0.0) return 0.0;
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        return Math.max(cfg.minTimeScale, Math.min(cfg.maxTimeScale, scale));
    }

    /** Ease-out cubic interpolation for smooth sphere expansion (e.g. Temporal Bell 1.5s bloom). */
    public static double computeExpandedRadius(double startRadius, double targetRadius, double elapsedTicks, int durationTicks) {
        if (durationTicks <= 0) return targetRadius;
        double u = Math.clamp(elapsedTicks / durationTicks, 0.0, 1.0);
        double inv = 1.0 - u;
        double eased = 1.0 - inv * inv * inv;
        return startRadius + (targetRadius - startRadius) * eased;
    }

    public String getId() {
        return id;
    }

    public long getCreatedOrder() {
        return createdOrder;
    }

    public FieldShape getShape() {
        return shape;
    }

    public Vec3 getCenter() {
        return center;
    }

    public double getRadius() {
        return radius;
    }

    /** Whole blocks from the anchor block centre to the field centre; zero for fields without an anchor. */
    public Vec3i getAnchorOffset() {
        if (anchorPos == null) return Vec3i.ZERO;
        return new Vec3i(
                (int) Math.round(center.x - anchorPos.getX() - 0.5),
                (int) Math.round(center.y - anchorPos.getY() - 0.5),
                (int) Math.round(center.z - anchorPos.getZ() - 0.5));
    }

    /**
     * Limits an anchor offset so the anchor stays inside its own field. A sphere passes its radius as all three
     * half sizes and shrinks the whole vector (truncating toward zero); a box limits each axis on its own.
     */
    public static Vec3i clampAnchorOffset(FieldShape shape, Vec3i offset, double halfX, double halfY, double halfZ) {
        if (shape == FieldShape.BOX) {
            return new Vec3i(
                    clampAxis(offset.getX(), halfX),
                    clampAxis(offset.getY(), halfY),
                    clampAxis(offset.getZ(), halfZ));
        }
        double max = Math.max(0.0, halfX - 1.0);
        double x = offset.getX();
        double y = offset.getY();
        double z = offset.getZ();
        double length = Math.sqrt(x * x + y * y + z * z);
        if (length <= max) return offset;
        return new Vec3i((int) (x * max / length), (int) (y * max / length), (int) (z * max / length));
    }

    private static int clampAxis(int value, double half) {
        int max = (int) Math.max(0.0, half - 1.0);
        return Math.clamp(value, -max, max);
    }

    public void setSphereBounds(Vec3 center, double radius) {
        this.shape = FieldShape.SPHERE;
        this.center = center;
        this.radius = Math.max(1.0, radius);
        recomputeSphereBox();
        syncGeometryCache();
    }

    public void setBoxBounds(AABB box) {
        this.shape = FieldShape.BOX;
        this.box = box;
        this.center = box.getCenter();
        this.radius = Math.max(1.0, Math.max(box.getXsize(), Math.max(box.getYsize(), box.getZsize())) * 0.5);
        syncGeometryCache();
    }

    private void syncGeometryCache() {
        this.cx = this.center.x;
        this.cy = this.center.y;
        this.cz = this.center.z;
        this.radiusSq = this.radius * this.radius;
        this.minX = this.box.minX;
        this.minY = this.box.minY;
        this.minZ = this.box.minZ;
        this.maxX = this.box.maxX;
        this.maxY = this.box.maxY;
        this.maxZ = this.box.maxZ;
    }

    private void recomputeSphereBox() {
        this.box = new AABB(
                center.x - radius, center.y - radius, center.z - radius,
                center.x + radius, center.y + radius, center.z + radius
        );
    }

    public AABB getBoundingBox() {
        return box;
    }

    public double getApproximateVolume() {
        if (shape == FieldShape.SPHERE) {
            return (4.0 / 3.0) * Math.PI * radius * radius * radius;
        }
        return box.getXsize() * box.getYsize() * box.getZsize();
    }

    public boolean contains(double x, double y, double z) {
        if (x < minX || x >= maxX || y < minY || y >= maxY || z < minZ || z >= maxZ) {
            return false;
        }
        if (shape == FieldShape.SPHERE) {
            double dx = x - cx;
            double dy = y - cy;
            double dz = z - cz;
            return (dx * dx + dy * dy + dz * dz) <= radiusSq;
        }
        return true;
    }

    public boolean contains(BlockPos pos) {
        return contains(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
    }

    public TimeMode getMode() {
        return mode;
    }

    public void setMode(TimeMode mode) {
        this.mode = mode;
        if (mode != TimeMode.REWIND) {
            this.rewindRemainingTicks = 0;
            this.rewindAccumulator = 0.0;
        }
        this.configuredTimeScale = clampScaleForMode(mode, this.configuredTimeScale);
    }

    public double getConfiguredTimeScale() {
        return configuredTimeScale;
    }

    public void setConfiguredTimeScale(double scale) {
        this.configuredTimeScale = clampScaleForMode(this.mode, scale);
    }

    public double getEffectiveTimeScale() {
        if (!isOperational()) {
            return 1.0;
        }
        return effectiveTimeScale;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public boolean isOperational() {
        return active && !pausedUnloadedChunk && !starvedOfFlux && suppressedByRiftId == null;
    }

    public boolean isSuppressedByRift() {
        return suppressedByRiftId != null;
    }

    @Nullable
    public String getSuppressedByRiftId() {
        return suppressedByRiftId;
    }

    public void setSuppressedByRiftId(@Nullable String riftId) {
        this.suppressedByRiftId = riftId;
    }

    @Nullable
    public String getSuppressedAnchorFieldId() {
        return suppressedAnchorFieldId;
    }

    public void setSuppressedAnchorFieldId(@Nullable String anchorFieldId) {
        this.suppressedAnchorFieldId = anchorFieldId;
    }

    public boolean isTemporary() {
        return temporaryTicksRemaining >= 0;
    }

    public void setTemporaryTicksRemaining(int ticks) {
        this.temporaryTicksRemaining = ticks;
    }

    public boolean tickTemporaryLifetime() {
        if (temporaryTicksRemaining < 0) return false;
        temporaryTicksRemaining--;
        return temporaryTicksRemaining <= 0;
    }

    public long getAnomalySeed() {
        return anomalySeed;
    }

    public void setAnomalySeed(long anomalySeed) {
        this.anomalySeed = anomalySeed;
    }

    public int getAnomalyTick() {
        return anomalyTick;
    }

    public void setAnomalyTick(int anomalyTick) {
        this.anomalyTick = anomalyTick;
    }

    public double getAnomalyBaseRadius() {
        return anomalyBaseRadius;
    }

    public void setAnomalyBaseRadius(double anomalyBaseRadius) {
        this.anomalyBaseRadius = Math.max(3.0, anomalyBaseRadius);
    }

    public double getKineticEffectiveScale() {
        return kineticEffectiveScale;
    }

    public boolean isEntityOnly() {
        return entityOnly;
    }

    public void setEntityOnly(boolean entityOnly) {
        this.entityOnly = entityOnly;
    }

    public double getPulseScaleA() {
        return pulseScaleA;
    }

    public void setPulseScaleA(double scale) {
        this.pulseScaleA = clampPulseScale(scale);
    }

    public double getPulseScaleB() {
        return pulseScaleB;
    }

    public void setPulseScaleB(double scale) {
        this.pulseScaleB = clampPulseScale(scale);
    }

    public int getPulseIntervalTicks() {
        return pulseIntervalTicks;
    }

    public void setPulseIntervalTicks(int ticks) {
        this.pulseIntervalTicks = Math.clamp(ticks, 20, 400);
    }

    public boolean isPulseInPhaseB() {
        return pulseInPhaseB;
    }

    public int getPulseTicksUntilSwitch() {
        return pulseTicksUntilSwitch;
    }

    public double getActivePulseScale() {
        return pulseInPhaseB ? pulseScaleB : pulseScaleA;
    }

    public boolean isEffectivelyStasis() {
        return mode == TimeMode.STASIS || (mode == TimeMode.PULSE && effectiveTimeScale == 0.0);
    }

    public boolean hasStasisPhase() {
        return mode == TimeMode.STASIS || (mode == TimeMode.PULSE && (pulseScaleA == 0.0 || pulseScaleB == 0.0));
    }

    /** Deterministically updates the active Pulse phase from server world gameTime. Returns true if phase flipped. */
    public boolean updatePulsePhase(long gameTime) {
        int interval = Math.max(20, pulseIntervalTicks);
        long safeTime = Math.max(0L, gameTime);
        boolean nextB = ((safeTime / interval) & 1L) != 0L;
        this.pulseTicksUntilSwitch = interval - (int) (safeTime % interval);
        boolean flipped = (nextB != this.pulseInPhaseB);
        this.pulseInPhaseB = nextB;
        return flipped;
    }

    public int getExpandElapsedTicks() {
        return expandElapsedTicks;
    }

    public int getExpandDurationTicks() {
        return expandDurationTicks;
    }

    public double getExpandStartRadius() {
        return expandStartRadius;
    }

    public double getExpandTargetRadius() {
        return expandTargetRadius;
    }

    public void startExpansion(double startRadius, double targetRadius, int durationTicks) {
        this.expandStartRadius = Math.max(0.5, startRadius);
        this.expandTargetRadius = Math.max(this.expandStartRadius, targetRadius);
        this.expandDurationTicks = Math.max(1, durationTicks);
        this.expandElapsedTicks = 0;
        this.shape = FieldShape.SPHERE;
        this.radius = this.expandStartRadius;
        recomputeSphereBox();
        syncGeometryCache();
    }

    public boolean isExpanding() {
        return expandDurationTicks > 0 && expandElapsedTicks < expandDurationTicks;
    }

    /** Advances smooth expansion by one tick; returns true if radius changed (caller should reindex). */
    public boolean advanceExpansion() {
        if (!isExpanding()) return false;
        this.expandElapsedTicks++;
        double nextR = computeExpandedRadius(expandStartRadius, expandTargetRadius, expandElapsedTicks, expandDurationTicks);
        this.shape = FieldShape.SPHERE;
        this.radius = Math.max(0.5, nextR);
        recomputeSphereBox();
        syncGeometryCache();
        return true;
    }

    /** Smooth asymmetric EMA: speeds up briskly on movement (0.35), brakes smoothly on stop (0.18). */
    public void updateKineticScale(double targetScale) {
        double peak = computeDesiredKineticPeakScale();
        double clamped = Math.clamp(targetScale, 0.05, peak);
        double alpha = clamped > this.kineticEffectiveScale ? 0.35 : 0.18;
        this.kineticEffectiveScale += (clamped - this.kineticEffectiveScale) * alpha;
        if (Math.abs(clamped - this.kineticEffectiveScale) < 0.005) {
            this.kineticEffectiveScale = clamped;
        }
        this.kineticEffectiveScale = Math.clamp(this.kineticEffectiveScale, 0.05, peak);
    }

    public double computeDesiredKineticPeakScale() {
        double desired = computeDesiredDilationScale();
        return Math.max(0.5, desired);
    }

    public boolean isCreativeMode() {
        return creativeMode;
    }

    public void setCreativeMode(boolean creativeMode) {
        this.creativeMode = creativeMode;
    }

    public boolean isStructurePowered() {
        return structurePowered;
    }

    public void setStructurePowered(boolean structurePowered) {
        this.structurePowered = structurePowered;
    }

    public int getPriority() {
        return priority;
    }

    public void setPriority(int priority) {
        this.priority = priority;
    }

    public FieldVisibility getVisibility() {
        return visibility;
    }

    public void setVisibility(FieldVisibility visibility) {
        this.visibility = visibility != null ? visibility : FieldVisibility.FULL;
    }

    public ExemptionMode getExemptionMode() {
        return exemptionMode;
    }

    public void setExemptionMode(ExemptionMode exemptionMode) {
        this.exemptionMode = exemptionMode;
    }

    public Set<UUID> getExemptPlayers() {
        return Collections.unmodifiableSet(exemptPlayers);
    }

    public boolean addExemptPlayer(UUID uuid) {
        return exemptPlayers.add(uuid);
    }

    public boolean removeExemptPlayer(UUID uuid) {
        return exemptPlayers.remove(uuid);
    }

    public void clearExemptPlayers() {
        exemptPlayers.clear();
    }

    /** Whether this field's own rules (Spectator, ALL_PLAYERS, LISTED_ONLY) exempt this player. */
    public boolean isPlayerFieldExempt(Player player) {
        if (player.isSpectator()) return true;
        if (this.mode == TimeMode.ANOMALY) return player.isCreative();
        return switch (exemptionMode) {
            case ALL_PLAYERS -> true;
            case LISTED_ONLY -> exemptPlayers.contains(player.getUUID());
            case NONE -> false;
        };
    }

    /** Whether this player is effectively exempt (by field rules or by wearing Temporal Ward armor / Immunity potion). */
    public boolean isPlayerExempt(Player player) {
        if (this.mode == TimeMode.ANOMALY) return player.isSpectator() || player.isCreative();
        return isPlayerFieldExempt(player) || ModEnchantments.hasTemporalProtection(player);
    }

    public TargetFilterMode getFilterMode() {
        return filterMode;
    }

    public void setFilterMode(TargetFilterMode filterMode) {
        this.filterMode = filterMode != null ? filterMode : TargetFilterMode.ALL;
    }

    public Set<Identifier> getFilteredEntityTypes() {
        return Collections.unmodifiableSet(filteredEntityTypes);
    }

    public void setFilteredEntityTypes(Collection<Identifier> ids) {
        filteredEntityTypes.clear();
        if (ids == null) return;
        for (Identifier id : ids) {
            if (id != null && filteredEntityTypes.size() < MAX_FILTERED_ENTITY_TYPES) {
                filteredEntityTypes.add(id);
            }
        }
    }

    public boolean addFilteredEntityType(Identifier id) {
        if (id == null || filteredEntityTypes.size() >= MAX_FILTERED_ENTITY_TYPES) {
            return false;
        }
        return filteredEntityTypes.add(id);
    }

    public boolean removeFilteredEntityType(Identifier id) {
        return id != null && filteredEntityTypes.remove(id);
    }

    public void clearFilteredEntityTypes() {
        filteredEntityTypes.clear();
    }

    /**
     * Whether this field affects blocks, fluids, random ticks, and BlockEntities.
     * In WHITELIST ("Only listed mobs") and HOSTILES modes, blocks run at normal 1.0x speed.
     */
    public boolean affectsBlocks() {
        return !entityOnly && (filterMode == TargetFilterMode.ALL || filterMode == TargetFilterMode.BLACKLIST);
    }

    /**
     * Whether this field affects the given non-player entity according to TargetFilterMode.
     * Fast O(1) short-circuit for the default ALL mode.
     */
    public boolean affectsEntity(Entity entity) {
        return switch (filterMode) {
            case ALL -> true;
            case HOSTILES -> entity instanceof Enemy || entity instanceof Projectile || entity instanceof PrimedTnt;
            case WHITELIST -> filteredEntityTypes.contains(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
            case BLACKLIST -> !filteredEntityTypes.contains(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
        };
    }

    @Nullable
    public BlockPos getAnchorPos() {
        return anchorPos;
    }

    public void setAnchorPos(@Nullable BlockPos anchorPos) {
        this.anchorPos = anchorPos != null ? anchorPos.immutable() : null;
    }

    @Nullable
    public String getLinkedRedstoneFieldId() {
        return linkedRedstoneFieldId;
    }

    public void setLinkedRedstoneFieldId(@Nullable String linkedRedstoneFieldId) {
        this.linkedRedstoneFieldId = linkedRedstoneFieldId;
    }

    public int getRedstoneOverridePower() {
        return redstoneOverridePower;
    }

    public void setRedstoneOverridePower(int power) {
        this.redstoneOverridePower = power;
    }

    public double getTickAccumulator() {
        return tickAccumulator;
    }

    public int getTicksToRunThisServerTick() {
        return ticksToRunThisServerTick;
    }

    public boolean isPausedUnloadedChunk() {
        return pausedUnloadedChunk;
    }

    public void setPausedUnloadedChunk(boolean pausedUnloadedChunk) {
        this.pausedUnloadedChunk = pausedUnloadedChunk;
    }

    public boolean isChunkStatusDirty() {
        return chunkStatusDirty;
    }

    public void markChunkStatusDirty() {
        this.chunkStatusDirty = true;
    }

    public void clearChunkStatusDirty() {
        this.chunkStatusDirty = false;
    }

    /** Returns a cached ResolvedFieldState for single-field lookups without per-call heap allocation. */
    public ChronoFieldManager.ResolvedFieldState getResolvedState() {
        double scale = getEffectiveTimeScale();
        TimeMode effectiveMode = (this.mode == TimeMode.PULSE && scale == 0.0) ? TimeMode.STASIS : this.mode;
        ChronoFieldManager.ResolvedFieldState cached = this.cachedResolvedState;
        if (cached != null && cached.effectiveMode() == effectiveMode
                && Double.doubleToRawLongBits(cached.effectiveScale()) == Double.doubleToRawLongBits(scale)
                && cached.ticksToRun() == this.ticksToRunThisServerTick) {
            return cached;
        }
        ChronoFieldManager.ResolvedFieldState fresh = new ChronoFieldManager.ResolvedFieldState(
                this, effectiveMode, scale, this.ticksToRunThisServerTick);
        this.cachedResolvedState = fresh;
        return fresh;
    }

    /** Immediately aligns effectiveTimeScale & ticksToRun after configuring PULSE mode. */
    public void syncPulseEffectiveScaleImmediate() {
        if (this.mode != TimeMode.PULSE) return;
        double desired = isOperational() ? applyVolumeCapIfNeeded(getActivePulseScale()) : 1.0;
        this.effectiveTimeScale = desired;
        if (desired == 0.0) {
            this.ticksToRunThisServerTick = 0;
        }
    }

    public boolean isStarvedOfFlux() {
        return starvedOfFlux;
    }

    public void setStarvedOfFlux(boolean starvedOfFlux) {
        this.starvedOfFlux = starvedOfFlux;
    }

    public boolean isOverloaded() {
        return overloaded;
    }

    public float getLastTickMs() {
        return lastTickMs;
    }

    public void addNanosSpent(long nanos) {
        this.nanosSpentThisTick += nanos;
    }

    public boolean isOverBudgetRightNow() {
        double maxNanos = ChronoFieldConfig.get().maxMsPerTickPerField * 1_000_000.0;
        return nanosSpentThisTick > maxNanos;
    }

    public void setFluxTelemetry(double current, double max) {
        this.lastReportedFlux = current;
        this.lastReportedMaxFlux = max;
    }

    public double getLastReportedFlux() {
        return lastReportedFlux;
    }

    public double getLastReportedMaxFlux() {
        return lastReportedMaxFlux;
    }

    public int getMaxRewindTicks() {
        return maxRewindTicks;
    }

    public void setMaxRewindTicks(int ticks) {
        this.maxRewindTicks = Math.clamp(ticks, 100, 3600); // 5s..180s
        this.causalityRecorder.setMaxTicks(this.maxRewindTicks);
    }

    public double getRewindSpeed() {
        return rewindSpeed;
    }

    public void setRewindSpeed(double speed) {
        this.rewindSpeed = clampScaleForMode(TimeMode.REWIND, speed);
    }

    public boolean isAutoRewindOnExplosion() {
        return autoRewindOnExplosion;
    }

    public void setAutoRewindOnExplosion(boolean autoRewindOnExplosion) {
        this.autoRewindOnExplosion = autoRewindOnExplosion;
        if (!autoRewindOnExplosion) {
            cancelPendingAutoRewind();
        }
    }

    public boolean hasPendingAutoRewind() {
        return autoRewindDelayTicks >= 0;
    }

    public void cancelPendingAutoRewind() {
        this.autoRewindDelayTicks = -1;
        this.autoRewindFirstExplosionTick = -1L;
    }

    /**
     * Arms or refreshes the 2-second Auto-Rewind countdown after an explosion occurs inside this field.
     * Supports chained explosions (up to 6s max wait from the first blast) without starving rollback.
     */
    public void notifyExplosionForAutoRewind(long gameTime) {
        if (!autoRewindOnExplosion || !isOperational() || isTemporary()) return;
        if (mode == TimeMode.REWIND || mode == TimeMode.LOOP) return;
        if (autoRewindCooldownTicks > 0) return;

        if (autoRewindFirstExplosionTick < 0L) {
            autoRewindFirstExplosionTick = gameTime;
            autoRewindDelayTicks = 40; // 2.0 seconds after explosion
        } else {
            long elapsed = Math.max(0L, gameTime - autoRewindFirstExplosionTick);
            if (elapsed < 120L) {
                // Extend slightly for multi-TNT chain reactions, capped at 6s from first blast
                autoRewindDelayTicks = (int) Math.min(40L, 120L - elapsed);
            }
        }
    }

    /**
     * Advances auto-rewind cooldown/countdown once per server tick.
     * Returns the number of recorded history ticks to rewind when ready, or 0 if not triggering this tick.
     */
    public int tickAutoRewind(long gameTime) {
        if (autoRewindCooldownTicks > 0) {
            autoRewindCooldownTicks--;
        }
        if (autoRewindDelayTicks < 0) {
            return 0;
        }
        if (!autoRewindOnExplosion || !isOperational() || isTemporary()
                || mode == TimeMode.REWIND || mode == TimeMode.LOOP) {
            cancelPendingAutoRewind();
            return 0;
        }
        autoRewindDelayTicks--;
        if (autoRewindDelayTicks > 0) {
            return 0;
        }
        long elapsed = autoRewindFirstExplosionTick >= 0L ? Math.max(0L, gameTime - autoRewindFirstExplosionTick) : 40L;
        cancelPendingAutoRewind();
        int recorded = causalityRecorder.recordedTickCount();
        if (recorded <= 0) {
            return 0;
        }
        // Rewind to ~5 seconds (100t) before the first explosion so TNT (4s fuse) & Creeper blasts
        // fully undo without erasing unrelated earlier building history!
        int desiredHistory = (int) Math.min(recorded, elapsed + 100L);
        this.autoRewindCooldownTicks = 20;
        return Math.max(1, desiredHistory);
    }

    public int getRewindsSinceChronophage() {
        return rewindsSinceChronophage;
    }

    public void resetRewindsSinceChronophage() {
        rewindsSinceChronophage = 0;
        temporalStress = 0.0;
    }

    public double getTemporalStress() {
        return temporalStress;
    }

    public void addTemporalStress(double delta) {
        if (delta == 0.0) return;
        this.temporalStress = Math.max(0.0, Math.min(100.0, this.temporalStress + delta));
    }

    public void resetTemporalStress() {
        this.temporalStress = 0.0;
    }

    private void updateTemporalStress(double effectiveScale) {
        if (creativeMode || structurePowered || isTemporary()) {
            this.temporalStress = Math.max(0.0, this.temporalStress - 0.02);
            return;
        }
        switch (mode) {
            case DILATION -> {
                if (Math.abs(effectiveScale - 1.0) <= 0.02) {
                    // 1.0x Dilation is completely safe: never builds stress and gently decays existing stress.
                    this.temporalStress = Math.max(0.0, this.temporalStress - 0.02);
                } else if (effectiveScale > 1.02) {
                    addTemporalStress(0.018 * Math.min(3.0, effectiveScale - 1.0));
                } else {
                    addTemporalStress(0.028 * (1.0 - effectiveScale));
                }
            }
            case STASIS -> addTemporalStress(0.040);
            case REWIND -> addTemporalStress(0.060);
            case ANOMALY -> addTemporalStress(0.035);
            case LOOP -> addTemporalStress(0.015);
            case KINETIC -> {
                if (Math.abs(effectiveScale - 1.0) <= 0.02) {
                    this.temporalStress = Math.max(0.0, this.temporalStress - 0.02);
                } else if (effectiveScale > 1.02) {
                    addTemporalStress(0.018 * Math.min(3.0, effectiveScale - 1.0));
                } else {
                    addTemporalStress(0.028 * (1.0 - effectiveScale));
                }
            }
            case PULSE -> {
                if (effectiveScale == 0.0) {
                    addTemporalStress(0.040);
                } else if (Math.abs(effectiveScale - 1.0) <= 0.02) {
                    this.temporalStress = Math.max(0.0, this.temporalStress - 0.02);
                } else if (effectiveScale > 1.02) {
                    addTemporalStress(0.018 * Math.min(3.0, effectiveScale - 1.0));
                } else {
                    addTemporalStress(0.028 * (1.0 - effectiveScale));
                }
            }
        }
    }

    public void startRewind(int durationTicks, double speed) {
        cancelPendingAutoRewind();
        rewindsSinceChronophage = Math.min(rewindsSinceChronophage + 1, 5);
        if (!creativeMode && !structurePowered && !isTemporary()) {
            addTemporalStress(24.0);
        }
        if (this.mode != TimeMode.REWIND) {
            if (this.mode == TimeMode.DILATION || this.mode == TimeMode.KINETIC || this.mode == TimeMode.PULSE) {
                this.postRewindMode = this.mode;
                this.postRewindTimeScale = this.configuredTimeScale;
            } else {
                // Returning from Stasis/Loop -> Rewind cleanly releases to normal 1.0x time
                this.postRewindMode = TimeMode.DILATION;
                this.postRewindTimeScale = 1.0;
            }
        }
        this.causalityRecorder.flushPendingSnapshot();
        this.mode = TimeMode.REWIND;
        this.rewindSpeed = clampScaleForMode(TimeMode.REWIND, speed);
        this.configuredTimeScale = this.rewindSpeed;
        this.effectiveTimeScale = this.configuredTimeScale;
        this.ticksToRunThisServerTick = 0;
        this.rewindRemainingTicks = Math.max(1, durationTicks);
        this.rewindAccumulator = 0.0;
    }

    public void finishRewind() {
        this.rewindRemainingTicks = 0;
        this.rewindAccumulator = 0.0;
        this.mode = this.postRewindMode == TimeMode.REWIND ? TimeMode.DILATION : this.postRewindMode;
        this.configuredTimeScale = clampScaleForMode(this.mode, this.postRewindTimeScale);
        this.effectiveTimeScale = this.configuredTimeScale;
    }

    public int getRewindRemainingTicks() {
        return rewindRemainingTicks;
    }

    public int consumeRewindSteps() {
        if (mode != TimeMode.REWIND || rewindRemainingTicks <= 0) {
            return 0;
        }
        double speed = Math.abs(effectiveTimeScale);
        rewindAccumulator += Math.max(0.5, Math.min(2.0, speed));
        int steps = (int) Math.floor(rewindAccumulator);
        rewindAccumulator -= steps;
        rewindRemainingTicks = Math.max(0, rewindRemainingTicks - 1);
        return steps;
    }

    public CausalityRecorder getCausalityRecorder() {
        return causalityRecorder;
    }

    public LoopRecorder getLoopRecorder() {
        return loopRecorder;
    }

    private double computeDesiredDilationScale() {
        double desired;
        if (redstoneOverridePower >= 0) {
            int power = Math.clamp(redstoneOverridePower, 0, 15);
            // Analog redstone mapping: 0 -> 0.05x, 7 -> 1.0x, 15 -> 4.0x
            if (power <= 7) {
                desired = 0.05 + (power / 7.0) * 0.95;
            } else {
                desired = 1.0 + ((power - 7) / 8.0) * 3.0;
            }
        } else {
            desired = configuredTimeScale;
        }
        // Volume safety cap for acceleration in survival mode
        return applyVolumeCapIfNeeded(desired);
    }

    private double applyVolumeCapIfNeeded(double desired) {
        if (!creativeMode && desired > 1.0) {
            double vol = getApproximateVolume();
            double maxVol = ChronoFieldConfig.get().maxAcceleratedVolumeBlocks;
            if (vol > maxVol) {
                double ratio = Math.max(0.1, maxVol / vol);
                return 1.0 + (desired - 1.0) * ratio;
            }
        }
        return desired;
    }

    /**
     * Called once per server tick by ChronoFieldManager to advance the Fractional Tick Accumulator
     * and apply TPS budget throttling, volume safety caps, and analog redstone speed scaling.
     */
    public void advanceTickAccumulator() {
        this.lastTickMs = (float) (this.nanosSpentThisTick / 1_000_000.0);
        double maxMs = ChronoFieldConfig.get().maxMsPerTickPerField;
        boolean wasOverloaded = this.lastTickMs > maxMs;
        this.overloaded = wasOverloaded;
        this.nanosSpentThisTick = 0L;

        if (!isOperational()) {
            this.effectiveTimeScale = 1.0;
            this.ticksToRunThisServerTick = 1;
            this.temporalStress = Math.max(0.0, this.temporalStress - 0.02);
            return;
        }

        double desired = switch (mode) {
            case STASIS -> 0.0;
            case REWIND -> configuredTimeScale; // negative
            case LOOP -> 1.0;
            case ANOMALY -> 1.0;
            case KINETIC -> kineticEffectiveScale;
            case PULSE -> applyVolumeCapIfNeeded(getActivePulseScale());
            case DILATION -> computeDesiredDilationScale();
        };

        // Dynamic TPS budget throttling: if previous tick exceeded maxMsPerTick, clamp acceleration
        if (wasOverloaded && desired > 1.0) {
            desired = Math.max(1.0, desired * 0.5);
        }

        this.effectiveTimeScale = desired;
        updateTemporalStress(desired);

        if (mode == TimeMode.STASIS || mode == TimeMode.REWIND || (mode == TimeMode.PULSE && desired == 0.0)) {
            // During Stasis, Pulse Stasis phase, and Rewind, forward ticks are suppressed!
            this.ticksToRunThisServerTick = 0;
            return;
        }

        if (mode == TimeMode.LOOP) {
            this.ticksToRunThisServerTick = 1;
            this.tickAccumulator = 0.0;
            return;
        }

        if (mode == TimeMode.ANOMALY) {
            this.anomalyTick++;
            this.ticksToRunThisServerTick = 1;
            this.tickAccumulator = 0.0;
            return;
        }

        // Dilation Fractional Tick Accumulator
        this.tickAccumulator += this.effectiveTimeScale;
        int ticks = (int) Math.floor(this.tickAccumulator);
        // Safety cap at 4 ticks per server tick
        ticks = Math.max(0, Math.min(4, ticks));
        this.tickAccumulator -= ticks;
        if (this.tickAccumulator < 0.0) {
            this.tickAccumulator = 0.0;
        }
        this.ticksToRunThisServerTick = ticks;
    }

    public double computeFluxCostPerTick() {
        if (creativeMode || structurePowered || !active || pausedUnloadedChunk || suppressedByRiftId != null) return 0.0;
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        double volumeFactor = Math.max(0.5, Math.cbrt(getApproximateVolume()) / 8.0);
        return switch (mode) {
            case STASIS -> cfg.fluxCostPerTickStasis * volumeFactor;
            case REWIND -> cfg.fluxCostPerTickRewind * volumeFactor;
            case LOOP -> cfg.fluxCostPerTickLoop * volumeFactor;
            case ANOMALY -> 0.0;
            case KINETIC -> {
                double deviation = Math.abs(kineticEffectiveScale - 1.0);
                if (deviation < 0.01) yield 0.0;
                yield cfg.fluxCostPerTickDilation * (1.0 + deviation * 1.5) * volumeFactor;
            }
            case PULSE -> {
                double active = getActivePulseScale();
                if (active == 0.0) yield cfg.fluxCostPerTickStasis * volumeFactor;
                double deviation = Math.abs(applyVolumeCapIfNeeded(active) - 1.0);
                if (deviation < 0.01) yield 0.0;
                yield cfg.fluxCostPerTickDilation * (1.0 + deviation * 1.5) * volumeFactor;
            }
            case DILATION -> {
                // Use desired scale rather than effectiveTimeScale so starvedOfFlux doesn't zero out the cost
                double deviation = Math.abs(computeDesiredDilationScale() - 1.0);
                if (deviation < 0.01) yield 0.0;
                yield cfg.fluxCostPerTickDilation * (1.0 + deviation * 1.5) * volumeFactor;
            }
        };
    }

    // ---- Serialization ----

    public CompoundTag saveToTag() {
        CompoundTag tag = new CompoundTag();
        tag.putString("Id", id);
        tag.putLong("CreatedOrder", createdOrder);
        tag.putString("Shape", shape.getSerializedName());
        tag.putDouble("Cx", center.x);
        tag.putDouble("Cy", center.y);
        tag.putDouble("Cz", center.z);
        tag.putDouble("Radius", radius);
        tag.putDouble("MinX", box.minX);
        tag.putDouble("MinY", box.minY);
        tag.putDouble("MinZ", box.minZ);
        tag.putDouble("MaxX", box.maxX);
        tag.putDouble("MaxY", box.maxY);
        tag.putDouble("MaxZ", box.maxZ);
        TimeMode persistMode = (mode == TimeMode.REWIND)
                ? (postRewindMode == TimeMode.REWIND ? TimeMode.DILATION : postRewindMode)
                : mode;
        double persistScale = (mode == TimeMode.REWIND)
                ? clampScaleForMode(persistMode, postRewindTimeScale)
                : configuredTimeScale;
        tag.putString("Mode", persistMode.getSerializedName());
        tag.putDouble("TimeScale", persistScale);
        tag.putBoolean("Active", active);
        tag.putBoolean("Creative", creativeMode);
        if (structurePowered) tag.putBoolean("StructurePowered", true);
        tag.putInt("Priority", priority);
        tag.putString("Visibility", visibility.getSerializedName());
        tag.putString("ExemptionMode", exemptionMode.getSerializedName());
        tag.putString("FilterMode", filterMode.getSerializedName());
        tag.putInt("LoopDuration", loopRecorder.getDurationTicks());
        tag.putInt("MaxEchoLayers", loopRecorder.getMaxLayers());
        tag.putBoolean("GhostWorkers", loopRecorder.isWorkerMode());
        loopRecorder.saveWorkers(tag);
        loopRecorder.saveRealWorld(tag);
        tag.putInt("MaxRewindTicks", maxRewindTicks);
        tag.putDouble("RewindSpeed", rewindSpeed);
        tag.putBoolean("AutoRewindOnExplosion", autoRewindOnExplosion);
        tag.putDouble("PulseScaleA", pulseScaleA);
        tag.putDouble("PulseScaleB", pulseScaleB);
        tag.putInt("PulseInterval", pulseIntervalTicks);
        if (entityOnly) tag.putBoolean("EntityOnly", true);

        if (anchorPos != null) {
            tag.putLong("AnchorPos", anchorPos.asLong());
        }
        if (linkedRedstoneFieldId != null) {
            tag.putString("LinkedField", linkedRedstoneFieldId);
        }

        ListTag exemptList = new ListTag();
        for (UUID u : exemptPlayers) {
            exemptList.add(StringTag.valueOf(u.toString()));
        }
        tag.put("ExemptPlayers", exemptList);

        ListTag filterList = new ListTag();
        for (Identifier entityId : filteredEntityTypes) {
            filterList.add(StringTag.valueOf(entityId.toString()));
        }
        tag.put("FilteredEntities", filterList);
        return tag;
    }

    private static double finiteOr(double value, double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    public static ChronoField loadFromTag(CompoundTag tag) {
        String id = tag.getStringOr("Id", "field");
        long order = tag.getLongOr("CreatedOrder", 0L);
        FieldShape shape = FieldShape.byName(tag.getStringOr("Shape", "sphere"));
        Vec3 center = new Vec3(
                finiteOr(tag.getDoubleOr("Cx", 0.0), 0.0),
                finiteOr(tag.getDoubleOr("Cy", 64.0), 64.0),
                finiteOr(tag.getDoubleOr("Cz", 0.0), 0.0)
        );
        double radius = Math.clamp(finiteOr(tag.getDoubleOr("Radius", 6.0), 6.0), 1.0, 256.0);
        AABB box = new AABB(
                finiteOr(tag.getDoubleOr("MinX", center.x - radius), center.x - radius),
                finiteOr(tag.getDoubleOr("MinY", center.y - radius), center.y - radius),
                finiteOr(tag.getDoubleOr("MinZ", center.z - radius), center.z - radius),
                finiteOr(tag.getDoubleOr("MaxX", center.x + radius), center.x + radius),
                finiteOr(tag.getDoubleOr("MaxY", center.y + radius), center.y + radius),
                finiteOr(tag.getDoubleOr("MaxZ", center.z + radius), center.z + radius)
        );
        TimeMode mode = TimeMode.byName(tag.getStringOr("Mode", "dilation"));
        double scale = finiteOr(tag.getDoubleOr("TimeScale", 0.25), 0.25);

        ChronoField field = new ChronoField(id, order, shape, center, radius, box, mode, scale);
        field.setActive(tag.getBooleanOr("Active", true));
        field.setCreativeMode(tag.getBooleanOr("Creative", false));
        field.setStructurePowered(tag.getBooleanOr("StructurePowered", false));
        field.setPriority(tag.getIntOr("Priority", 0));
        field.setVisibility(FieldVisibility.byName(tag.getStringOr("Visibility", "full")));
        field.setExemptionMode(ExemptionMode.byName(tag.getStringOr("ExemptionMode", "listed_only")));
        field.setFilterMode(TargetFilterMode.byName(tag.getStringOr("FilterMode", "all")));
        field.getLoopRecorder().setDurationTicks(tag.getIntOr("LoopDuration", 200));
        field.getLoopRecorder().setMaxLayers(tag.getIntOr("MaxEchoLayers", 1));
        field.getLoopRecorder().setWorkerMode(tag.getBooleanOr("GhostWorkers", false), null);
        try {
            field.getLoopRecorder().loadWorkers(tag);
        } catch (RuntimeException e) {
            ChronoFieldMod.LOGGER.warn("Discarding unreadable worker recording of field {}", field.getId(), e);
        }
        field.getLoopRecorder().loadRealWorld(tag);
        field.setMaxRewindTicks(tag.getIntOr("MaxRewindTicks", ChronoFieldConfig.get().maxRingBufferTicks));
        field.setRewindSpeed(tag.getDoubleOr("RewindSpeed", -1.0));
        field.setAutoRewindOnExplosion(tag.getBooleanOr("AutoRewindOnExplosion", false));
        field.setPulseScaleA(finiteOr(tag.getDoubleOr("PulseScaleA", 0.0), 0.0));
        field.setPulseScaleB(finiteOr(tag.getDoubleOr("PulseScaleB", 2.0), 2.0));
        field.setPulseIntervalTicks(tag.getIntOr("PulseInterval", 60));
        field.setEntityOnly(tag.getBooleanOr("EntityOnly", false));

        if (tag.contains("AnchorPos")) {
            field.setAnchorPos(BlockPos.of(tag.getLongOr("AnchorPos", 0L)));
        }
        String linked = tag.getStringOr("LinkedField", "");
        if (!linked.isEmpty()) {
            field.setLinkedRedstoneFieldId(linked);
        }

        ListTag exemptList = tag.getListOrEmpty("ExemptPlayers");
        for (int i = 0; i < exemptList.size(); i++) {
            String raw = exemptList.getStringOr(i, "");
            if (!raw.isEmpty()) {
                try {
                    field.addExemptPlayer(UUID.fromString(raw));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }

        ListTag filterList = tag.getListOrEmpty("FilteredEntities");
        for (int i = 0; i < filterList.size(); i++) {
            String raw = filterList.getStringOr(i, "");
            if (!raw.isEmpty()) {
                Identifier parsed = Identifier.tryParse(raw);
                if (parsed != null) {
                    field.addFilteredEntityType(parsed);
                }
            }
        }
        return field;
    }
}
