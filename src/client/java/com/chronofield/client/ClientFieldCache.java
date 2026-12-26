package com.chronofield.client;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.ChronoRuneBlockEntity;
import com.chronofield.block.FluxRelayBlockEntity;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.causality.EntityFrame;
import com.chronofield.core.AnomalyChaos;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.FrozenFluids;
import com.chronofield.core.StasisEdge;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.mixin.IronGolemAccessor;
import com.chronofield.mixin.LivingEntityAccessor;
import com.chronofield.mixin.SwingStateAccessor;
import com.chronofield.mixin.WalkAnimationStateAccessor;
import com.chronofield.network.EntityStasisSyncPayload;
import com.chronofield.network.EntityTimeOverridePayload;
import com.chronofield.network.FieldRemovePayload;
import com.chronofield.network.FieldSyncPayload;
import com.chronofield.network.RewindEntityAnimPayload;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side mirror of nearby ChronoFields and single-entity local Stasis:
 * - Advances per-field fractional tick accumulators on START_CLIENT_TICK so ClientLevel entity physics,
 *   client BlockEntity animations, and Particles stay in 100% lockstep with the server (zero rubber-banding!).
 * - Computes C0-continuous sub-tick partialTick in [0, 1] for 60/144+ FPS smooth slow-motion & frozen Stasis.
 * - Supplies OpenAL pitch/volume multipliers and Phase Caliper HUD telemetry.
 */
public final class ClientFieldCache {
    public record ClientTickDecision(int ticksToRun, boolean stasis, boolean rewind) {
        public static final ClientTickDecision NORMAL = new ClientTickDecision(1, false, false);
        public static final ClientTickDecision STASIS = new ClientTickDecision(0, true, false);
        public static final ClientTickDecision REWIND = new ClientTickDecision(0, false, true);
        public static final ClientTickDecision SKIP = new ClientTickDecision(0, false, false);
        private static final ClientTickDecision TICKS_2 = new ClientTickDecision(2, false, false);
        private static final ClientTickDecision TICKS_3 = new ClientTickDecision(3, false, false);
        private static final ClientTickDecision TICKS_4 = new ClientTickDecision(4, false, false);

        static ClientTickDecision accelerated(int ticks) {
            return switch (ticks) {
                case 2 -> TICKS_2;
                case 3 -> TICKS_3;
                case 4 -> TICKS_4;
                default -> new ClientTickDecision(ticks, false, false);
            };
        }
    }

    public static final class ClientField {
        public final ResourceKey<Level> dimension;
        public final String id;
        public FieldShape shape;
        public Vec3 center;
        public double radius;
        private double radiusSq;
        private double cx, cy, cz;
        private double minX, minY, minZ, maxX, maxY, maxZ;
        public AABB box;
        public TimeMode mode;
        public double configuredScale;
        public double effectiveScale;
        public double serverAccumulator;
        public double clientAccumulator;
        public int clientTicksToRun = 1;
        public boolean active;
        public boolean pausedUnloaded;
        public boolean starvedOfFlux;
        public boolean overloaded;
        public float lastTickMs;
        public double fluxCurrent;
        public double fluxMax;
        public int rewindRecordedTicks;
        public int rewindMaxTicks;
        public double rewindSpeed;
        public boolean autoRewindOnExplosion;
        public int rewindRemainingTicks;
        public int priority;
        public String loopState;
        public float loopProgress;
        public int loopRecordedLayers;
        public int loopMaxLayers;
        public ExemptionMode exemptionMode;
        public boolean localPlayerExempt;
        public boolean creativeMode;
        public FieldVisibility visibility = FieldVisibility.FULL;
        public TargetFilterMode filterMode = TargetFilterMode.ALL;
        public Set<Identifier> filteredEntityTypes = Set.of();
        public String linkedFieldId;
        public int linkedFollowerCount;
        public long anomalySeed;
        public int anomalyTick;
        public double anomalyBaseRadius;
        public boolean isAnchorField;
        public boolean suppressedByRift;
        public boolean structurePowered;
        public byte riftBlockedReason = TemporalRiftSpawner.REASON_INACTIVE;
        public float riftChancePerCheck;
        public int riftRewindStacks;
        public int riftCheckIntervalTicks = 1200;
        public int riftTicksUntilCheck = 1200;
        public boolean entityOnly = false;
        public double pulseScaleA = 0.0;
        public double pulseScaleB = 2.0;
        public int pulseIntervalTicks = 60;
        public boolean pulseInPhaseB = false;
        public int pulseTicksUntilSwitch = 60;
        public int expandElapsedTicks = 0;
        public int expandDurationTicks = 0;
        public float expandStartRadius = 0.5f;
        public float expandTargetRadius = 16.0f;

        ClientField(FieldSyncPayload p) {
            this.dimension = p.dimension();
            this.id = p.fieldId();
            update(p);
            this.clientAccumulator = p.tickAccumulator();
            this.clientTicksToRun = (p.mode() == TimeMode.STASIS || p.mode() == TimeMode.REWIND
                    || (p.mode() == TimeMode.PULSE && p.effectiveScale() == 0.0)) ? 0 : 1;
        }

        void update(FieldSyncPayload p) {
            TimeMode prevMode = this.mode;
            double prevScale = this.effectiveScale;

            this.shape = p.shape();
            this.cx = p.cx();
            this.cy = p.cy();
            this.cz = p.cz();
            this.center = new Vec3(this.cx, this.cy, this.cz);
            this.radius = p.radius();
            this.radiusSq = this.radius * this.radius;
            this.minX = p.minX();
            this.minY = p.minY();
            this.minZ = p.minZ();
            this.maxX = p.maxX();
            this.maxY = p.maxY();
            this.maxZ = p.maxZ();
            this.box = new AABB(this.minX, this.minY, this.minZ, this.maxX, this.maxY, this.maxZ);
            this.mode = p.mode();
            this.configuredScale = p.configuredScale();
            this.effectiveScale = p.effectiveScale();
            this.serverAccumulator = p.tickAccumulator();
            this.active = p.active();
            this.pausedUnloaded = p.pausedUnloaded();
            this.starvedOfFlux = p.starvedOfFlux();
            this.overloaded = p.overloaded();
            this.lastTickMs = p.lastTickMs();
            this.fluxCurrent = p.fluxCurrent();
            this.fluxMax = p.fluxMax();
            this.rewindRecordedTicks = p.rewindRecordedTicks();
            this.rewindMaxTicks = p.rewindMaxTicks();
            this.rewindSpeed = p.rewindSpeed();
            this.autoRewindOnExplosion = p.autoRewindOnExplosion();
            this.rewindRemainingTicks = p.rewindRemainingTicks();
            this.priority = p.priority();
            this.loopState = p.loopState();
            this.loopProgress = p.loopProgress();
            this.loopRecordedLayers = p.loopRecordedLayers();
            this.loopMaxLayers = p.loopMaxLayers();
            this.exemptionMode = p.exemptionMode();
            this.localPlayerExempt = p.localPlayerExempt();
            this.creativeMode = p.creativeMode();
            this.visibility = p.visibility();
            this.filterMode = p.filterMode();
            this.filteredEntityTypes = p.filteredEntities().isEmpty()
                    ? Set.of()
                    : Collections.unmodifiableSet(new LinkedHashSet<>(p.filteredEntities()));
            this.linkedFieldId = p.linkedFieldId();
            this.linkedFollowerCount = p.linkedFollowerCount();
            this.anomalySeed = p.anomalySeed();
            this.anomalyBaseRadius = p.anomalyBaseRadius();
            this.isAnchorField = p.isAnchorField();
            this.suppressedByRift = p.suppressedByRift();
            this.structurePowered = p.structurePowered();
            this.riftBlockedReason = p.riftBlockedReason();
            this.riftChancePerCheck = p.riftChancePerCheck();
            this.riftRewindStacks = p.riftRewindStacks();
            this.riftCheckIntervalTicks = p.riftCheckIntervalTicks();
            this.riftTicksUntilCheck = p.riftTicksUntilCheck();
            this.entityOnly = p.entityOnly();
            this.pulseScaleA = p.pulseScaleA();
            this.pulseScaleB = p.pulseScaleB();
            this.pulseIntervalTicks = p.pulseIntervalTicks();
            this.pulseInPhaseB = p.pulseInPhaseB();
            this.pulseTicksUntilSwitch = p.pulseTicksUntilSwitch();
            this.expandStartRadius = p.expandStartRadius();
            this.expandTargetRadius = p.expandTargetRadius();
            if (p.expandDurationTicks() > 0 && p.expandElapsedTicks() >= p.expandDurationTicks()) {
                this.expandDurationTicks = p.expandDurationTicks();
                this.expandElapsedTicks = p.expandElapsedTicks();
            } else if (this.expandDurationTicks != p.expandDurationTicks() || Math.abs(this.expandElapsedTicks - p.expandElapsedTicks()) > 2) {
                this.expandDurationTicks = p.expandDurationTicks();
                this.expandElapsedTicks = p.expandElapsedTicks();
            }
            if (this.expandDurationTicks > 0 && this.expandElapsedTicks < this.expandDurationTicks && isOperational()) {
                syncExpandedRadius(ChronoField.computeExpandedRadius(
                        this.expandStartRadius, this.expandTargetRadius, this.expandElapsedTicks, this.expandDurationTicks));
            }
            if (prevMode != TimeMode.ANOMALY || Math.abs(this.anomalyTick - p.anomalyTick()) > 2) {
                this.anomalyTick = p.anomalyTick();
            }
            if (this.mode == TimeMode.ANOMALY && isOperational()) {
                syncAnomalyRadius();
            }

            // Re-anchor client accumulator on mode/scale change or significant phase drift
            // (allow 1-tick network phase difference without snapping slow-motion every 2 ticks)
            double driftLimit = Math.max(0.35, Math.abs(this.effectiveScale) + 0.15);
            if (prevMode != this.mode || Math.abs(prevScale - this.effectiveScale) > 0.05
                    || Math.abs(this.clientAccumulator - this.serverAccumulator) > driftLimit) {
                this.clientAccumulator = this.serverAccumulator;
            }
            if (!isOperational()) {
                this.clientTicksToRun = 1;
            } else if (this.mode == TimeMode.STASIS || this.mode == TimeMode.REWIND
                    || (this.mode == TimeMode.PULSE && this.effectiveScale == 0.0)) {
                this.clientTicksToRun = 0;
            }
        }

        public boolean isEffectivelyStasis() {
            return mode == TimeMode.STASIS || (mode == TimeMode.PULSE && effectiveScale == 0.0);
        }

        public boolean isOperational() {
            return active && !pausedUnloaded && !starvedOfFlux;
        }

        public boolean affectsBlocks() {
            return !entityOnly && (filterMode == TargetFilterMode.ALL || filterMode == TargetFilterMode.BLACKLIST);
        }

        public boolean affectsEntity(Entity entity) {
            return switch (filterMode) {
                case ALL -> true;
                case HOSTILES -> entity instanceof Enemy || entity instanceof Projectile || entity instanceof PrimedTnt;
                case WHITELIST -> filteredEntityTypes.contains(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
                case BLACKLIST -> !filteredEntityTypes.contains(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()));
            };
        }

        public boolean contains(double x, double y, double z) {
            if (x < minX || x >= maxX || y < minY || y >= maxY || z < minZ || z >= maxZ) return false;
            if (shape == FieldShape.SPHERE) {
                double dx = x - cx;
                double dy = y - cy;
                double dz = z - cz;
                return (dx * dx + dy * dy + dz * dz) <= radiusSq;
            }
            return true;
        }

        /**
         * Called on START_CLIENT_TICK before ClientLevel.tickEntities() so entity/block-entity/particle
         * ticking and sub-tick render interpolation stay in exact mathematical lockstep!
         */
        public void clientTick() {
            if (isAnchorField && riftCheckIntervalTicks > 0) {
                riftTicksUntilCheck--;
                if (riftTicksUntilCheck <= 0) {
                    riftTicksUntilCheck = riftCheckIntervalTicks;
                }
            }
            if (!isOperational()) {
                this.clientAccumulator = 0.0;
                this.clientTicksToRun = 1;
                return;
            }
            if (expandDurationTicks > 0 && expandElapsedTicks < expandDurationTicks) {
                expandElapsedTicks++;
                syncExpandedRadius(ChronoField.computeExpandedRadius(
                        expandStartRadius, expandTargetRadius, expandElapsedTicks, expandDurationTicks));
            }
            if (mode == TimeMode.STASIS || mode == TimeMode.REWIND) {
                this.clientTicksToRun = 0;
                return;
            }
            if (mode == TimeMode.PULSE) {
                if (pulseTicksUntilSwitch > 1) {
                    pulseTicksUntilSwitch--;
                } else {
                    pulseInPhaseB = !pulseInPhaseB;
                    pulseTicksUntilSwitch = Math.max(20, pulseIntervalTicks);
                    effectiveScale = pulseInPhaseB ? pulseScaleB : pulseScaleA;
                }
                if (effectiveScale == 0.0) {
                    this.clientTicksToRun = 0;
                    return;
                }
            }
            if (mode == TimeMode.LOOP) {
                this.clientAccumulator = 0.0;
                this.clientTicksToRun = 1;
                return;
            }
            if (mode == TimeMode.ANOMALY) {
                this.anomalyTick++;
                syncAnomalyRadius();
                this.clientAccumulator = 0.0;
                this.clientTicksToRun = 1;
                return;
            }
            // Dilation Fractional Tick Accumulator (mirrors ChronoField.advanceTickAccumulator)
            this.clientAccumulator += this.effectiveScale;
            int ticks = Math.clamp((int) Math.floor(this.clientAccumulator), 0, 4);
            this.clientAccumulator -= ticks;
            if (this.clientAccumulator < 0.0) {
                this.clientAccumulator = 0.0;
            }
            this.clientTicksToRun = ticks;
        }

        private void syncAnomalyRadius() {
            double pulsed = AnomalyChaos.computePulsedRadius(this.anomalySeed, this.anomalyBaseRadius, this.anomalyTick);
            this.radius = pulsed;
            this.radiusSq = pulsed * pulsed;
            this.minX = this.cx - pulsed;
            this.minY = this.cy - pulsed;
            this.minZ = this.cz - pulsed;
            this.maxX = this.cx + pulsed;
            this.maxY = this.cy + pulsed;
            this.maxZ = this.cz + pulsed;
            this.box = new AABB(this.minX, this.minY, this.minZ, this.maxX, this.maxY, this.maxZ);
        }

        private void syncExpandedRadius(double r) {
            this.radius = r;
            this.radiusSq = r * r;
            this.minX = this.cx - r;
            this.minY = this.cy - r;
            this.minZ = this.cz - r;
            this.maxX = this.cx + r;
            this.maxY = this.cy + r;
            this.maxZ = this.cz + r;
            this.box = new AABB(this.minX, this.minY, this.minZ, this.maxX, this.maxY, this.maxZ);
        }

        public double computeRenderRadius(float partialTicks) {
            if (mode == TimeMode.ANOMALY && isOperational()) {
                double t = Math.max(0.0, (this.anomalyTick - 1) + partialTicks);
                return AnomalyChaos.computePulsedRadius(this.anomalySeed, this.anomalyBaseRadius, t);
            }
            if (expandDurationTicks > 0 && expandElapsedTicks < expandDurationTicks && isOperational()) {
                double t = Math.max(0.0, (this.expandElapsedTicks - 1) + partialTicks);
                return ChronoField.computeExpandedRadius(expandStartRadius, expandTargetRadius, t, expandDurationTicks);
            }
            return this.radius;
        }

        /**
         * Computes C0-continuous sub-tick partialTick in [0, 1]:
         * - STASIS: returns 1.0f (exact frozen end-of-last-tick pose, zero backward snap!).
         * - DILATION < 1.0x: clientAccumulator advances 0.0 -> (1 - scale) across skipped ticks
         *   and wraps to 0.0 on the tick the entity moves P0 -> P1, so
         *   t = clientAccumulator + effectiveScale * vanillaPartialTick
         *   glides smoothly 0.0 -> 1.0 with zero discontinuity across tick boundaries!
         */
        public float computeLocalPartialTick(float vanillaPartialTick) {
            if (!isOperational()) return vanillaPartialTick;
            if (isEffectivelyStasis()) {
                return 1.0f;
            }
            if ((mode == TimeMode.DILATION || mode == TimeMode.KINETIC || mode == TimeMode.PULSE)
                    && effectiveScale > 0.0 && effectiveScale < 1.0) {
                double interp = Math.clamp(clientAccumulator + effectiveScale * vanillaPartialTick, 0.0, 1.0);
                return (float) interp;
            }
            return vanillaPartialTick;
        }
    }

    private static final ClientField[] EMPTY_FIELDS = new ClientField[0];
    private static final Map<String, ClientField> FIELDS = new ConcurrentHashMap<>();
    /** Snapshot array rebuilt only on add/remove/clear so hot render/collision paths iterate with zero allocation. */
    private static volatile ClientField[] fieldArray = EMPTY_FIELDS;
    private static final Map<Integer, Integer> LOCAL_STASIS_ENTITIES = new ConcurrentHashMap<>();
    private static final Map<Integer, ClientEntityOverride> ENTITY_OVERRIDES = new ConcurrentHashMap<>();
    // Sync Arrow links: the server only sends one while it replaces what fields would do to that entity
    private static final Map<Integer, ClientEntityOverride> LINKED_OVERRIDES = new ConcurrentHashMap<>();
    private static final java.util.Set<Integer> REWIND_SYNCED_THIS_TICK = ConcurrentHashMap.newKeySet();
    private static final java.util.Set<Integer> REWIND_ANIM_SYNCED_THIS_TICK = ConcurrentHashMap.newKeySet();

    private static final class ClientEntityOverride {
        float scale;
        double accumulator;
        double combinedAcc;
        int ticksToRun = 1;
        int remainingTicks;

        ClientEntityOverride(float scale, int remainingTicks) {
            this.scale = scale;
            this.remainingTicks = remainingTicks;
            this.ticksToRun = scale < 0.0f ? 1 : (scale == 0.0f ? 0 : Math.min(4, (int) Math.floor(scale)));
        }
    }
    @Nullable
    private static ResourceKey<Level> currentDimension;
    private static volatile boolean hasOperationalStasis = false;

    private static void rebuildFieldArray() {
        fieldArray = FIELDS.isEmpty() ? EMPTY_FIELDS : FIELDS.values().toArray(EMPTY_FIELDS);
    }

    private static void setOperationalStasis(boolean stasis) {
        hasOperationalStasis = stasis;
        FrozenFluids.setClientStasis(stasis);
    }

    /** Whether the fluid at this block is held by a Stasis field, as this client sees the fields. */
    public static boolean isFluidFrozenAt(BlockPos pos) {
        if (!hasOperationalStasis) return false;
        ClientField field = findPrimaryAtForBlock(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        return field != null && field.isEffectivelyStasis();
    }

    private ClientFieldCache() {}

    public static boolean hasAnyFields() {
        return fieldArray.length > 0;
    }

    public static boolean hasAnyActiveEffect() {
        return fieldArray.length > 0 || !LOCAL_STASIS_ENTITIES.isEmpty() || !ENTITY_OVERRIDES.isEmpty() || !LINKED_OVERRIDES.isEmpty();
    }

    public static boolean hasOperationalStasisField() {
        return hasOperationalStasis;
    }

    private static void refreshOperationalStasis() {
        ClientField[] arr = fieldArray;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            if (f.isOperational() && (f.mode == TimeMode.STASIS || f.mode == TimeMode.ANOMALY
                    || (f.mode == TimeMode.PULSE && (f.pulseScaleA == 0.0 || f.pulseScaleB == 0.0)))) {
                setOperationalStasis(true);
                return;
            }
        }
        setOperationalStasis(false);
    }

    public static void markEntityRewindSyncedThisTick(int entityId) {
        REWIND_SYNCED_THIS_TICK.add(entityId);
    }

    public static boolean consumeRewindSyncedThisTick(int entityId) {
        return REWIND_SYNCED_THIS_TICK.remove(entityId);
    }

    public static boolean consumeRewindAnimSyncedThisTick(int entityId) {
        return REWIND_ANIM_SYNCED_THIS_TICK.remove(entityId);
    }

    public static void clearPerTickRewindFlags() {
        REWIND_SYNCED_THIS_TICK.clear();
        REWIND_ANIM_SYNCED_THIS_TICK.clear();
    }

    public static void handleRewindEntityAnim(ClientLevel level, RewindEntityAnimPayload payload) {
        List<RewindEntityAnimPayload.Entry> entries = payload.entries();
        for (int i = 0; i < entries.size(); i++) {
            RewindEntityAnimPayload.Entry e = entries.get(i);
            Entity entity = level.getEntity(e.entityId());
            if (!(entity instanceof LivingEntity living) || entity instanceof LocalPlayer) continue;
            REWIND_ANIM_SYNCED_THIS_TICK.add(e.entityId());

            living.yBodyRotO = living.yBodyRot;
            living.yBodyRot = e.yBodyRot();

            WalkAnimationStateAccessor walkAcc = (WalkAnimationStateAccessor) living.walkAnimation;
            walkAcc.chronofield$setSpeedOld(walkAcc.chronofield$getSpeed());
            walkAcc.chronofield$setSpeed(e.walkSpeed());
            walkAcc.chronofield$setPosition(e.walkPos());

            living.hurtTime = e.hurtTime();
            if (e.hurtTime() > 0) {
                living.hurtDuration = 10;
            }

            LivingEntityAccessor livingAcc = (LivingEntityAccessor) living;
            SwingStateAccessor swingAcc = (SwingStateAccessor) livingAcc.chronofield$getSwingState();
            int flags = e.animFlags();
            if ((flags & EntityFrame.ANIM_FLAG_SWINGING) != 0) {
                InteractionHand hand = (flags & EntityFrame.ANIM_FLAG_SWING_OFFHAND) != 0
                        ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                if (!living.isSwinging()) {
                    livingAcc.chronofield$getSwingState().startIfAble(hand, SwingAnimation.DEFAULT, 6);
                }
                swingAcc.chronofield$setOldAnimation(swingAcc.chronofield$getAnimation());
                swingAcc.chronofield$setAnimation(Math.clamp(e.swingProgress() / 100.0f, 0.0f, 1.0f));
            } else {
                swingAcc.chronofield$setCurrentSwing(null);
                swingAcc.chronofield$setTicks(0);
                swingAcc.chronofield$setOldAnimation(0.0f);
                swingAcc.chronofield$setAnimation(0.0f);
            }

            if (living instanceof IronGolem golem) {
                ((IronGolemAccessor) golem).chronofield$setAttackAnimationTick(e.ironGolemAttackTick());
            }
            if ((flags & EntityFrame.ANIM_FLAG_USING_ITEM) != 0) {
                livingAcc.chronofield$setUseItemRemaining(e.useItemRemaining());
            }
        }
    }

    public static void handleSync(FieldSyncPayload payload) {
        boolean structureChanged = false;
        if (currentDimension != null && !currentDimension.equals(payload.dimension())) {
            FIELDS.clear();
            LOCAL_STASIS_ENTITIES.clear();
            ENTITY_OVERRIDES.clear();
            LINKED_OVERRIDES.clear();
            REWIND_SYNCED_THIS_TICK.clear();
            REWIND_ANIM_SYNCED_THIS_TICK.clear();
            ClientParticleRewind.clear();
            com.chronofield.client.render.ForesightRenderer.clear();
            structureChanged = true;
        }
        currentDimension = payload.dimension();
        ClientField existing = FIELDS.get(payload.fieldId());
        if (existing == null) {
            FIELDS.put(payload.fieldId(), new ClientField(payload));
            structureChanged = true;
        } else {
            existing.update(payload);
        }
        if (structureChanged) {
            rebuildFieldArray();
        }
        refreshOperationalStasis();
    }

    public static void handleRemove(FieldRemovePayload payload) {
        if (currentDimension != null && !currentDimension.equals(payload.dimension())) return;
        if (FIELDS.remove(payload.fieldId()) != null) {
            ClientParticleRewind.removeField(payload.fieldId());
            rebuildFieldArray();
            refreshOperationalStasis();
        }
    }

    public static void handleEntityStasisSync(EntityStasisSyncPayload payload) {
        if (payload.remainingTicks() <= 0) {
            LOCAL_STASIS_ENTITIES.remove(payload.entityId());
        } else {
            LOCAL_STASIS_ENTITIES.put(payload.entityId(), payload.remainingTicks());
        }
    }

    public static void handleEntityTimeOverride(EntityTimeOverridePayload payload) {
        Map<Integer, ClientEntityOverride> overrides = payload.linked() ? LINKED_OVERRIDES : ENTITY_OVERRIDES;
        if (payload.remainingTicks() <= 0) {
            overrides.remove(payload.entityId());
            return;
        }
        ClientEntityOverride current = overrides.get(payload.entityId());
        if (current == null) {
            overrides.put(payload.entityId(), new ClientEntityOverride(payload.scale(), payload.remainingTicks()));
        } else {
            // Keeps the accumulator, or frequent updates would hold a slowed entity still
            current.scale = payload.scale();
            current.remainingTicks = payload.remainingTicks();
        }
    }

    public static void forgetEntity(int entityId) {
        LOCAL_STASIS_ENTITIES.remove(entityId);
        ENTITY_OVERRIDES.remove(entityId);
        LINKED_OVERRIDES.remove(entityId);
    }

    public static boolean isEntityInLocalStasis(int entityId) {
        return LOCAL_STASIS_ENTITIES.containsKey(entityId);
    }

    /** Read-only check for packet sync interpolation without advancing {@code combinedAcc}. */
    public static boolean isEntityInRewindField(Entity entity) {
        if (!hasAnyActiveEffect() || entity == null || entity instanceof Player || entity instanceof EchoPhantomEntity) {
            return false;
        }
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return false;
        if (LOCAL_STASIS_ENTITIES.containsKey(entity.getId()) || LINKED_OVERRIDES.containsKey(entity.getId())) {
            return false;
        }
        ClientEntityOverride ov = ENTITY_OVERRIDES.get(entity.getId());
        if (ov != null && ov.scale < 0.0f) return false;
        if (ModEnchantments.hasTemporalProtection(entity)) return false;
        ClientField field = findPrimaryAtForEntity(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity);
        return field != null && field.mode == TimeMode.REWIND;
    }

    public static boolean isEntityInsideAnomaly(Entity entity) {
        if (fieldArray.length == 0 || entity == null) return false;
        double x = entity.getX();
        double y = entity.getY() + entity.getBbHeight() * 0.5;
        double z = entity.getZ();
        ClientField[] arr = fieldArray;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            if (f.isOperational() && f.mode == TimeMode.ANOMALY && f.contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }

    public static void clear() {
        clearForDimension(null);
    }

    public static void clearForDimension(@Nullable ResourceKey<Level> dim) {
        FIELDS.clear();
        fieldArray = EMPTY_FIELDS;
        LOCAL_STASIS_ENTITIES.clear();
        ENTITY_OVERRIDES.clear();
        LINKED_OVERRIDES.clear();
        REWIND_SYNCED_THIS_TICK.clear();
        REWIND_ANIM_SYNCED_THIS_TICK.clear();
        ClientParticleRewind.clear();
        com.chronofield.client.render.ForesightRenderer.clear();
        currentDimension = dim;
        setOperationalStasis(false);
    }

    public static Collection<ClientField> getFields() {
        if (fieldArray.length == 0) return Collections.emptyList();
        return FIELDS.values();
    }

    public static ClientField[] getFieldArray() {
        return fieldArray;
    }

    @Nullable
    public static ClientField getField(String id) {
        return FIELDS.get(id);
    }

    public static void onClientTick(@Nullable ClientLevel level) {
        if (level == null) {
            clear();
            return;
        }
        ResourceKey<Level> dim = level.dimension();
        if (currentDimension != null && !currentDimension.equals(dim)) {
            clearForDimension(dim);
            return;
        }
        boolean stasis = false;
        boolean anyRewind = false;
        ClientField[] arr = fieldArray;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            f.clientTick();
            ClientParticleRewind.onFieldClientTick(f, level);
            if (f.isOperational()) {
                if (f.mode == TimeMode.REWIND) {
                    anyRewind = true;
                }
                if (f.mode == TimeMode.STASIS || f.mode == TimeMode.ANOMALY
                        || (f.mode == TimeMode.PULSE && (f.pulseScaleA == 0.0 || f.pulseScaleB == 0.0))) {
                    stasis = true;
                }
            }
        }
        if (!anyRewind && (!REWIND_SYNCED_THIS_TICK.isEmpty() || !REWIND_ANIM_SYNCED_THIS_TICK.isEmpty())) {
            clearPerTickRewindFlags();
        }
        setOperationalStasis(stasis);
        if (!LOCAL_STASIS_ENTITIES.isEmpty()) {
            Iterator<Map.Entry<Integer, Integer>> it = LOCAL_STASIS_ENTITIES.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Integer, Integer> entry = it.next();
                int next = entry.getValue() - 1;
                if (next <= 0) {
                    it.remove();
                } else {
                    entry.setValue(next);
                }
            }
        }
        advanceOverrides(ENTITY_OVERRIDES);
        advanceOverrides(LINKED_OVERRIDES);
    }

    private static void advanceOverrides(Map<Integer, ClientEntityOverride> overrides) {
        if (overrides.isEmpty()) return;
        Iterator<Map.Entry<Integer, ClientEntityOverride>> it = overrides.entrySet().iterator();
        while (it.hasNext()) {
            ClientEntityOverride ov = it.next().getValue();
            ov.remainingTicks--;
            if (ov.remainingTicks <= 0) {
                it.remove();
                continue;
            }
            if (ov.scale > 0.0f) {
                ov.accumulator += ov.scale;
                int ticks = Math.clamp((int) Math.floor(ov.accumulator), 0, 4);
                ov.accumulator -= ticks;
                if (ov.accumulator < 0.0) ov.accumulator = 0.0;
                ov.ticksToRun = ticks;
            }
        }
    }

    @Nullable
    public static ClientField findPrimaryAt(double x, double y, double z) {
        return findPrimaryMatching(x, y, z, null, false, false);
    }

    @Nullable
    public static ClientField findPrimaryAtForPlayer(double x, double y, double z) {
        return findPrimaryMatching(x, y, z, null, false, true);
    }

    /**
     * Finds the best Chrono Anchor field containing (x, y, z) for the Rift Barometer HUD.
     * Ignores temporary Chrono Orbs, Hourglasses, and Rift anomaly fields themselves,
     * while still returning inactive or Rift-suppressed Anchor fields so the player sees their status.
     */
    @Nullable
    public static ClientField findAnchorFieldAt(double x, double y, double z) {
        ClientField[] arr = fieldArray;
        if (arr.length == 0) return null;
        ClientField chosen = null;
        double chosenDistSq = Double.MAX_VALUE;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            if (!f.isAnchorField || !f.contains(x, y, z)) continue;
            double dx = f.cx - x;
            double dy = f.cy - y;
            double dz = f.cz - z;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (chosen == null || isBetterBarometerAnchor(f, distSq, chosen, chosenDistSq)) {
                chosen = f;
                chosenDistSq = distSq;
            }
        }
        return chosen;
    }

    private static boolean isBetterBarometerAnchor(ClientField a, double aDistSq, ClientField b, double bDistSq) {
        if (a.suppressedByRift != b.suppressedByRift) return a.suppressedByRift;
        boolean aElig = a.riftBlockedReason == TemporalRiftSpawner.REASON_ELIGIBLE;
        boolean bElig = b.riftBlockedReason == TemporalRiftSpawner.REASON_ELIGIBLE;
        if (aElig != bElig) return aElig;
        boolean aOp = a.isOperational();
        boolean bOp = b.isOperational();
        if (aOp != bOp) return aOp;
        if (a.priority != b.priority) return a.priority > b.priority;
        if (Math.abs(a.riftChancePerCheck - b.riftChancePerCheck) > 1.0e-5f) {
            return a.riftChancePerCheck > b.riftChancePerCheck;
        }
        return aDistSq < bDistSq;
    }

    @Nullable
    private static ClientField findAnomalyAt(double x, double y, double z) {
        ClientField[] arr = fieldArray;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            if (f.isOperational() && f.mode == TimeMode.ANOMALY && f.contains(x, y, z)) {
                return f;
            }
        }
        return null;
    }

    /** Effective movement time scale for a local player: 0.0 in Stasis/Rewind, (0, 1) in slow-mo, (1, 2.5] in acceleration. */
    public static double localPlayerTimeScale(@Nullable Player player) {
        if (!hasAnyActiveEffect() || player == null || player.isSpectator() || player.isPassenger()) {
            return 1.0;
        }
        ClientEntityOverride linked = LINKED_OVERRIDES.get(player.getId());
        if (linked != null) {
            return linked.scale <= 0.0f ? 0.0 : Math.clamp(linked.scale, 0.01, 2.5);
        }
        double px = player.getX();
        double py = player.getY() + player.getBbHeight() * 0.5;
        double pz = player.getZ();

        // ANOMALY bypasses Temporal Ward & Temporal Immunity for survival/adventure players
        if (!player.isCreative()) {
            ClientField anomaly = findAnomalyAt(px, py, pz);
            if (anomaly != null) {
                AnomalyChaos.AnomalyState st = AnomalyChaos.evaluate(anomaly.anomalySeed, player.getUUID(), anomaly.anomalyTick);
                if (st.mode() == TimeMode.STASIS || st.scale() <= 0.0) {
                    return 0.0;
                }
                return Math.clamp(st.scale(), 0.01, 2.5);
            }
        }

        double scale = 1.0;
        if (!ModEnchantments.hasTemporalProtection(player) && fieldArray.length > 0) {
            ClientField inside = findPrimaryAtForPlayer(px, py, pz);
            if (inside != null && inside.isOperational()) {
                if (inside.mode == TimeMode.STASIS || inside.mode == TimeMode.REWIND || inside.effectiveScale <= 0.0) {
                    return 0.0;
                }
                double combined = resolveMultiplicativeDilationScale(px, py, pz, null, true);
                if (Math.abs(combined - 1.0) > 0.001) {
                    scale = Math.clamp(combined, 0.01, 2.5);
                }
            }
        }

        ClientEntityOverride ov = ENTITY_OVERRIDES.get(player.getId());
        if (ov != null && ov.scale > 0.0f) {
            if (ov.scale < 1.0f && ModEnchantments.hasTemporalProtection(player)) {
                return scale;
            }
            scale = Math.clamp(scale * ov.scale, 0.01, 2.5);
        }
        return scale;
    }

    /** True when the local player is non-exempt inside operational Stasis, Rewind, or an Anomaly rolling Stasis. */
    public static boolean isLocalPlayerLookLocked(@Nullable Player player) {
        if (!hasAnyActiveEffect() || player == null || player.isSpectator()) {
            return false;
        }
        ClientEntityOverride linked = LINKED_OVERRIDES.get(player.getId());
        if (linked != null) return linked.scale <= 0.0f;
        double px = player.getX();
        double py = player.getY() + player.getBbHeight() * 0.5;
        double pz = player.getZ();
        if (!player.isCreative()) {
            ClientField anomaly = findAnomalyAt(px, py, pz);
            if (anomaly != null) {
                AnomalyChaos.AnomalyState st = AnomalyChaos.evaluate(anomaly.anomalySeed, player.getUUID(), anomaly.anomalyTick);
                return st.mode() == TimeMode.STASIS || st.scale() <= 0.0;
            }
        }
        if (ModEnchantments.hasTemporalProtection(player)) {
            return false;
        }
        ClientField inside = findPrimaryAtForPlayer(px, py, pz);
        return inside != null && inside.isOperational()
                && (inside.mode == TimeMode.STASIS || inside.mode == TimeMode.REWIND || inside.effectiveScale <= 0.0);
    }

    @Nullable
    public static ClientField findPrimaryAtForEntity(double x, double y, double z, Entity entity) {
        return findPrimaryMatching(x, y, z, entity, false, false);
    }

    @Nullable
    public static ClientField findPrimaryAtForBlock(double x, double y, double z) {
        return findPrimaryMatching(x, y, z, null, true, false);
    }

    private static boolean carriesLocalPlayer(Entity vehicle) {
        for (Entity passenger : vehicle.getPassengers()) {
            if (passenger instanceof Player rider && rider.isLocalPlayer()) return true;
        }
        return false;
    }

    private static boolean carriesExemptLocalPlayer(Entity vehicle, ClientField field) {
        for (Entity passenger : vehicle.getPassengers()) {
            if (passenger instanceof Player rider && rider.isLocalPlayer()) {
                return field.localPlayerExempt || ModEnchantments.hasTemporalProtection(rider);
            }
        }
        return false;
    }

    private static int fieldTier(ClientField f) {
        if (f.mode == TimeMode.REWIND) return 3;
        if (f.isEffectivelyStasis()) return 2;
        if (f.mode == TimeMode.DILATION || f.mode == TimeMode.KINETIC || f.mode == TimeMode.PULSE) return 1;
        return 0;
    }

    private static double resolveMultiplicativeDilationScale(
            double x, double y, double z, @Nullable Entity entity, boolean skipLocalPlayerExempt
    ) {
        ClientField[] arr = fieldArray;
        double product = 1.0;
        int matched = 0;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            if (!f.isOperational() || !f.contains(x, y, z)) continue;
            if (skipLocalPlayerExempt && (f.localPlayerExempt || f.mode == TimeMode.KINETIC)) continue;
            if (entity != null && !(entity instanceof Player)) {
                if (!f.affectsEntity(entity)) continue;
                if (entity.isVehicle() && carriesExemptLocalPlayer(entity, f)) continue;
            }
            if (f.mode == TimeMode.DILATION || f.mode == TimeMode.KINETIC || f.mode == TimeMode.PULSE) {
                product *= f.effectiveScale;
                matched++;
            }
        }
        return matched == 0 ? 1.0 : Math.clamp(product, 0.05, 4.0);
    }

    @Nullable
    private static ClientField findPrimaryMatching(
            double x, double y, double z, @Nullable Entity entity, boolean blockQuery, boolean skipLocalPlayerExempt
    ) {
        ClientField[] arr = fieldArray;
        if (arr.length == 0) return null;
        ClientField chosen = null;
        int chosenTier = -1;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            if (!f.isOperational() || !f.contains(x, y, z)) continue;
            if (skipLocalPlayerExempt && (f.localPlayerExempt || f.mode == TimeMode.KINETIC)) continue;
            if (entity != null && !(entity instanceof Player)) {
                if (!f.affectsEntity(entity)) continue;
                // The vehicle carrying this player is exempt wherever the player is
                if (entity.isVehicle() && carriesExemptLocalPlayer(entity, f)) continue;
            }
            if (blockQuery && (!f.affectsBlocks() || f.mode == TimeMode.ANOMALY)) continue;
            int tier = fieldTier(f);
            if (chosen == null || tier > chosenTier) {
                chosen = f;
                chosenTier = tier;
            } else if (tier == chosenTier) {
                if (f.priority > chosen.priority) {
                    chosen = f;
                } else if (tier == 1 && f.priority == chosen.priority && f.effectiveScale < chosen.effectiveScale) {
                    chosen = f;
                }
            }
        }
        return chosen;
    }

    /** Client copy of the server's edge stop, so a fast arrow is not drawn deeper than it really is. */
    public static boolean freezeAtStasisEdge(Entity entity, StasisEdge.Flight flight) {
        if (!hasOperationalStasis) return false;
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return false;
        ClientEntityOverride ov = ENTITY_OVERRIDES.get(entity.getId());
        if (ov != null && ov.scale < 0.0f) return false;
        if (ModEnchantments.hasTemporalProtection(entity)) return false;
        Vec3 stopPos = StasisEdge.stopPosition(entity, flight, (e, from, move) -> {
            double toX = from.x + move.x;
            double toY = from.y + move.y;
            double toZ = from.z + move.z;
            double minX = Math.min(from.x, toX), maxX = Math.max(from.x, toX);
            double minY = Math.min(from.y, toY), maxY = Math.max(from.y, toY);
            double minZ = Math.min(from.z, toZ), maxZ = Math.max(from.z, toZ);
            double first = 1.0;
            ClientField[] arr = fieldArray;
            for (int i = 0; i < arr.length; i++) {
                ClientField f = arr[i];
                if (!f.isOperational() || !f.isEffectivelyStasis()) continue;
                AABB box = f.box;
                if (maxX < box.minX || minX > box.maxX || maxY < box.minY || minY > box.maxY || maxZ < box.minZ || minZ > box.maxZ) {
                    continue;
                }
                if (!f.affectsEntity(e)) continue;
                first = Math.min(first, StasisEdge.stopFraction(f.shape, f.center, f.radius, box, from, move));
            }
            return first;
        });
        if (stopPos == null) return false;
        ClientField there = findPrimaryAtForEntity(stopPos.x, stopPos.y + entity.getBbHeight() * 0.5, stopPos.z, entity);
        if (there == null || !there.isEffectivelyStasis()) return false;
        entity.setPos(stopPos);
        entity.setDeltaMovement(Vec3.ZERO);
        return true;
    }

    /**
     * Evaluates whether a client-side entity tick should run, freeze in Stasis, defer in Slow-Motion,
     * or run multiple times in Acceleration. Eliminates arrow/item/TNT/falling-block rubber-banding!
     */
    public static ClientTickDecision evaluateClientEntityTick(Entity entity) {
        if (!hasAnyActiveEffect() || entity == null || entity instanceof Player || entity instanceof EchoPhantomEntity) {
            return ClientTickDecision.NORMAL;
        }
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) {
            return ClientTickDecision.NORMAL;
        }
        if (LOCAL_STASIS_ENTITIES.containsKey(entity.getId())) {
            return ClientTickDecision.STASIS;
        }
        ClientEntityOverride linked = LINKED_OVERRIDES.get(entity.getId());
        if (linked != null) {
            if (linked.scale <= 0.0f) return ClientTickDecision.STASIS;
            if (linked.ticksToRun <= 0) return ClientTickDecision.SKIP;
            if (linked.ticksToRun == 1) return ClientTickDecision.NORMAL;
            return ClientTickDecision.accelerated(linked.ticksToRun);
        }
        // ANOMALY overrides Temporal Ward & potion immunity with chaotic per-entity timing
        ClientField anomaly = fieldArray.length > 0
                ? findAnomalyAt(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ())
                : null;
        if (anomaly != null && anomaly.affectsEntity(entity)) {
            AnomalyChaos.AnomalyState st = AnomalyChaos.evaluate(anomaly.anomalySeed, entity.getUUID(), anomaly.anomalyTick);
            if (st.mode() == TimeMode.STASIS) return ClientTickDecision.STASIS;
            if (st.ticksToRun() <= 0) return ClientTickDecision.SKIP;
            if (st.ticksToRun() == 1) return ClientTickDecision.NORMAL;
            return ClientTickDecision.accelerated(st.ticksToRun());
        }
        ClientEntityOverride ov = ENTITY_OVERRIDES.get(entity.getId());
        if (ov != null && ov.scale < 0.0f) {
            return ClientTickDecision.NORMAL;
        }
        if (ModEnchantments.hasTemporalProtection(entity)) {
            return ClientTickDecision.NORMAL;
        }
        // Another player's horse, boat or minecart: this client cannot tell whether that player is exempt, and
        // it only follows the server's positions anyway, so let it follow them
        if (entity.isVehicle() && !carriesLocalPlayer(entity)) {
            for (Entity passenger : entity.getPassengers()) {
                if (passenger instanceof Player) return ClientTickDecision.NORMAL;
            }
        }
        ClientField field = findPrimaryAtForEntity(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity);
        if (field == null) {
            if (ov != null && ov.scale > 0.0f) {
                if (ov.ticksToRun <= 0) return ClientTickDecision.SKIP;
                if (ov.ticksToRun == 1) return ClientTickDecision.NORMAL;
                return ClientTickDecision.accelerated(ov.ticksToRun);
            }
            return ClientTickDecision.NORMAL;
        }
        if (field.isEffectivelyStasis()) {
            return ClientTickDecision.STASIS;
        }
        if (field.mode == TimeMode.REWIND) {
            return ClientTickDecision.REWIND;
        }
        int ticks = field.clientTicksToRun;
        if (ov != null && ov.scale > 0.0f) {
            double combined = Math.clamp(field.effectiveScale * ov.scale, 0.05, 3.5);
            ov.combinedAcc += combined;
            ticks = Math.clamp((int) Math.floor(ov.combinedAcc), 0, 4);
            ov.combinedAcc -= ticks;
            if (ov.combinedAcc < 0.0) ov.combinedAcc = 0.0;
        }
        if (ticks <= 0) {
            return ClientTickDecision.SKIP;
        }
        if (ticks == 1) {
            return ClientTickDecision.NORMAL;
        }
        return ClientTickDecision.accelerated(ticks);
    }

    /**
     * Evaluates tick count for client-side BlockEntities at {@code pos}, skipping immune blocks and anchors.
     */
    public static int evaluateClientBlockEntityTicks(Level level, BlockPos pos) {
        if (fieldArray.length == 0) return 1;
        ClientField field = findPrimaryAtForBlock(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        if (field == null) return 1;
        var be = level.getBlockEntity(pos);
        if (be instanceof ChronoAnchorBlockEntity || be instanceof TemporalCapacitorBlockEntity
                || be instanceof FluxRelayBlockEntity || be instanceof ChronoRuneBlockEntity
                || level.getBlockState(pos).is(ChronoFieldTags.IMMUNE_BLOCKS)) {
            return 1;
        }
        return field.clientTicksToRun;
    }

    /**
     * Evaluates tick count for client-side Particles at (x, y, z).
     * Leaves Rewind reverse-implosion particles animating normally during Rewind.
     */
    public static int evaluateClientParticleTicks(double x, double y, double z) {
        ClientField field = findPrimaryAt(x, y, z);
        if (field == null || field.mode == TimeMode.REWIND) return 1;
        return field.clientTicksToRun;
    }

    public static float computeSubTickPartialTickForEntity(Entity entity, float vanillaPartialTick) {
        ClientEntityOverride linked = LINKED_OVERRIDES.get(entity.getId());
        if (linked != null) {
            if (linked.scale <= 0.0f) return 1.0f;
            return linked.scale < 1.0f
                    ? (float) Math.clamp(linked.accumulator + linked.scale * vanillaPartialTick, 0.0, 1.0)
                    : vanillaPartialTick;
        }
        if (LOCAL_STASIS_ENTITIES.containsKey(entity.getId())) {
            return 1.0f;
        }
        ClientField anomaly = fieldArray.length > 0
                ? findAnomalyAt(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ())
                : null;
        if (anomaly != null && anomaly.affectsEntity(entity)) {
            AnomalyChaos.AnomalyState st = AnomalyChaos.evaluate(anomaly.anomalySeed, entity.getUUID(), anomaly.anomalyTick);
            if (st.mode() == TimeMode.STASIS) return 1.0f;
            if (st.scale() > 0.0 && st.scale() < 1.0) {
                return (float) Math.clamp(st.fractionalAccumulator() + st.scale() * vanillaPartialTick, 0.0, 1.0);
            }
            return vanillaPartialTick;
        }
        ClientEntityOverride ov = ENTITY_OVERRIDES.get(entity.getId());
        if (ov != null && ov.scale < 0.0f) return vanillaPartialTick;
        if (ModEnchantments.hasTemporalProtection(entity)) return vanillaPartialTick;
        if (entity.isVehicle() && !carriesLocalPlayer(entity)) {
            for (Entity passenger : entity.getPassengers()) {
                if (passenger instanceof Player) return vanillaPartialTick;
            }
        }
        ClientField field = findPrimaryAtForEntity(
                entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity
        );
        if (field == null) {
            if (ov != null && ov.scale > 0.0f && ov.scale < 1.0f) {
                return (float) Math.clamp(ov.accumulator + ov.scale * vanillaPartialTick, 0.0, 1.0);
            }
            return vanillaPartialTick;
        }
        if (!field.isEffectivelyStasis() && field.mode != TimeMode.REWIND && ov != null && ov.scale > 0.0f) {
            double combined = Math.clamp(field.effectiveScale * ov.scale, 0.05, 3.5);
            if (combined < 1.0) {
                return (float) Math.clamp(ov.combinedAcc + combined * vanillaPartialTick, 0.0, 1.0);
            }
            return vanillaPartialTick;
        }
        return field.computeLocalPartialTick(vanillaPartialTick);
    }

    public static float computeSubTickPartialTickForBlock(double x, double y, double z, float vanillaPartialTick) {
        ClientField field = findPrimaryAtForBlock(x, y, z);
        if (field == null) return vanillaPartialTick;
        return field.computeLocalPartialTick(vanillaPartialTick);
    }

    /**
     * Computes OpenAL pitch multiplier for a sound originating at (x, y, z).
     */
    public static float computeAudioPitchMultiplier(double x, double y, double z) {
        ClientField field = findPrimaryAt(x, y, z);
        if (field == null) return 1.0f;
        return switch (field.mode) {
            case STASIS -> 0.25f;
            case REWIND -> 0.55f;
            case LOOP -> 1.08f;
            case ANOMALY -> (float) (0.65 + 0.55 * Math.abs(Math.sin(field.anomalyTick * 0.17)));
            case KINETIC, DILATION, PULSE -> {
                double s = field.effectiveScale;
                if (s <= 0.0) {
                    yield 0.25f;
                } else if (s < 1.0) {
                    yield (float) Math.clamp(0.35 + 0.65 * Math.sqrt(s), 0.35, 1.0);
                } else {
                    yield (float) Math.clamp(1.0 + 0.28 * (s - 1.0), 1.0, 1.85);
                }
            }
        };
    }

    /**
     * Computes OpenAL volume multiplier (muffles sounds inside Stasis).
     */
    public static float computeAudioVolumeMultiplier(double x, double y, double z) {
        ClientField field = findPrimaryAt(x, y, z);
        if (field == null) return 1.0f;
        return switch (field.mode) {
            case STASIS -> 0.22f;
            case PULSE -> field.effectiveScale == 0.0 ? 0.22f : 1.0f;
            case REWIND -> 0.85f;
            case ANOMALY -> 0.8f;
            default -> 1.0f;
        };
    }
}
