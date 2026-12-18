package com.chronofield.client;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.FrozenFluids;
import com.chronofield.core.StasisEdge;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.network.EntityStasisSyncPayload;
import com.chronofield.network.FieldRemovePayload;
import com.chronofield.network.FieldSyncPayload;
import net.minecraft.core.BlockPos;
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

import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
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

    private static final ClientField[] EMPTY_FIELDS = new ClientField[0];
    private static final Map<String, ClientField> FIELDS = new ConcurrentHashMap<>();
    /** Snapshot array rebuilt only on add/remove/clear so hot render/collision paths iterate with zero allocation. */
    private static volatile ClientField[] fieldArray = EMPTY_FIELDS;
    private static final Map<Integer, Integer> LOCAL_STASIS_ENTITIES = new ConcurrentHashMap<>();
    private static final java.util.Set<Integer> REWIND_SYNCED_THIS_TICK = ConcurrentHashMap.newKeySet();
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
        return field != null && field.mode == TimeMode.STASIS;
    }

    private ClientFieldCache() {}

    public static boolean hasAnyFields() {
        return fieldArray.length > 0;
    }

    public static boolean hasAnyActiveEffect() {
        return fieldArray.length > 0 || !LOCAL_STASIS_ENTITIES.isEmpty();
    }

    public static boolean hasOperationalStasisField() {
        return hasOperationalStasis;
    }

    private static void refreshOperationalStasis() {
        ClientField[] arr = fieldArray;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            if (f.isOperational() && f.mode == TimeMode.STASIS) {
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

    public static void handleSync(FieldSyncPayload payload) {
        boolean structureChanged = false;
        if (currentDimension != null && !currentDimension.equals(payload.dimension())) {
            FIELDS.clear();
            LOCAL_STASIS_ENTITIES.clear();
            REWIND_SYNCED_THIS_TICK.clear();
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

    public static boolean isEntityInLocalStasis(int entityId) {
        return LOCAL_STASIS_ENTITIES.containsKey(entityId);
    }

    public static void clear() {
        clearForDimension(null);
    }

    public static void clearForDimension(@Nullable ResourceKey<Level> dim) {
        FIELDS.clear();
        fieldArray = EMPTY_FIELDS;
        LOCAL_STASIS_ENTITIES.clear();
        REWIND_SYNCED_THIS_TICK.clear();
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

    public static void onClientTick(@Nullable ResourceKey<Level> dim) {
        if (dim == null) {
            clear();
            return;
        }
        if (currentDimension != null && !currentDimension.equals(dim)) {
            clearForDimension(dim);
            return;
        }
        boolean stasis = false;
        ClientField[] arr = fieldArray;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            f.clientTick();
            if (f.isOperational() && f.mode == TimeMode.STASIS) {
                stasis = true;
            }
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
    }

    @Nullable
    public static ClientField findPrimaryAt(double x, double y, double z) {
        return findPrimaryMatching(x, y, z, null, false, false);
    }

    @Nullable
    public static ClientField findPrimaryAtForPlayer(double x, double y, double z) {
        return findPrimaryMatching(x, y, z, null, false, true);
    }

    /** Effective movement time scale for a non-exempt local player: 0.0 in Stasis/Rewind, (0, 1) in slow-mo, 1.0 otherwise. */
    public static double localPlayerTimeScale(@Nullable Player player) {
        if (fieldArray.length == 0 || player == null || player.isSpectator() || player.isPassenger()) {
            return 1.0;
        }
        ClientField inside = findPrimaryAtForPlayer(
                player.getX(),
                player.getY() + player.getBbHeight() * 0.5,
                player.getZ()
        );
        if (inside == null || !inside.isOperational()) {
            return 1.0;
        }
        if (inside.mode == TimeMode.STASIS || inside.mode == TimeMode.REWIND || inside.effectiveScale <= 0.0) {
            return 0.0;
        }
        if (inside.effectiveScale < 0.999) {
            return Math.clamp(inside.effectiveScale, 0.01, 1.0);
        }
        return 1.0;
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

    @Nullable
    private static ClientField findPrimaryMatching(
            double x, double y, double z, @Nullable Entity entity, boolean blockQuery, boolean skipLocalPlayerExempt
    ) {
        ClientField[] arr = fieldArray;
        if (arr.length == 0) return null;
        ClientField chosen = null;
        for (int i = 0; i < arr.length; i++) {
            ClientField f = arr[i];
            if (!f.isOperational() || !f.contains(x, y, z)) continue;
            if (skipLocalPlayerExempt && f.localPlayerExempt) continue;
            if (entity != null && !(entity instanceof Player)) {
                if (!f.affectsEntity(entity)) continue;
                // The vehicle carrying this player is exempt wherever the player is
                if (f.localPlayerExempt && entity.isVehicle() && carriesLocalPlayer(entity)) continue;
            }
            if (blockQuery && !f.affectsBlocks()) continue;
            if (chosen == null) {
                chosen = f;
            } else if (f.mode == TimeMode.REWIND && chosen.mode != TimeMode.REWIND) {
                chosen = f;
            } else if (f.mode == TimeMode.STASIS && chosen.mode != TimeMode.REWIND && chosen.mode != TimeMode.STASIS) {
                chosen = f;
            } else if (f.mode == chosen.mode && f.priority > chosen.priority) {
                chosen = f;
            } else if (chosen.mode == TimeMode.DILATION && f.mode == TimeMode.DILATION
                    && f.priority == chosen.priority && f.effectiveScale < chosen.effectiveScale) {
                chosen = f;
            }
        }
        return chosen;
    }

    /** Client copy of the server's edge stop, so a fast arrow is not drawn deeper than it really is. */
    public static boolean freezeAtStasisEdge(Entity entity, StasisEdge.Flight flight) {
        if (!hasOperationalStasis) return false;
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return false;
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
                if (!f.isOperational() || f.mode != TimeMode.STASIS) continue;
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
        if (there == null || there.mode != TimeMode.STASIS) return false;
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
        // Another player's horse, boat or minecart: this client cannot tell whether that player is exempt, and
        // it only follows the server's positions anyway, so let it follow them
        if (entity.isVehicle() && !carriesLocalPlayer(entity)) {
            for (Entity passenger : entity.getPassengers()) {
                if (passenger instanceof Player) return ClientTickDecision.NORMAL;
            }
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
        return ClientTickDecision.accelerated(ticks);
    }

    /**
     * Evaluates tick count for client-side BlockEntities at {@code pos}, skipping immune blocks and anchors.
     */
    public static int evaluateClientBlockEntityTicks(Level level, BlockPos pos) {
        if (FIELDS.isEmpty()) return 1;
        ClientField field = findPrimaryAtForBlock(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        if (field == null) return 1;
        var be = level.getBlockEntity(pos);
        if (be instanceof ChronoAnchorBlockEntity || be instanceof TemporalCapacitorBlockEntity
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
        if (entity.isVehicle() && !carriesLocalPlayer(entity)) {
            for (Entity passenger : entity.getPassengers()) {
                if (passenger instanceof Player) return vanillaPartialTick;
            }
        }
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
