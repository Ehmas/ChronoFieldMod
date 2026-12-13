package com.chronofield.client;

import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.core.StasisEdge;
import com.chronofield.network.EntityStasisSyncPayload;
import com.chronofield.network.FieldRemovePayload;
import com.chronofield.network.FieldSyncPayload;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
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
    }

    public static final class ClientField {
        public final ResourceKey<Level> dimension;
        public final String id;
        public FieldShape shape;
        public Vec3 center;
        public double radius;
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

        ClientField(FieldSyncPayload p) {
            this.dimension = p.dimension();
            this.id = p.fieldId();
            update(p);
            this.clientAccumulator = p.tickAccumulator();
            this.clientTicksToRun = p.mode() == TimeMode.STASIS || p.mode() == TimeMode.REWIND ? 0 : 1;
        }

        void update(FieldSyncPayload p) {
            TimeMode prevMode = this.mode;
            double prevScale = this.effectiveScale;

            this.shape = p.shape();
            this.center = new Vec3(p.cx(), p.cy(), p.cz());
            this.radius = p.radius();
            this.box = new AABB(p.minX(), p.minY(), p.minZ(), p.maxX(), p.maxY(), p.maxZ());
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

            // Re-anchor client accumulator on mode/scale change or significant phase drift
            // (allow 1-tick network phase difference without snapping slow-motion every 2 ticks)
            double driftLimit = Math.max(0.35, Math.abs(this.effectiveScale) + 0.15);
            if (prevMode != this.mode || Math.abs(prevScale - this.effectiveScale) > 0.05
                    || Math.abs(this.clientAccumulator - this.serverAccumulator) > driftLimit) {
                this.clientAccumulator = this.serverAccumulator;
            }
            if (!isOperational()) {
                this.clientTicksToRun = 1;
            } else if (this.mode == TimeMode.STASIS || this.mode == TimeMode.REWIND) {
                this.clientTicksToRun = 0;
            }
        }

        public boolean isOperational() {
            return active && !pausedUnloaded && !starvedOfFlux;
        }

        public boolean affectsBlocks() {
            return filterMode == TargetFilterMode.ALL || filterMode == TargetFilterMode.BLACKLIST;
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
            if (!box.contains(x, y, z)) return false;
            if (shape == FieldShape.SPHERE) {
                double dx = x - center.x;
                double dy = y - center.y;
                double dz = z - center.z;
                return (dx * dx + dy * dy + dz * dz) <= (radius * radius);
            }
            return true;
        }

        /**
         * Called on START_CLIENT_TICK before ClientLevel.tickEntities() so entity/block-entity/particle
         * ticking and sub-tick render interpolation stay in exact mathematical lockstep!
         */
        public void clientTick() {
            if (!isOperational()) {
                this.clientAccumulator = 0.0;
                this.clientTicksToRun = 1;
                return;
            }
            if (mode == TimeMode.STASIS || mode == TimeMode.REWIND) {
                this.clientTicksToRun = 0;
                return;
            }
            if (mode == TimeMode.LOOP) {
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
            if (mode == TimeMode.STASIS) {
                return 1.0f;
            }
            if (mode == TimeMode.DILATION && effectiveScale > 0.0 && effectiveScale < 1.0) {
                double interp = Math.clamp(clientAccumulator + effectiveScale * vanillaPartialTick, 0.0, 1.0);
                return (float) interp;
            }
            return vanillaPartialTick;
        }
    }

    private static final Map<String, ClientField> FIELDS = new ConcurrentHashMap<>();
    private static final Map<Integer, Integer> LOCAL_STASIS_ENTITIES = new ConcurrentHashMap<>();
    private static final java.util.Set<Integer> REWIND_SYNCED_THIS_TICK = ConcurrentHashMap.newKeySet();
    @Nullable
    private static ResourceKey<Level> currentDimension;

    private ClientFieldCache() {}

    public static void markEntityRewindSyncedThisTick(int entityId) {
        REWIND_SYNCED_THIS_TICK.add(entityId);
    }

    public static boolean consumeRewindSyncedThisTick(int entityId) {
        return REWIND_SYNCED_THIS_TICK.remove(entityId);
    }

    public static void handleSync(FieldSyncPayload payload) {
        if (currentDimension != null && !currentDimension.equals(payload.dimension())) {
            FIELDS.clear();
            LOCAL_STASIS_ENTITIES.clear();
        }
        currentDimension = payload.dimension();
        FIELDS.compute(payload.fieldId(), (id, existing) -> {
            if (existing == null) {
                return new ClientField(payload);
            }
            existing.update(payload);
            return existing;
        });
    }

    public static void handleRemove(FieldRemovePayload payload) {
        FIELDS.remove(payload.fieldId());
    }

    public static void handleEntityStasisSync(EntityStasisSyncPayload payload) {
        if (payload.remainingTicks() <= 0) {
            LOCAL_STASIS_ENTITIES.remove(payload.entityId());
        } else {
            LOCAL_STASIS_ENTITIES.put(payload.entityId(), payload.remainingTicks());
        }
    }

    public static boolean isEntityInLocalStasis(int entityId) {
        return LOCAL_STASIS_ENTITIES.containsKey(entityId);
    }

    public static void clear() {
        FIELDS.clear();
        LOCAL_STASIS_ENTITIES.clear();
        REWIND_SYNCED_THIS_TICK.clear();
        currentDimension = null;
    }

    public static Collection<ClientField> getFields() {
        if (FIELDS.isEmpty()) return Collections.emptyList();
        return FIELDS.values();
    }

    @Nullable
    public static ClientField getField(String id) {
        return FIELDS.get(id);
    }

    public static void onClientTick(@Nullable ResourceKey<Level> dim) {
        if (dim == null) {
            clear();
            return;
        }
        if (currentDimension != null && !currentDimension.equals(dim)) {
            FIELDS.clear();
            LOCAL_STASIS_ENTITIES.clear();
            currentDimension = dim;
            return;
        }
        for (ClientField f : FIELDS.values()) {
            f.clientTick();
        }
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
    }

    @Nullable
    public static ClientField findPrimaryAt(double x, double y, double z) {
        return findPrimaryMatching(x, y, z, null, false);
    }

    @Nullable
    public static ClientField findPrimaryAtForEntity(double x, double y, double z, Entity entity) {
        return findPrimaryMatching(x, y, z, entity, false);
    }

    @Nullable
    public static ClientField findPrimaryAtForBlock(double x, double y, double z) {
        return findPrimaryMatching(x, y, z, null, true);
    }

    @Nullable
    private static ClientField findPrimaryMatching(double x, double y, double z, @Nullable Entity entity, boolean blockQuery) {
        if (FIELDS.isEmpty()) return null;
        ClientField chosen = null;
        for (ClientField f : FIELDS.values()) {
            if (!f.isOperational() || !f.contains(x, y, z)) continue;
            if (entity != null && !(entity instanceof Player) && !f.affectsEntity(entity)) continue;
            if (blockQuery && !f.affectsBlocks()) continue;
            if (chosen == null) {
                chosen = f;
            } else if (f.mode == TimeMode.REWIND && chosen.mode != TimeMode.REWIND) {
                chosen = f;
            } else if (f.mode == TimeMode.STASIS && chosen.mode != TimeMode.REWIND && chosen.mode != TimeMode.STASIS) {
                chosen = f;
            } else if (chosen.mode == TimeMode.DILATION && f.mode == TimeMode.DILATION && f.effectiveScale < chosen.effectiveScale) {
                chosen = f;
            }
        }
        return chosen;
    }

    public static List<ClientField> findAllAt(double x, double y, double z) {
        if (FIELDS.isEmpty()) return Collections.emptyList();
        List<ClientField> hits = null;
        for (ClientField f : FIELDS.values()) {
            if (f.contains(x, y, z)) {
                if (hits == null) hits = new ArrayList<>(2);
                hits.add(f);
            }
        }
        return hits == null ? Collections.emptyList() : hits;
    }

    /** Client copy of the server's edge stop, so a fast arrow is not drawn deeper than it really is. */
    public static void freezeAtStasisEdge(Entity entity, StasisEdge.Flight flight) {
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return;
        boolean stopped = StasisEdge.stop(entity, flight, (e, from, move) -> {
            double first = 1.0;
            for (ClientField f : FIELDS.values()) {
                if (!f.isOperational() || f.mode != TimeMode.STASIS || !f.affectsEntity(e)) continue;
                first = Math.min(first, StasisEdge.stopFraction(f.shape, f.center, f.radius, f.box, from, move));
            }
            return first;
        });
        if (stopped) {
            entity.setDeltaMovement(Vec3.ZERO);
        }
    }

    /**
     * Evaluates whether a client-side entity tick should run, freeze in Stasis, defer in Slow-Motion,
     * or run multiple times in Acceleration. Eliminates arrow/item/TNT/falling-block rubber-banding!
     */
    public static ClientTickDecision evaluateClientEntityTick(Entity entity) {
        if (entity == null || entity instanceof Player || entity instanceof EchoPhantomEntity) {
            return ClientTickDecision.NORMAL;
        }
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) {
            return ClientTickDecision.NORMAL;
        }
        if (LOCAL_STASIS_ENTITIES.containsKey(entity.getId())) {
            return ClientTickDecision.STASIS;
        }
        ClientField field = findPrimaryAtForEntity(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity);
        if (field == null) {
            return ClientTickDecision.NORMAL;
        }
        if (field.mode == TimeMode.STASIS) {
            return ClientTickDecision.STASIS;
        }
        if (field.mode == TimeMode.REWIND) {
            return ClientTickDecision.REWIND;
        }
        int ticks = field.clientTicksToRun;
        if (ticks <= 0) {
            return ClientTickDecision.SKIP;
        }
        if (ticks == 1) {
            return ClientTickDecision.NORMAL;
        }
        return new ClientTickDecision(ticks, false, false);
    }

    /**
     * Evaluates tick count for client-side BlockEntities at (x, y, z).
     */
    public static int evaluateClientBlockEntityTicks(double x, double y, double z) {
        ClientField field = findPrimaryAtForBlock(x, y, z);
        if (field == null) return 1;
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

    public static float computeSubTickPartialTick(double x, double y, double z, float vanillaPartialTick) {
        ClientField field = findPrimaryAt(x, y, z);
        if (field == null) return vanillaPartialTick;
        return field.computeLocalPartialTick(vanillaPartialTick);
    }

    public static float computeSubTickPartialTickForEntity(Entity entity, float vanillaPartialTick) {
        ClientField field = findPrimaryAtForEntity(
                entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity
        );
        if (field == null) return vanillaPartialTick;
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
            case DILATION -> {
                double s = field.effectiveScale;
                if (s < 1.0) {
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
            case REWIND -> 0.85f;
            default -> 1.0f;
        };
    }
}
