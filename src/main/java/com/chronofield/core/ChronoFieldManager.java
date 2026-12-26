package com.chronofield.core;

import java.util.function.Predicate;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.causality.TickSnapshot;
import com.chronofield.causality.WorldEventDelta;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.loop.LoopRecorder;
import com.chronofield.network.EntityStasisSyncPayload;
import com.chronofield.network.EntityTimeOverridePayload;
import com.chronofield.network.FieldRemovePayload;
import com.chronofield.network.FieldSyncPayload;
import com.chronofield.network.ModNetworking;
import com.chronofield.network.RewindEffectPayload;
import com.chronofield.watch.PocketWatchRewinder;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Per-ServerLevel coordinator for all ChronoFields, spatial indexing, overlap resolution,
 * Chrono-Links, single-entity local stasis (Phase Caliper), and multiplayer synchronization.
 */
public final class ChronoFieldManager {
    private static final Map<ServerLevel, ChronoFieldManager> MANAGERS = new IdentityHashMap<>();
    /** Whether any level has an operational Stasis field: lets hot paths skip the manager lookup. */
    private static volatile boolean anyOperationalStasis = false;

    private final ServerLevel level;
    private final ChronoFieldSavedData savedData;
    private final ChunkFieldIndex spatialIndex = new ChunkFieldIndex();
    private final PhaseShiftPhysics phaseShiftPhysics = new PhaseShiftPhysics();
    private final FrozenExplosions frozenExplosions = new FrozenExplosions();

    public record LockedPose(Vec3 pos, float yRot, float xRot, boolean passenger) {}

    public static final class EntityDilation {
        public double scale;
        public double accumulator;
        public int ticksToRun = 1;
        public int remainingTicks;

        EntityDilation(double scale, int remainingTicks) {
            this.scale = scale;
            this.remainingTicks = remainingTicks;
            this.ticksToRun = scale < 1.0 ? 0 : Math.min(4, (int) Math.floor(scale));
        }

        private void advance() {
            accumulator += scale;
            ticksToRun = Math.clamp((int) Math.floor(accumulator), 0, 4);
            accumulator = Math.max(0.0, accumulator - ticksToRun);
        }
    }

    // Single-entity short local stasis applied by Phase Caliper: entity UUID -> remaining ticks
    private final Map<UUID, Integer> singleEntityStasis = new HashMap<>();
    // Per-entity dilation overrides (e.g. Time Siphon slow/haste)
    private final Map<UUID, EntityDilation> entityDilations = new HashMap<>();
    // Time borrowed over a Sync Arrow link, kept apart from real effects so neither can end or feed the other
    private final Map<UUID, EntityDilation> linkedTimes = new HashMap<>();
    // Non-player LivingEntities whose Temporal Immunity potion state was recently synced to clients
    private final Map<UUID, Integer> syncedImmuneMobs = new HashMap<>();
    // Authoritative locked pose for non-exempt players currently frozen inside an operational Stasis / Anomaly field
    private final Map<UUID, LockedPose> stasisFrozenPlayers = new HashMap<>();
    // Players holding transient temporal attack/mining speed modifiers (ensures clean removal when last field expires)
    private final Set<UUID> acceleratedPlayers = new HashSet<>();
    // Previous-tick player positions used by TimeMode.KINETIC (ServerPlayer.getDeltaMovement() is stale on server)
    private final Map<UUID, Vec3> lastPlayerPos = new HashMap<>();

    private int syncTickCounter = 0;
    /** Sync rounds since every field was last sent whether it changed or not (refreshes HUD telemetry). */
    private int syncRoundsSinceRefresh = 0;
    private static final int SYNC_REFRESH_ROUNDS = 10;
    /** 128-bit fingerprint of what each field looked like to clients when it was last sent in a periodic sync. */
    private final Map<String, long[]> lastSyncSignature = new HashMap<>();
    /** Nearby players that have already received the current field state, mapped to their last-sent exempt flag. */
    private final Map<String, Map<UUID, Boolean>> syncedPlayersByField = new HashMap<>();
    /** FieldSync packets sent, for the performance test. */
    private long fieldSyncPacketsSent;
    private int chunkVerifyTickCounter = 0;
    private boolean hasOperationalStasis = false;
    private boolean hasRecordingFields = false;
    private boolean hasOperationalKinetic = false;

    private ChronoFieldManager(ServerLevel level) {
        this.level = level;
        this.savedData = ChronoFieldSavedData.get(level);
        this.spatialIndex.rebuild(savedData.getFieldsMap().values());
        refreshCachedFlags();
    }

    public boolean hasAnyFields() {
        return !savedData.getFieldsMap().isEmpty();
    }

    public boolean hasAnyActiveEffect() {
        return !savedData.getFieldsMap().isEmpty()
                || !singleEntityStasis.isEmpty()
                || !entityDilations.isEmpty()
                || !linkedTimes.isEmpty()
                || !acceleratedPlayers.isEmpty()
                || phaseShiftPhysics.hasTrackedEntities();
    }

    public void markPlayerAccelerated(UUID playerId) {
        acceleratedPlayers.add(playerId);
    }

    public void unmarkPlayerAccelerated(UUID playerId) {
        acceleratedPlayers.remove(playerId);
    }

    public boolean hasOperationalStasis() {
        return hasOperationalStasis;
    }

    public boolean hasRecordingFields() {
        return hasRecordingFields;
    }

    private void refreshCachedFlags() {
        boolean stasis = false;
        boolean recording = false;
        boolean kinetic = false;
        for (ChronoField field : savedData.getFieldsMap().values()) {
            if (!field.isTemporary()) {
                recording = true;
            }
            if (field.isOperational()) {
                if (field.hasStasisPhase() || field.getMode() == TimeMode.ANOMALY) {
                    stasis = true;
                }
                if (field.getMode() == TimeMode.KINETIC) {
                    kinetic = true;
                }
            }
            if (stasis && recording && kinetic) break;
        }
        setOperationalStasis(stasis);
        this.hasRecordingFields = recording;
        this.hasOperationalKinetic = kinetic;

        // Mounted players bypass ServerLevel#tickNonPassenger, so evaluate their stasis/acceleration here
        if (hasAnyActiveEffect() && !level.players().isEmpty()) {
            for (ServerPlayer sp : level.players()) {
                if (sp.isPassenger()) {
                    TemporalTickScheduler.evaluateEntityTick(level, sp);
                }
            }
        }
    }

    private void setOperationalStasis(boolean stasis) {
        if (this.hasOperationalStasis == stasis) return;
        this.hasOperationalStasis = stasis;
        if (!stasis) {
            this.stasisFrozenPlayers.clear();
        }
        // A manager being constructed is not in MANAGERS yet, so a new Stasis must not wait for the scan
        if (stasis) anyOperationalStasis = true;
        else refreshAnyOperationalStasis();
    }

    public LockedPose getOrLockStasisPlayerPose(ServerPlayer player) {
        UUID id = player.getUUID();
        LockedPose existing = stasisFrozenPlayers.get(id);
        if (existing == null) {
            LockedPose pose = new LockedPose(player.position(), player.getYRot(), player.getXRot(), player.isPassenger());
            stasisFrozenPlayers.put(id, pose);
            return pose;
        }
        if (existing.passenger() != player.isPassenger()) {
            LockedPose updated = new LockedPose(player.position(), existing.yRot(), existing.xRot(), player.isPassenger());
            stasisFrozenPlayers.put(id, updated);
            return updated;
        }
        return existing;
    }

    public boolean isStasisFrozen(UUID playerId) {
        return stasisFrozenPlayers.containsKey(playerId);
    }

    public void releaseStasisPlayer(UUID playerId) {
        stasisFrozenPlayers.remove(playerId);
    }

    public static void releaseStasisPlayerEverywhere(UUID playerId) {
        for (ChronoFieldManager mgr : MANAGERS.values()) {
            mgr.stasisFrozenPlayers.remove(playerId);
            mgr.acceleratedPlayers.remove(playerId);
            mgr.lastPlayerPos.remove(playerId);
        }
    }

    private static void refreshAnyOperationalStasis() {
        boolean any = false;
        for (ChronoFieldManager mgr : MANAGERS.values()) {
            if (mgr.hasOperationalStasis) {
                any = true;
                break;
            }
        }
        anyOperationalStasis = any;
    }

    /** Cheap global check, true when some level may have a Stasis field running. */
    public static boolean anyOperationalStasis() {
        return anyOperationalStasis;
    }

    public static ChronoFieldManager get(ServerLevel level) {
        return MANAGERS.computeIfAbsent(level, ChronoFieldManager::new);
    }

    @Nullable
    public static ChronoFieldManager getIfPresent(ServerLevel level) {
        return MANAGERS.get(level);
    }

    /** The real motion of an entity a field is holding still, or null. */
    @Nullable
    public HeldMotion heldMotion(UUID entityId) {
        for (ChronoField field : savedData.getFieldsMap().values()) {
            var recorder = field.getCausalityRecorder();
            if (!recorder.hasHeldRewoundEntities()) continue;
            HeldMotion held = recorder.heldMotion(entityId);
            if (held != null) return held;
        }
        return phaseShiftPhysics.heldMotion(entityId);
    }

    /**
     * Something changed the block in a way a rewind must not reach back across (it would duplicate
     * items), so every field covering it starts its history afresh.
     */
    public void forgetHistoryAt(BlockPos pos) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(pos);
        if (candidates == null || candidates.isEmpty()) return;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField field = candidates.get(i);
            if (field.contains(pos)) field.getCausalityRecorder().forget(level);
        }
    }

    public void retractWorkerActionsAt(BlockPos pos) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(pos);
        if (candidates == null || candidates.isEmpty()) return;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField field = candidates.get(i);
            if (field.contains(pos)) field.getLoopRecorder().retractWorkerAction(pos);
        }
    }

    public static void clearLevel(ServerLevel level) {
        ChronoFieldManager mgr = MANAGERS.remove(level);
        if (mgr != null) {
            for (ChronoField field : mgr.savedData.getFieldsMap().values()) {
                field.getCausalityRecorder().releaseRewoundEntities(level);
            }
            mgr.phaseShiftPhysics.clear();
            mgr.frozenExplosions.clear();
            mgr.spatialIndex.clear();
            mgr.singleEntityStasis.clear();
            mgr.entityDilations.clear();
            mgr.linkedTimes.clear();
            mgr.syncedImmuneMobs.clear();
            mgr.stasisFrozenPlayers.clear();
            mgr.acceleratedPlayers.clear();
            mgr.lastPlayerPos.clear();
            mgr.lastSyncSignature.clear();
            mgr.syncedPlayersByField.clear();
        }
        refreshAnyOperationalStasis();
    }

    /**
     * Ends every ephemeral loop so that the world is saved as it really is, not mid-playback.
     * Worker loops act on the real world: they keep their state and resume on the next load.
     */
    public static void stopAllLoops() {
        for (ChronoFieldManager mgr : MANAGERS.values()) {
            for (ChronoField field : mgr.savedData.getFieldsMap().values()) {
                LoopRecorder loop = field.getLoopRecorder();
                if (!loop.isWorkerMode()) loop.stop(mgr.level);
                if (loop.consumeUnsaved()) mgr.savedData.setDirty();
            }
        }
    }

    public static void clearAll() {
        MANAGERS.clear();
        anyOperationalStasis = false;
    }

    public ServerLevel getLevel() {
        return level;
    }

    public ChunkFieldIndex getSpatialIndex() {
        return spatialIndex;
    }

    public FrozenExplosions getFrozenExplosions() {
        return frozenExplosions;
    }

    public PhaseShiftPhysics getPhaseShiftPhysics() {
        return phaseShiftPhysics;
    }

    public Collection<ChronoField> getAllFields() {
        return Collections.unmodifiableCollection(savedData.getFieldsMap().values());
    }

    @Nullable
    public ChronoField getField(String id) {
        return savedData.getFieldsMap().get(id);
    }

    public ChronoField createSphereField(String id, Vec3 center, double radius, TimeMode mode, double scale, boolean creative) {
        ChronoField existing = savedData.getFieldsMap().remove(id);
        if (existing != null) {
            existing.getCausalityRecorder().releaseRewoundEntities(level);
            existing.getLoopRecorder().stop(level);
            spatialIndex.removeField(existing);
        }
        ChronoField field = ChronoField.createSphere(id, savedData.allocateOrder(), center, radius, mode, scale);
        field.setCreativeMode(creative);
        savedData.getFieldsMap().put(id, field);
        spatialIndex.indexField(field);
        refreshCachedFlags();
        savedData.setDirty();
        broadcastFieldSync(field);
        return field;
    }

    public ChronoField createBoxField(String id, AABB box, TimeMode mode, double scale, boolean creative) {
        ChronoField existing = savedData.getFieldsMap().remove(id);
        if (existing != null) {
            existing.getCausalityRecorder().releaseRewoundEntities(level);
            existing.getLoopRecorder().stop(level);
            spatialIndex.removeField(existing);
        }
        ChronoField field = ChronoField.createBox(id, savedData.allocateOrder(), box, mode, scale);
        field.setCreativeMode(creative);
        savedData.getFieldsMap().put(id, field);
        spatialIndex.indexField(field);
        refreshCachedFlags();
        savedData.setDirty();
        broadcastFieldSync(field);
        return field;
    }

    private static final int MAX_TEMPORARY_ORB_FIELDS = 8;

    /**
     * Creates a lightweight, auto-expiring pocket ChronoField (from Chrono Orb).
     * Never records causality history and never persists to world SavedData (zero idle overhead).
     */
    public ChronoField createTemporarySphereField(
            Vec3 center,
            double radius,
            TimeMode mode,
            double scale,
            int durationTicks,
            @Nullable UUID exemptPlayerId
    ) {
        return createTemporarySphereField("orb_", center, radius, mode, scale, durationTicks, exemptPlayerId);
    }

    /** Hourglass bubbles and Temporal Rifts are never pushed out to make room for orb and arrow bubbles. */
    public static final String HOURGLASS_PREFIX = "hourglass_";
    public static final String RIFT_PREFIX = "rift_";
    public static final String RUNE_PREFIX = "rune_";
    private static final int MAX_ACTIVE_RUNE_FIELDS = 16;

    /**
     * Triggers or refreshes a Chrono Rune's pocket field using a deterministic id per rune position,
     * so repeated Creative activations refresh one bubble instead of leaking duplicates.
     */
    public ChronoField triggerOrRefreshRuneField(
            String id,
            Vec3 center,
            double radius,
            TimeMode mode,
            double scale,
            int durationTicks,
            @Nullable UUID exemptPlayerId
    ) {
        ChronoField existing = savedData.getFieldsMap().get(id);
        if (existing != null && existing.isTemporary()) {
            boolean geomChanged = existing.getCenter().distanceToSqr(center) > 1.0e-4
                    || Math.abs(existing.getRadius() - radius) > 1.0e-4;
            boolean configChanged = existing.getMode() != mode
                    || Math.abs(existing.getConfiguredTimeScale() - ChronoField.clampScaleForMode(mode, scale)) > 1.0e-6
                    || existing.getExemptionMode() != ExemptionMode.LISTED_ONLY
                    || (exemptPlayerId != null && (existing.getExemptPlayers().size() != 1
                            || !existing.getExemptPlayers().contains(exemptPlayerId)))
                    || (exemptPlayerId == null && !existing.getExemptPlayers().isEmpty());
            existing.setTemporaryTicksRemaining(Math.max(20, durationTicks));
            if (geomChanged || configChanged) {
                existing.setSphereBounds(center, radius);
                existing.setMode(mode);
                existing.setConfiguredTimeScale(scale);
                existing.setExemptionMode(ExemptionMode.LISTED_ONLY);
                existing.clearExemptPlayers();
                if (exemptPlayerId != null) {
                    existing.addExemptPlayer(exemptPlayerId);
                }
                if (geomChanged) {
                    reindexField(existing);
                } else {
                    refreshCachedFlags();
                    broadcastFieldSync(existing);
                }
            }
            return existing;
        }
        int runeCount = 0;
        ChronoField oldestRune = null;
        for (ChronoField f : savedData.getFieldsMap().values()) {
            if (f.isTemporary() && f.getId().startsWith(RUNE_PREFIX)) {
                runeCount++;
                if (oldestRune == null || f.getCreatedOrder() < oldestRune.getCreatedOrder()) {
                    oldestRune = f;
                }
            }
        }
        if (runeCount >= MAX_ACTIVE_RUNE_FIELDS && oldestRune != null) {
            removeField(oldestRune.getId());
        }
        long order = savedData.allocateTransientOrder();
        ChronoField field = ChronoField.createSphere(id, order, center, radius, mode, scale);
        field.setCreativeMode(true);
        field.setTemporaryTicksRemaining(Math.max(20, durationTicks));
        field.setExemptionMode(ExemptionMode.LISTED_ONLY);
        if (exemptPlayerId != null) {
            field.addExemptPlayer(exemptPlayerId);
        }
        savedData.getFieldsMap().put(id, field);
        spatialIndex.indexField(field);
        refreshCachedFlags();
        broadcastFieldSync(field);
        return field;
    }

    public ChronoField createTemporalRift(Vec3 center, double baseRadius, int durationTicks) {
        return createTemporalRift(center, baseRadius, durationTicks, null);
    }

    public ChronoField createTemporalRift(Vec3 center, double baseRadius, int durationTicks, @Nullable ChronoField sourceAnchorField) {
        long order = savedData.allocateTransientOrder();
        String id = RIFT_PREFIX + order;
        double clamped = Math.max(4.0, Math.min(20.0, baseRadius));
        ChronoField field = ChronoField.createSphere(id, order, center, clamped, TimeMode.ANOMALY, 1.0);
        field.setCreativeMode(false);
        field.setTemporaryTicksRemaining(Math.max(20, durationTicks));
        field.setExemptionMode(ExemptionMode.NONE);
        field.setAnomalyBaseRadius(clamped);
        field.setAnomalySeed(level.getRandom().nextLong());
        field.setAnomalyTick(0);
        savedData.getFieldsMap().put(id, field);
        spatialIndex.indexField(field);
        if (sourceAnchorField != null) {
            if (sourceAnchorField.getMode() == TimeMode.REWIND) {
                sourceAnchorField.getCausalityRecorder().releaseRewoundEntities(level);
                sourceAnchorField.finishRewind();
            } else if (sourceAnchorField.getMode() == TimeMode.LOOP) {
                sourceAnchorField.getLoopRecorder().stop(level);
            }
            field.setSuppressedAnchorFieldId(sourceAnchorField.getId());
            sourceAnchorField.setSuppressedByRiftId(field.getId());
            onFieldOperationalStateChanged(sourceAnchorField);
            broadcastFieldSync(sourceAnchorField);
        }
        refreshCachedFlags();
        broadcastFieldSync(field);
        return field;
    }

    public ChronoField createTemporarySphereField(
            String idPrefix,
            Vec3 center,
            double radius,
            TimeMode mode,
            double scale,
            int durationTicks,
            @Nullable UUID exemptPlayerId
    ) {
        // Enforce a strict cap on simultaneous temporary orb fields per dimension
        int tempCount = 0;
        ChronoField oldestTemp = null;
        for (ChronoField f : savedData.getFieldsMap().values()) {
            if (f.isTemporary() && !f.getId().startsWith(HOURGLASS_PREFIX)
                    && !f.getId().startsWith(RIFT_PREFIX) && !f.getId().startsWith(RUNE_PREFIX)
                    && !f.getId().startsWith(com.chronofield.block.TemporalBellBlockEntity.BELL_FIELD_PREFIX)) {
                tempCount++;
                if (oldestTemp == null || f.getCreatedOrder() < oldestTemp.getCreatedOrder()) {
                    oldestTemp = f;
                }
            }
        }
        if (tempCount >= MAX_TEMPORARY_ORB_FIELDS && oldestTemp != null) {
            removeField(oldestTemp.getId());
        }

        long order = savedData.allocateTransientOrder();
        String id = idPrefix + order;
        ChronoField field = ChronoField.createSphere(id, order, center, radius, mode, scale);
        field.setCreativeMode(true);
        field.setTemporaryTicksRemaining(Math.max(20, durationTicks));
        field.setExemptionMode(ExemptionMode.LISTED_ONLY);
        if (exemptPlayerId != null) {
            field.addExemptPlayer(exemptPlayerId);
        }
        savedData.getFieldsMap().put(id, field);
        spatialIndex.indexField(field);
        refreshCachedFlags();
        broadcastFieldSync(field);
        return field;
    }

    public boolean removeField(String id) {
        ChronoField removed = savedData.getFieldsMap().remove(id);
        if (removed == null) return false;
        if (removed.getSuppressedAnchorFieldId() != null) {
            ChronoField anchorField = savedData.getFieldsMap().get(removed.getSuppressedAnchorFieldId());
            if (anchorField != null && id.equals(anchorField.getSuppressedByRiftId())) {
                anchorField.setSuppressedByRiftId(null);
                onFieldOperationalStateChanged(anchorField);
                broadcastFieldSync(anchorField);
            }
        }
        if (removed.getSuppressedByRiftId() != null) {
            ChronoField riftField = savedData.getFieldsMap().get(removed.getSuppressedByRiftId());
            if (riftField != null && id.equals(riftField.getSuppressedAnchorFieldId())) {
                riftField.setSuppressedAnchorFieldId(null);
            }
        }
        removed.getCausalityRecorder().releaseRewoundEntities(level);
        removed.getLoopRecorder().stop(level);
        removed.getCausalityRecorder().clear();
        spatialIndex.removeField(removed);
        refreshCachedFlags();
        // Re-evaluate any tracked entities near the removed field (preserves stasis if another field still covers them)
        for (Entity e : level.getEntities((Entity) null, removed.getBoundingBox().inflate(2.5),
                ent -> phaseShiftPhysics.isTracked(ent.getUUID()))) {
            if (isEntityInLocalStasis(e.getUUID())) continue;
            ResolvedFieldState remaining = resolveAt(e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ(), e);
            if (remaining.effectiveMode() != TimeMode.REWIND) {
                phaseShiftPhysics.updateBoundaryState(e, remaining.effectiveScale(), remaining.primaryField() != null);
            }
        }
        // Clean up any fields that were linked to the removed field so no dangling links remain
        for (ChronoField other : savedData.getFieldsMap().values()) {
            if (id.equals(other.getLinkedRedstoneFieldId())) {
                other.setLinkedRedstoneFieldId(null);
                other.setRedstoneOverridePower(-1);
                broadcastFieldSync(other);
            }
        }
        if (!removed.isTemporary() || removed.getLinkedRedstoneFieldId() != null) {
            savedData.setDirty();
        }
        lastSyncSignature.remove(id);
        broadcastFieldRemove(id);
        return true;
    }

    // ---- Synchronized Anchor Chain (Cycle-Safe BFS Propagation) ----

    /**
     * Collects all downstream ChronoFields linked to {@code masterId} directly or transitively
     * (A -> B -> C), guaranteed cycle-safe even if fields were linked in a loop.
     */
    public List<ChronoField> collectChainFollowers(String masterId) {
        List<ChronoField> result = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        visited.add(masterId);
        queue.add(masterId);

        Collection<ChronoField> all = savedData.getFieldsMap().values();
        while (!queue.isEmpty()) {
            String parentId = queue.poll();
            for (ChronoField candidate : all) {
                if (parentId.equals(candidate.getLinkedRedstoneFieldId()) && visited.add(candidate.getId())) {
                    result.add(candidate);
                    queue.add(candidate.getId());
                }
            }
        }
        return result;
    }

    public int countLinkedFollowers(String masterId) {
        int count = 0;
        for (ChronoField f : savedData.getFieldsMap().values()) {
            if (masterId.equals(f.getLinkedRedstoneFieldId())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Propagates Active / Mode (DILATION / STASIS) / TimeScale changes down the synchronized Anchor chain.
     * Does not force LOOP playback onto followers since Loops are local to one Anchor's bounds.
     */
    private boolean isFieldAnchorLocked(ChronoField field) {
        if (field.isSuppressedByRift()) return true;
        BlockPos anchorPos = field.getAnchorPos();
        if (anchorPos != null && level.isLoaded(anchorPos)
                && level.getBlockEntity(anchorPos) instanceof ChronoAnchorBlockEntity anchorBe) {
            return anchorBe.hasLivingBoundChronophage(level);
        }
        return false;
    }

    public void propagateChainModeAndStatus(ChronoField master) {
        List<ChronoField> followers = collectChainFollowers(master.getId());
        if (followers.isEmpty()) return;

        TimeMode masterMode = master.getMode();
        boolean masterActive = master.isActive();
        double masterScale = master.getConfiguredTimeScale();

        for (ChronoField follower : followers) {
            if (isFieldAnchorLocked(follower)) continue;
            if (!masterActive && follower.getMode() == TimeMode.REWIND) {
                follower.getCausalityRecorder().releaseRewoundEntities(level);
                follower.finishRewind();
            }
            follower.setActive(masterActive);
            if (masterMode == TimeMode.DILATION || masterMode == TimeMode.STASIS
                    || masterMode == TimeMode.KINETIC || masterMode == TimeMode.PULSE) {
                if (follower.getMode() == TimeMode.LOOP) {
                    follower.getLoopRecorder().stop(level);
                }
                if (follower.getMode() == TimeMode.REWIND) {
                    follower.getCausalityRecorder().releaseRewoundEntities(level);
                }
                follower.setMode(masterMode);
                follower.setConfiguredTimeScale(masterScale);
                if (masterMode == TimeMode.PULSE) {
                    follower.setPulseScaleA(master.getPulseScaleA());
                    follower.setPulseScaleB(master.getPulseScaleB());
                    follower.setPulseIntervalTicks(master.getPulseIntervalTicks());
                }
            }
            markDirtyAndSync(follower);
        }
    }

    /**
     * Triggers synchronized Rewind across all Anchors in the chain downstream of {@code master}.
     * Followers with no recorded history are cleanly skipped without altering their state.
     */
    public int propagateChainRewind(ChronoField master, int durationTicks, double speed) {
        List<ChronoField> followers = collectChainFollowers(master.getId());
        int triggered = 0;
        for (ChronoField follower : followers) {
            if (follower.isTemporary() || isFieldAnchorLocked(follower)) continue;
            int recorded = follower.getCausalityRecorder().recordedTickCount();
            if (recorded <= 0) continue;
            if (follower.getMode() == TimeMode.LOOP) {
                follower.getLoopRecorder().stop(level);
            }
            follower.setActive(true);
            follower.startRewind(durationTicks, speed);
            markDirtyAndSync(follower);
            triggered++;
        }
        return triggered;
    }

    /**
     * Clears recorded Rewind history across all Anchors in the chain downstream of {@code master}
     * so multi-room checkpoints stay aligned.
     */
    public void propagateChainClearHistory(ChronoField master) {
        for (ChronoField follower : collectChainFollowers(master.getId())) {
            if (isFieldAnchorLocked(follower)) continue;
            if (follower.getMode() == TimeMode.REWIND) {
                follower.getCausalityRecorder().releaseRewoundEntities(level);
                follower.finishRewind();
            }
            follower.cancelPendingAutoRewind();
            follower.getCausalityRecorder().clear();
            broadcastFieldSync(follower);
        }
    }

    /** Moves a sphere field (the Hourglass bubble follows its user), telling clients only when it really moved. */
    public void moveSphereField(ChronoField field, Vec3 center) {
        if (field.getCenter().distanceToSqr(center) < 1.0e-4) return;
        field.setSphereBounds(center, field.getRadius());
        field.markChunkStatusDirty();
        spatialIndex.indexField(field);
        broadcastFieldSync(field);
    }

    public void reindexField(ChronoField field) {
        field.markChunkStatusDirty();
        spatialIndex.indexField(field);
        refreshCachedFlags();
        savedData.setDirty();
        broadcastFieldSync(field);
    }

    public void markDirtyAndSync(ChronoField field) {
        refreshCachedFlags();
        savedData.setDirty();
        broadcastFieldSync(field);
    }

    public void onFieldOperationalStateChanged(ChronoField field) {
        refreshCachedFlags();
        broadcastFieldSync(field);
    }

    // ---- Single-Entity Local Stasis (Phase Caliper) ----

    public void applyLocalEntityStasis(UUID entityId, int durationTicks) {
        Entity e = level.getEntity(entityId);
        if (e != null && ModEnchantments.hasTemporalProtection(e)) return;
        int ticks = Math.max(1, durationTicks);
        singleEntityStasis.put(entityId, ticks);
        if (e != null) {
            phaseShiftPhysics.updateBoundaryState(e, 0.0, true);
            broadcastEntityStasis(e, ticks);
        }
    }

    public void applyEntityDilation(Entity entity, double scale, int durationTicks) {
        if (entity.isRemoved() || entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return;
        double clamped = Math.clamp(scale, 0.05, 3.5);
        if (clamped < 1.0 && ModEnchantments.hasTemporalProtection(entity)) return;
        int ticks = Math.max(1, durationTicks);
        entityDilations.put(entity.getUUID(), new EntityDilation(clamped, ticks));
        broadcastEntityTimeOverride(entity, (float) clamped, ticks);
    }

    @Nullable
    public EntityDilation getEntityDilation(UUID entityId) {
        return entityDilations.get(entityId);
    }

    public void removeEntityDilation(UUID entityId) {
        if (entityDilations.remove(entityId) != null) {
            Entity e = level.getEntity(entityId);
            if (e instanceof ServerPlayer sp) {
                TemporalTickScheduler.clearPlayerAccelerationAttributes(sp);
            }
            if (e != null) {
                broadcastEntityTimeOverride(e, 1.0f, 0);
            }
        }
    }

    public static void releaseEntityDilationEverywhere(UUID entityId) {
        for (ChronoFieldManager mgr : MANAGERS.values()) {
            boolean removedDilation = mgr.entityDilations.remove(entityId) != null;
            boolean removedLinked = mgr.linkedTimes.remove(entityId) != null;
            mgr.syncedImmuneMobs.remove(entityId);
            if (removedDilation || removedLinked) {
                Entity e = mgr.level.getEntity(entityId);
                ServerPlayer onlinePlayer = e instanceof ServerPlayer sp ? sp : mgr.level.getServer().getPlayerList().getPlayer(entityId);
                if (e != null) {
                    if (removedDilation) mgr.broadcastEntityTimeOverride(e, 1.0f, 0);
                    if (removedLinked) mgr.sendTimeOverride(e, new EntityTimeOverridePayload(e.getId(), 1.0f, 0, true));
                } else if (onlinePlayer != null) {
                    if (removedDilation) ModNetworking.sendToPlayer(onlinePlayer, new EntityTimeOverridePayload(onlinePlayer.getId(), 1.0f, 0, false));
                    if (removedLinked) ModNetworking.sendToPlayer(onlinePlayer, new EntityTimeOverridePayload(onlinePlayer.getId(), 1.0f, 0, true));
                }
            }
        }
    }

    // ---- Sync Arrow links ----

    /** The entity's flow of time with sync links left out; NaN while a Rewind or Rift chaos rules it. */
    public double ownTimeScale(Entity entity) {
        UUID id = entity.getUUID();
        if (PocketWatchRewinder.isRewinding(id)) return Double.NaN;
        if (singleEntityStasis.containsKey(id)) return 0.0;
        ResolvedFieldState resolved = resolveAt(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity);
        ChronoField field = resolved.primaryField();
        if (field != null && (field.getMode() == TimeMode.REWIND || field.getMode() == TimeMode.ANOMALY)) return Double.NaN;
        double scale = field != null ? resolved.effectiveScale() : 1.0;
        EntityDilation dilation = entityDilations.get(id);
        return dilation != null && scale > 0.0 ? Math.clamp(scale * dilation.scale, 0.05, 3.5) : scale;
    }

    /** Makes the entity run at a link partner's time; call once per server tick while that holds. */
    public void setLinkedTime(Entity entity, double scale, int remainingTicks) {
        EntityDilation linked = linkedTimes.get(entity.getUUID());
        boolean changed = linked == null || linked.scale != scale;
        if (linked == null) {
            linked = new EntityDilation(scale, remainingTicks);
            linkedTimes.put(entity.getUUID(), linked);
        }
        // Kept across changes: a Kinetic field changes the scale every tick, and a fresh accumulator would never fill up
        linked.scale = scale;
        linked.remainingTicks = remainingTicks;
        linked.advance();
        // The periodic resend reaches players who came into range after the last change
        if (changed || remainingTicks % 20 == 0) {
            sendTimeOverride(entity, new EntityTimeOverridePayload(entity.getId(), (float) scale, remainingTicks, true));
        }
    }

    @Nullable
    public EntityDilation getLinkedTime(UUID entityId) {
        return linkedTimes.get(entityId);
    }

    public void clearLinkedTime(Entity entity) {
        if (linkedTimes.remove(entity.getUUID()) == null) return;
        if (entity instanceof ServerPlayer player) {
            releaseStasisPlayer(player.getUUID());
            TemporalTickScheduler.clearPlayerAccelerationAttributes(player);
        }
        sendTimeOverride(entity, new EntityTimeOverridePayload(entity.getId(), 1.0f, 0, true));
    }

    /** Periodically syncs a non-player mob's Temporal Immunity potion state to nearby clients. */
    public void syncMobPotionImmunity(Entity mob) {
        UUID id = mob.getUUID();
        Integer lastSync = syncedImmuneMobs.get(id);
        int now = level.getServer().getTickCount();
        if (lastSync == null || (now - lastSync) >= 20) {
            syncedImmuneMobs.put(id, now);
            broadcastEntityTimeOverride(mob, -1.0f, 30);
        }
    }

    private void broadcastEntityTimeOverride(Entity entity, float scale, int remainingTicks) {
        sendTimeOverride(entity, new EntityTimeOverridePayload(entity.getId(), scale, remainingTicks, false));
    }

    private void sendTimeOverride(Entity entity, EntityTimeOverridePayload payload) {
        double maxDistSq = 128.0 * 128.0;
        for (ServerPlayer player : level.players()) {
            if (player == entity || player.position().distanceToSqr(entity.position()) <= maxDistSq) {
                ModNetworking.sendToPlayer(player, payload);
            }
        }
    }

    private void broadcastEntityStasis(Entity entity, int remainingTicks) {
        EntityStasisSyncPayload payload = new EntityStasisSyncPayload(entity.getId(), remainingTicks);
        double maxDistSq = 128.0 * 128.0;
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(entity.position()) <= maxDistSq) {
                ModNetworking.sendToPlayer(player, payload);
            }
        }
    }

    /** Lets an entity go before its local Stasis runs out. */
    public void releaseLocalEntityStasis(UUID entityId) {
        if (singleEntityStasis.remove(entityId) != null) endLocalStasis(entityId);
    }

    private void endLocalStasis(UUID entityId) {
        Entity e = level.getEntity(entityId);
        if (e != null) {
            ResolvedFieldState remaining = resolveAt(e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ(), e);
            if (remaining.effectiveMode() != TimeMode.REWIND) {
                phaseShiftPhysics.updateBoundaryState(e, remaining.effectiveScale(), remaining.primaryField() != null);
            }
            broadcastEntityStasis(e, 0);
        }
    }

    public boolean isEntityInLocalStasis(UUID entityId) {
        return singleEntityStasis.containsKey(entityId);
    }

    public int getLocalStasisRemaining(UUID entityId) {
        return singleEntityStasis.getOrDefault(entityId, 0);
    }

    // ---- Chunk Load/Unload Safety ----

    public void onChunkStatusChanged(ChunkPos chunkPos) {
        List<ChronoField> fields = spatialIndex.getFieldsInChunk(chunkPos.x(), chunkPos.z());
        if (fields == null || fields.isEmpty()) return;
        boolean changedAny = false;
        for (ChronoField field : fields) {
            boolean allLoaded = spatialIndex.areAllFieldChunksLoaded(level, field);
            field.clearChunkStatusDirty();
            boolean shouldPause = !allLoaded;
            if (field.isPausedUnloadedChunk() != shouldPause) {
                field.setPausedUnloadedChunk(shouldPause);
                changedAny = true;
                broadcastFieldSync(field);
            }
        }
        if (changedAny) {
            refreshCachedFlags();
        }
    }

    /** Called during CHUNK_UNLOAD while the chunk is still technically present in the chunk map. */
    public void onChunkUnloading(ChunkPos chunkPos) {
        List<ChronoField> fields = spatialIndex.getFieldsInChunk(chunkPos.x(), chunkPos.z());
        if (fields == null || fields.isEmpty()) return;
        boolean changedAny = false;
        for (ChronoField field : fields) {
            if (!field.isPausedUnloadedChunk()) {
                field.setPausedUnloadedChunk(true);
                field.markChunkStatusDirty();
                changedAny = true;
                broadcastFieldSync(field);
            }
        }
        if (changedAny) {
            refreshCachedFlags();
        }
    }

    // ---- Overlapping Field Resolution ----

    public record ResolvedFieldState(
            @Nullable ChronoField primaryField,
            TimeMode effectiveMode,
            double effectiveScale,
            int ticksToRun
    ) {
        public static final ResolvedFieldState NORMAL = new ResolvedFieldState(null, TimeMode.DILATION, 1.0, 1);
    }

    private static boolean carriesExemptPlayer(Entity vehicle, ChronoField field) {
        for (Entity passenger : vehicle.getPassengers()) {
            if (passenger instanceof Player rider
                    && (field.isPlayerExempt(rider) || (field.getMode() == TimeMode.KINETIC && !rider.isSpectator()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Resolves the effective temporal state at (x, y, z), respecting overlapping field rules,
     * player exemptions, and TargetFilterMode (for entities and blocks).
     * Pass {@code null} for block/fluid/BlockEntity queries (checks {@link ChronoField#affectsBlocks()}).
     * Fast O(1) null check when the chunk has no fields!
     */
    public ResolvedFieldState resolveAt(double x, double y, double z, @Nullable Entity subjectEntity) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(x, z);
        if (candidates == null || candidates.isEmpty()) {
            return ResolvedFieldState.NORMAL;
        }

        // Fast path for the overwhelmingly common single-field-per-chunk case (zero heap allocation!)
        int count = candidates.size();
        if (count == 1) {
            ChronoField f = candidates.get(0);
            if (!f.isOperational() || !f.contains(x, y, z)) return ResolvedFieldState.NORMAL;
            if (subjectEntity instanceof Player p) {
                // In KINETIC mode, players drive the field's clock and move at normal 1.0x speed
                if (f.getMode() == TimeMode.KINETIC || f.isPlayerExempt(p)) return ResolvedFieldState.NORMAL;
            } else if (subjectEntity != null) {
                if (!f.affectsEntity(subjectEntity)) return ResolvedFieldState.NORMAL;
                if (f.getMode() != TimeMode.ANOMALY && ModEnchantments.hasTemporalProtection(subjectEntity)) {
                    return ResolvedFieldState.NORMAL;
                }
                if (subjectEntity.isVehicle() && carriesExemptPlayer(subjectEntity, f)) return ResolvedFieldState.NORMAL;
            } else if (!f.affectsBlocks()) {
                return ResolvedFieldState.NORMAL;
            }
            if (f.getMode() == TimeMode.ANOMALY) {
                if (subjectEntity == null) return ResolvedFieldState.NORMAL;
                AnomalyChaos.AnomalyState st = AnomalyChaos.evaluate(f.getAnomalySeed(), subjectEntity.getUUID(), f.getAnomalyTick());
                return new ResolvedFieldState(f, st.mode(), st.scale(), st.ticksToRun());
            }
            return f.getResolvedState();
        }

        ChronoField first = null;
        ChronoField best = null;
        int matchCount = 0;
        double productScale = 1.0;
        double minScale = Double.POSITIVE_INFINITY;
        double maxScale = Double.NEGATIVE_INFINITY;
        ChronoField minField = null;
        ChronoField maxField = null;
        ChronoField newest = null;
        ChronoField stasisOrRewind = null;
        ChronoField anomalyField = null;

        for (int i = 0; i < count; i++) {
            ChronoField f = candidates.get(i);
            if (!f.isOperational() || !f.contains(x, y, z)) continue;
            if (subjectEntity instanceof Player p) {
                if (f.getMode() == TimeMode.KINETIC || f.isPlayerExempt(p)) continue;
            } else if (subjectEntity != null) {
                if (!f.affectsEntity(subjectEntity)) continue;
                if (f.getMode() != TimeMode.ANOMALY && ModEnchantments.hasTemporalProtection(subjectEntity)) continue;
                // A horse, boat or minecart carrying an exempt player is exempt too, or it would hold its rider still
                if (subjectEntity.isVehicle() && carriesExemptPlayer(subjectEntity, f)) continue;
            } else {
                if (!f.affectsBlocks() || f.getMode() == TimeMode.ANOMALY) continue;
            }

            if (f.getMode() == TimeMode.ANOMALY && subjectEntity != null) {
                anomalyField = f;
            }

            if (matchCount == 0) {
                first = f;
                matchCount = 1;
                continue;
            }
            if (matchCount == 1) {
                // Lazily initialize overlap accumulators from the first match only when a 2nd field overlaps!
                best = first;
                newest = first;
                double s0 = first.getEffectiveTimeScale();
                TimeMode m0 = first.getMode();
                if (m0 == TimeMode.STASIS || m0 == TimeMode.REWIND || (m0 == TimeMode.PULSE && s0 == 0.0)) {
                    stasisOrRewind = first;
                } else if (m0 == TimeMode.DILATION || m0 == TimeMode.KINETIC || m0 == TimeMode.PULSE) {
                    productScale = s0;
                }
                minScale = s0;
                minField = first;
                maxScale = s0;
                maxField = first;
            }
            matchCount++;
            if (f.getPriority() > best.getPriority()) {
                best = f;
            }
            if (f.getCreatedOrder() > newest.getCreatedOrder()) {
                newest = f;
            }
            double s = f.getEffectiveTimeScale();
            TimeMode m = f.getMode();
            if (m == TimeMode.STASIS || m == TimeMode.REWIND || (m == TimeMode.PULSE && s == 0.0)) {
                if (stasisOrRewind == null) {
                    stasisOrRewind = f;
                } else {
                    boolean fRewind = m == TimeMode.REWIND;
                    boolean curRewind = stasisOrRewind.getMode() == TimeMode.REWIND;
                    if (fRewind && !curRewind) {
                        stasisOrRewind = f;
                    } else if (fRewind == curRewind && f.getPriority() >= stasisOrRewind.getPriority()) {
                        stasisOrRewind = f;
                    }
                }
            } else if (m == TimeMode.DILATION || m == TimeMode.KINETIC || m == TimeMode.PULSE) {
                productScale *= s;
            }
            if (s < minScale || (s == minScale && f.getPriority() > minField.getPriority())) {
                minScale = s;
                minField = f;
            }
            if (s > maxScale || (s == maxScale && f.getPriority() > maxField.getPriority())) {
                maxScale = s;
                maxField = f;
            }
        }

        if (anomalyField != null) {
            AnomalyChaos.AnomalyState st = AnomalyChaos.evaluate(
                    anomalyField.getAnomalySeed(), subjectEntity.getUUID(), anomalyField.getAnomalyTick());
            return new ResolvedFieldState(anomalyField, st.mode(), st.scale(), st.ticksToRun());
        }
        if (matchCount == 0) {
            return ResolvedFieldState.NORMAL;
        }
        if (matchCount == 1) {
            return first.getResolvedState();
        }

        OverlapRule rule = ChronoFieldConfig.get().getOverlapRule();
        return switch (rule) {
            case NEWEST -> {
                double effScale = newest.getEffectiveTimeScale();
                TimeMode effMode = (newest.getMode() == TimeMode.PULSE && effScale == 0.0) ? TimeMode.STASIS : newest.getMode();
                yield new ResolvedFieldState(newest, effMode, effScale, newest.getTicksToRunThisServerTick());
            }
            case MIN_SPEED -> {
                ChronoField chosen = stasisOrRewind != null ? stasisOrRewind : minField;
                double effScale = stasisOrRewind != null ? stasisOrRewind.getEffectiveTimeScale() : minScale;
                TimeMode effMode = (chosen.getMode() == TimeMode.PULSE && effScale == 0.0) ? TimeMode.STASIS : chosen.getMode();
                int ticks = effScale <= 0.0 ? 0 : chosen.getTicksToRunThisServerTick();
                yield new ResolvedFieldState(chosen, effMode, effScale, ticks);
            }
            case MAX_SPEED -> {
                TimeMode effMode = (maxField.getMode() == TimeMode.PULSE && maxScale == 0.0) ? TimeMode.STASIS : maxField.getMode();
                yield new ResolvedFieldState(maxField, effMode, maxScale, maxField.getTicksToRunThisServerTick());
            }
            case PRIORITY_MULTIPLICATIVE -> {
                // Stasis (0x) and Rewind always override Dilation acceleration!
                if (stasisOrRewind != null) {
                    double effScale = stasisOrRewind.getEffectiveTimeScale();
                    TimeMode effMode = (stasisOrRewind.getMode() == TimeMode.PULSE && effScale == 0.0)
                            ? TimeMode.STASIS : stasisOrRewind.getMode();
                    yield new ResolvedFieldState(stasisOrRewind, effMode, effScale, 0);
                }
                ChronoFieldConfig cfg = ChronoFieldConfig.get();
                double clamped = Math.max(cfg.minTimeScale, Math.min(cfg.maxTimeScale, productScale));
                int ticks;
                if (Math.abs(clamped - best.getEffectiveTimeScale()) < 1e-6) {
                    ticks = best.getTicksToRunThisServerTick();
                } else {
                    long phase = level.getGameTime() & 0xFFFFL;
                    ticks = Math.clamp((int) (Math.floor((phase + 1) * clamped) - Math.floor(phase * clamped)), 0, 4);
                }
                yield new ResolvedFieldState(best, best.getMode(), clamped, ticks);
            }
        };
    }

    public ResolvedFieldState resolveAtBlock(BlockPos pos) {
        return resolveAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, null);
    }

    public boolean isLoopVirtualAt(BlockPos pos) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(pos);
        if (candidates == null || candidates.isEmpty()) return false;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (f.isOperational()
                    && f.getMode() == TimeMode.LOOP
                    && f.getLoopRecorder().isVirtualAt(pos)
                    && f.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a block placed here would be lost: a playing loop is going to overwrite it. */
    public boolean isOverwrittenByLoop(BlockPos pos) {
        return anyLoopAt(pos, loop -> loop.isOverwrittenByPlayback(pos));
    }

    public boolean isOverdubbedAt(BlockPos pos) {
        return anyLoopAt(pos, LoopRecorder::isOverdubbing);
    }

    private boolean anyLoopAt(BlockPos pos, Predicate<LoopRecorder> test) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(pos);
        if (candidates == null || candidates.isEmpty()) return false;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (f.isOperational() && f.getMode() == TimeMode.LOOP && f.contains(pos) && test.test(f.getLoopRecorder())) {
                return true;
            }
        }
        return false;
    }

    public boolean isInEphemeralLoopAt(double x, double y, double z) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(x, z);
        if (candidates == null || candidates.isEmpty()) return false;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (f.isOperational()
                    && f.getMode() == TimeMode.LOOP
                    && f.getLoopRecorder().isEphemeralActive()
                    && f.contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }

    // ---- Server Tick Lifecycle ----

    /**
     * Pure multiplayer Kinetic mode formula:
     * - 0 players inside -> 0.05x (waiting room)
     * - 1 player inside  -> 0.05x..peakScale linearly by normalized speed
     * - 2+ players       -> 70% max player speed + 30% average player speed so an AFK/camping player
     *                       can never freeze an active opponent, yet standing still noticeably slows the duel.
     */
    public static double computeKineticTargetScale(List<Double> playerDisplacements, double peakScale) {
        double safePeak = Math.max(0.5, peakScale);
        if (playerDisplacements.isEmpty()) return 0.05;
        double maxNorm = 0.0;
        double sumNorm = 0.0;
        for (int i = 0; i < playerDisplacements.size(); i++) {
            double d = playerDisplacements.get(i);
            double norm = Math.clamp((d - 0.015) / 0.265, 0.0, 1.0);
            if (norm > maxNorm) maxNorm = norm;
            sumNorm += norm;
        }
        double combined = playerDisplacements.size() == 1
                ? maxNorm
                : (0.70 * maxNorm + 0.30 * (sumNorm / playerDisplacements.size()));
        return 0.05 + combined * (safePeak - 0.05);
    }

    private void updateKineticFields() {
        if (!hasOperationalKinetic) {
            if (!lastPlayerPos.isEmpty()) lastPlayerPos.clear();
            return;
        }
        List<ServerPlayer> players = level.players();
        int n = players.size();
        double[] speeds = new double[n];
        for (int i = 0; i < n; i++) {
            ServerPlayer p = players.get(i);
            Vec3 now = p.position();
            Vec3 prev = lastPlayerPos.put(p.getUUID(), now);
            speeds[i] = prev != null ? now.distanceTo(prev) : 0.0;
        }
        if (lastPlayerPos.size() > n) {
            lastPlayerPos.keySet().removeIf(uuid -> {
                ServerPlayer sp = level.getServer().getPlayerList().getPlayer(uuid);
                return sp == null || sp.level() != level;
            });
        }
        for (ChronoField field : savedData.getFieldsMap().values()) {
            if (field.getMode() != TimeMode.KINETIC || !field.isOperational()) continue;
            int count = 0;
            double maxNorm = 0.0;
            double sumNorm = 0.0;
            for (int i = 0; i < n; i++) {
                ServerPlayer p = players.get(i);
                if (p.isSpectator() || !p.isAlive()) continue;
                if (field.contains(p.getX(), p.getY() + p.getBbHeight() * 0.5, p.getZ())) {
                    double norm = Math.clamp((speeds[i] - 0.015) / 0.265, 0.0, 1.0);
                    if (norm > maxNorm) maxNorm = norm;
                    sumNorm += norm;
                    count++;
                }
            }
            double safePeak = Math.max(0.5, field.computeDesiredKineticPeakScale());
            double target = count == 0
                    ? 0.05
                    : 0.05 + (count == 1 ? maxNorm : (0.70 * maxNorm + 0.30 * (sumNorm / count))) * (safePeak - 0.05);
            field.updateKineticScale(target);
        }
    }

    public void onStartServerTick() {
        long gameTime = level.getGameTime();
        updateKineticFields();

        // Decrement single-entity local stasis timers
        if (!singleEntityStasis.isEmpty()) {
            Iterator<Map.Entry<UUID, Integer>> it = singleEntityStasis.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, Integer> entry = it.next();
                int next = entry.getValue() - 1;
                if (next <= 0) {
                    UUID id = entry.getKey();
                    it.remove();
                    endLocalStasis(id);
                } else {
                    entry.setValue(next);
                    if (next % 20 == 0) {
                        Entity e = level.getEntity(entry.getKey());
                        if (e != null) broadcastEntityStasis(e, next);
                    }
                }
            }
        }

        // Advance & prune per-entity dilation overrides (Time Siphon)
        if (!entityDilations.isEmpty()) {
            Iterator<Map.Entry<UUID, EntityDilation>> it = entityDilations.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, EntityDilation> entry = it.next();
                EntityDilation ed = entry.getValue();
                ed.remainingTicks--;
                if (ed.remainingTicks <= 0) {
                    UUID id = entry.getKey();
                    it.remove();
                    Entity e = level.getEntity(id);
                    if (e instanceof ServerPlayer sp) {
                        TemporalTickScheduler.clearPlayerAccelerationAttributes(sp);
                    }
                    if (e != null) {
                        broadcastEntityTimeOverride(e, 1.0f, 0);
                    }
                    continue;
                }
                ed.advance();
                if (ed.remainingTicks % 20 == 0) {
                    Entity e = level.getEntity(entry.getKey());
                    if (e != null) broadcastEntityTimeOverride(e, (float) ed.scale, ed.remainingTicks);
                }
            }
        }
        if (!syncedImmuneMobs.isEmpty() && (gameTime % 40L == 0L)) {
            int now = level.getServer().getTickCount();
            syncedImmuneMobs.entrySet().removeIf(entry -> (now - entry.getValue()) > 40);
        }

        // Update Chrono-Links, check chunk loaded safety (only when dirty or every 40t), advance accumulators
        boolean periodicChunkVerify = (++chunkVerifyTickCounter >= 40);
        if (periodicChunkVerify) chunkVerifyTickCounter = 0;

        boolean stasis = false;
        boolean recording = false;
        for (ChronoField field : savedData.getFieldsMap().values()) {
            String linkedId = field.getLinkedRedstoneFieldId();
            if (linkedId != null && !field.isSuppressedByRift()) {
                field.setRedstoneOverridePower(resolveChainAnalogPower(linkedId));
            }
            if (periodicChunkVerify || field.isChunkStatusDirty()) {
                field.setPausedUnloadedChunk(!spatialIndex.areAllFieldChunksLoaded(level, field));
                field.clearChunkStatusDirty();
            }
            if (field.isOperational() && field.advanceExpansion()) {
                if (spatialIndex.indexField(field)) {
                    field.markChunkStatusDirty();
                }
            }
            boolean pulseFlipped = false;
            boolean pulseWasStasis = false;
            if (field.isOperational() && field.getMode() == TimeMode.PULSE) {
                pulseWasStasis = field.getEffectiveTimeScale() == 0.0;
                pulseFlipped = field.updatePulsePhase(gameTime);
            }
            field.advanceTickAccumulator();
            if (pulseFlipped) {
                if (pulseWasStasis && field.getEffectiveTimeScale() > 0.0) {
                    for (Entity e : level.getEntities((Entity) null, field.getBoundingBox().inflate(1.5),
                            ent -> phaseShiftPhysics.isTracked(ent.getUUID()))) {
                        if (isEntityInLocalStasis(e.getUUID())) continue;
                        ResolvedFieldState remaining = resolveAt(e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ(), e);
                        if (remaining.effectiveMode() != TimeMode.REWIND) {
                            phaseShiftPhysics.updateBoundaryState(e, remaining.effectiveScale(), remaining.primaryField() != null);
                        }
                    }
                    for (ServerPlayer sp : level.players()) {
                        if (field.contains(sp.getX(), sp.getY() + sp.getBbHeight() * 0.5, sp.getZ())) {
                            ResolvedFieldState remaining = resolveAt(sp.getX(), sp.getY() + sp.getBbHeight() * 0.5, sp.getZ(), sp);
                            EntityDilation linked = linkedTimes.get(sp.getUUID());
                            if (remaining.effectiveMode() != TimeMode.STASIS && (linked == null || linked.scale != 0.0)) {
                                releaseStasisPlayer(sp.getUUID());
                            }
                        }
                    }
                }
                level.playSound(null, field.getCenter().x, field.getCenter().y, field.getCenter().z,
                        net.minecraft.sounds.SoundEvents.NOTE_BLOCK_HAT.value(),
                        net.minecraft.sounds.SoundSource.BLOCKS, 0.45f,
                        field.isPulseInPhaseB() ? 1.45f : 0.85f);
                broadcastFieldSync(field);
            }

            if (field.getMode() == TimeMode.ANOMALY && field.isOperational()) {
                double pulsed = AnomalyChaos.computePulsedRadius(
                        field.getAnomalySeed(), field.getAnomalyBaseRadius(), field.getAnomalyTick());
                if (Math.abs(pulsed - field.getRadius()) > 0.02) {
                    field.setSphereBounds(field.getCenter(), pulsed);
                    if (spatialIndex.indexField(field)) {
                        field.markChunkStatusDirty();
                    }
                }
            }

            if (!field.isTemporary()) {
                recording = true;
            }
            if (field.isOperational()) {
                if (field.hasStasisPhase() || field.getMode() == TimeMode.ANOMALY) {
                    stasis = true;
                }
                if (field.getMode() != TimeMode.REWIND && field.getMode() != TimeMode.ANOMALY && !field.isTemporary()) {
                    field.getCausalityRecorder().beginTick(level, field, gameTime);
                }
            } else if (field.getCausalityRecorder().hasHeldRewoundEntities()) {
                field.getCausalityRecorder().releaseRewoundEntities(level);
            }
        }
        setOperationalStasis(stasis);
        this.hasRecordingFields = recording;

        // Mounted players bypass ServerLevel#tickNonPassenger, so evaluate their stasis/acceleration here
        if (hasAnyActiveEffect() && !level.players().isEmpty()) {
            for (ServerPlayer sp : level.players()) {
                if (sp.isPassenger()) {
                    TemporalTickScheduler.evaluateEntityTick(level, sp);
                }
            }
        }
    }

    public void onEndServerTick() {
        List<String> expiredTemporaryIds = null;
        for (ChronoField field : savedData.getFieldsMap().values()) {
            if (field.isTemporary() && field.tickTemporaryLifetime()) {
                if (expiredTemporaryIds == null) expiredTemporaryIds = new ArrayList<>(2);
                expiredTemporaryIds.add(field.getId());
                continue;
            }
            // A loop that can no longer run must give the real world back before the player can harvest the fake one
            LoopRecorder loop = field.getLoopRecorder();
            if (loop.getState() != LoopRecorder.State.IDLE && !field.isPausedUnloadedChunk()
                    && (field.getMode() != TimeMode.LOOP || (!field.isOperational() && loop.isEphemeralActive()))) {
                loop.stop(level);
                broadcastFieldSync(field);
            } else if (loop.isWorkerMode() && !field.isOperational() && loop.getState() != LoopRecorder.State.IDLE) {
                loop.pauseEchoes(level);
            }
            if (field.getMode() == TimeMode.LOOP && field.isOperational()) {
                loop.resumeIfNeeded(level, field);
            }
            loop.restorePending(level);
            if (loop.consumeUnsaved()) savedData.setDirty();
            if (!field.isOperational()) {
                if (field.getCausalityRecorder().hasHeldRewoundEntities()) {
                    field.getCausalityRecorder().releaseRewoundEntities(level);
                }
                continue;
            }

            if (field.getMode() == TimeMode.REWIND) {
                int steps = field.consumeRewindSteps();
                for (int s = 0; s < steps; s++) {
                    boolean isLastStep = (s == steps - 1);
                    TickSnapshot restored = field.getCausalityRecorder().stepRewind(level, field, isLastStep);
                    if (restored == null) {
                        // Buffer exhausted: cleanly release rewound entities & restore post-rewind mode
                        field.getCausalityRecorder().releaseRewoundEntities(level);
                        field.finishRewind();
                        refreshCachedFlags();
                        broadcastFieldSync(field);
                        break;
                    }
                    emitRewindFx(field, restored);
                }
                if (field.getRewindRemainingTicks() <= 0 && field.getMode() == TimeMode.REWIND) {
                    field.getCausalityRecorder().releaseRewoundEntities(level);
                    field.finishRewind();
                    refreshCachedFlags();
                    broadcastFieldSync(field);
                }
            } else if (!field.isTemporary()) {
                // Commit forward causality snapshot for potential future Rewind (skipped for temporary orbs)
                field.getCausalityRecorder().finishTick(field);
            }

            if (field.getMode() == TimeMode.LOOP) {
                field.getLoopRecorder().tick(level, field);
            }

            // Optional Auto-Rewind on Explosion countdown
            int autoRewindHistory = field.tickAutoRewind(level.getGameTime());
            if (autoRewindHistory > 0) {
                double speed = field.getRewindSpeed();
                int durationTicks = Math.max(1, (int) Math.ceil(autoRewindHistory / Math.abs(speed)));
                field.startRewind(durationTicks, speed);
                refreshCachedFlags();
                broadcastFieldSync(field);
                propagateChainRewind(field, durationTicks, speed);
                notifyNearbyPlayers(field.getCenter(), field.getRadius() + 24.0,
                        Component.translatable("message.chronofield.auto_rewind_triggered", field.getId()));
            }
        }

        if (expiredTemporaryIds != null) {
            for (String expiredId : expiredTemporaryIds) {
                removeField(expiredId);
            }
        }

        frozenExplosions.tick(this, level);
        phaseShiftPhysics.tickCleanup(level);

        // Resync accumulator / telemetry / loop progress tightly (every 2 ticks) to prevent slow-mo drift
        syncTickCounter++;
        if (syncTickCounter >= 2) {
            syncTickCounter = 0;
            Collection<ChronoField> allFields = savedData.getFieldsMap().values();
            if (!allFields.isEmpty() && !level.players().isEmpty()) {
                Map<String, Integer> followerCounts = null;
                for (ChronoField field : allFields) {
                    String linked = field.getLinkedRedstoneFieldId();
                    if (linked != null) {
                        if (followerCounts == null) followerCounts = new HashMap<>(4);
                        followerCounts.merge(linked, 1, Integer::sum);
                    }
                }
                // A field that looks the same as last time is not sent again: most anchors sit unchanged for hours.
                // Every SYNC_REFRESH_ROUNDS rounds all of them go out anyway, for the tick-time telemetry.
                boolean refresh = ++syncRoundsSinceRefresh >= SYNC_REFRESH_ROUNDS;
                if (refresh) syncRoundsSinceRefresh = 0;
                int activeRifts = countActiveRifts();
                for (ChronoField field : allFields) {
                    double leaveDist = field.getRadius() + 160.0;
                    double leaveDistSq = leaveDist * leaveDist;
                    boolean anyNear = false;
                    Vec3 center = field.getCenter();
                    for (ServerPlayer player : level.players()) {
                        if (player.position().distanceToSqr(center) <= leaveDistSq) {
                            anyNear = true;
                            break;
                        }
                    }
                    if (!anyNear) {
                        Map<UUID, Boolean> synced = syncedPlayersByField.get(field.getId());
                        if (synced != null && !synced.isEmpty()) {
                            FieldRemovePayload removePayload = new FieldRemovePayload(level.dimension(), field.getId());
                            for (UUID uuid : synced.keySet()) {
                                ServerPlayer p = level.getServer().getPlayerList().getPlayer(uuid);
                                if (p != null && p.level() == level) {
                                    ModNetworking.sendToPlayer(p, removePayload);
                                }
                            }
                            synced.clear();
                        }
                        continue;
                    }
                    int followers = followerCounts != null ? followerCounts.getOrDefault(field.getId(), 0) : 0;
                    TemporalRiftSpawner.RiftForecast forecast = field.getAnchorPos() != null
                            ? TemporalRiftSpawner.evaluateForecast(level, field, activeRifts)
                            : TemporalRiftSpawner.RiftForecast.NONE;
                    byte riftReason = forecast.reason();
                    // Running slow or fractional Dilation keeps the tight resync: clients step its tick
                    // accumulator themselves and would drift. At 1x, 2x, 3x... the accumulator stays at zero.
                    double scale = field.getEffectiveTimeScale();
                    boolean clientsStepIt = field.isOperational() && (
                            ((field.getMode() == TimeMode.DILATION || field.getMode() == TimeMode.PULSE)
                                    && Math.abs(scale - Math.rint(scale)) > 1.0E-6)
                            || field.getMode() == TimeMode.ANOMALY
                            || field.getMode() == TimeMode.KINETIC
                            || field.isExpanding());
                    long[] prevSig = lastSyncSignature.get(field.getId());
                    boolean sigChanged = updateSyncSignature(field, followers, riftReason, prevSig);
                    if (prevSig == null) {
                        prevSig = new long[2];
                        computeSyncSignature(field, followers, riftReason, prevSig);
                        lastSyncSignature.put(field.getId(), prevSig);
                        sigChanged = true;
                    }
                    if (refresh || clientsStepIt || sigChanged) {
                        broadcastFieldSync(field, followers, forecast);
                    } else {
                        syncNewlyEnteredOrChangedPlayers(field, followers, forecast);
                    }
                }
                if (lastSyncSignature.size() > allFields.size()) {
                    lastSyncSignature.keySet().retainAll(savedData.getFieldsMap().keySet());
                }
                if (syncedPlayersByField.size() > allFields.size()) {
                    syncedPlayersByField.keySet().retainAll(savedData.getFieldsMap().keySet());
                }
            }
        }
    }

    /**
     * Zero-allocation 128-bit fingerprint of everything a client sees of a field, except per-tick telemetry:
     * tick time, flux noise below one unit, and rewind history only to the second.
     * Per-player range entry and exemption changes are tracked separately in {@link #syncedPlayersByField}.
     */
    private int countActiveRifts() {
        int count = 0;
        for (ChronoField field : savedData.getFieldsMap().values()) {
            if (field.getMode() == TimeMode.ANOMALY) {
                count++;
            }
        }
        return count;
    }

    private boolean updateSyncSignature(ChronoField field, int followers, byte riftReason, @Nullable long[] prev) {
        if (prev == null) return true;
        long old0 = prev[0];
        long old1 = prev[1];
        computeSyncSignature(field, followers, riftReason, prev);
        return prev[0] != old0 || prev[1] != old1;
    }

    private static void computeSyncSignature(ChronoField field, int followers, byte riftReason, long[] out) {
        LoopRecorder loop = field.getLoopRecorder();
        Vec3 c = field.getCenter();
        AABB b = field.getBoundingBox();
        long h1 = 0x9E3779B97F4A7C15L;
        long h2 = 0xBF58476D1CE4E5B9L;
        h1 = mix64(h1, Double.doubleToLongBits(c.x));          h2 = mix64b(h2, Double.doubleToLongBits(c.x));
        h1 = mix64(h1, Double.doubleToLongBits(c.y));          h2 = mix64b(h2, Double.doubleToLongBits(c.y));
        h1 = mix64(h1, Double.doubleToLongBits(c.z));          h2 = mix64b(h2, Double.doubleToLongBits(c.z));
        h1 = mix64(h1, Double.doubleToLongBits(field.getRadius())); h2 = mix64b(h2, Double.doubleToLongBits(field.getRadius()));
        h1 = mix64(h1, Double.doubleToLongBits(field.getAnomalyBaseRadius())); h2 = mix64b(h2, Double.doubleToLongBits(field.getAnomalyBaseRadius()));
        h1 = mix64(h1, Double.doubleToLongBits(b.minX));       h2 = mix64b(h2, Double.doubleToLongBits(b.minX));
        h1 = mix64(h1, Double.doubleToLongBits(b.minY));       h2 = mix64b(h2, Double.doubleToLongBits(b.minY));
        h1 = mix64(h1, Double.doubleToLongBits(b.minZ));       h2 = mix64b(h2, Double.doubleToLongBits(b.minZ));
        h1 = mix64(h1, Double.doubleToLongBits(b.maxX));       h2 = mix64b(h2, Double.doubleToLongBits(b.maxX));
        h1 = mix64(h1, Double.doubleToLongBits(b.maxY));       h2 = mix64b(h2, Double.doubleToLongBits(b.maxY));
        h1 = mix64(h1, Double.doubleToLongBits(b.maxZ));       h2 = mix64b(h2, Double.doubleToLongBits(b.maxZ));
        h1 = mix64(h1, Double.doubleToLongBits(field.getConfiguredTimeScale())); h2 = mix64b(h2, Double.doubleToLongBits(field.getConfiguredTimeScale()));
        h1 = mix64(h1, Double.doubleToLongBits(field.getEffectiveTimeScale()));  h2 = mix64b(h2, Double.doubleToLongBits(field.getEffectiveTimeScale()));
        h1 = mix64(h1, Double.doubleToLongBits(field.getTickAccumulator()));     h2 = mix64b(h2, Double.doubleToLongBits(field.getTickAccumulator()));
        h1 = mix64(h1, Double.doubleToLongBits(field.getRewindSpeed()));         h2 = mix64b(h2, Double.doubleToLongBits(field.getRewindSpeed()));
        h1 = mix64(h1, Math.round(field.getLastReportedFlux()));                 h2 = mix64b(h2, Math.round(field.getLastReportedFlux()));
        h1 = mix64(h1, Math.round(field.getLastReportedMaxFlux()));              h2 = mix64b(h2, Math.round(field.getLastReportedMaxFlux()));
        long packedFlags = (field.getShape().ordinal() & 7L)
                | ((field.getMode().ordinal() & 7L) << 3)
                | ((field.getExemptionMode().ordinal() & 7L) << 6)
                | ((field.getVisibility().ordinal() & 7L) << 9)
                | ((field.getFilterMode().ordinal() & 7L) << 12)
                | ((loop.getState().ordinal() & 7L) << 15)
                | (field.isActive() ? (1L << 18) : 0L)
                | (field.isPausedUnloadedChunk() ? (1L << 19) : 0L)
                | (field.isStarvedOfFlux() ? (1L << 20) : 0L)
                | (field.isOverloaded() ? (1L << 21) : 0L)
                | (field.isAutoRewindOnExplosion() ? (1L << 22) : 0L)
                | (field.isCreativeMode() ? (1L << 23) : 0L)
                | (field.getCausalityRecorder().recordedTickCount() > 0 ? (1L << 24) : 0L)
                | (field.isSuppressedByRift() ? (1L << 25) : 0L)
                | (field.getAnchorPos() != null ? (1L << 26) : 0L)
                | (field.isStructurePowered() ? (1L << 27) : 0L)
                | (((long) field.getRewindsSinceChronophage() & 0xFL) << 28)
                | ((long) Float.floatToIntBits(loop.getProgress()) << 32);
        h1 = mix64(h1, packedFlags);                           h2 = mix64b(h2, packedFlags);
        long packedRift = (riftReason & 0xFFL);
        h1 = mix64(h1, packedRift);                            h2 = mix64b(h2, packedRift);
        long packedInts1 = ((long) field.getMaxRewindTicks() << 32)
                | (field.getRewindRemainingTicks() & 0xFFFFFFFFL);
        h1 = mix64(h1, packedInts1);                           h2 = mix64b(h2, packedInts1);
        long packedInts2 = ((long) field.getPriority() << 32)
                | (followers & 0xFFFFFFFFL);
        h1 = mix64(h1, packedInts2);                           h2 = mix64b(h2, packedInts2);
        long packedInts3 = ((long) loop.getRecordedLayerCount() << 48)
                | ((long) (loop.getMaxLayers() & 0xFFFF) << 32)
                | (field.getFilteredEntityTypes().size() & 0xFFFFL);
        h1 = mix64(h1, packedInts3);                           h2 = mix64b(h2, packedInts3);
        int filterHash = field.getFilteredEntityTypes().hashCode();
        String linked = field.getLinkedRedstoneFieldId();
        int linkedHash = linked != null ? linked.hashCode() : 0;
        long packedHashes = ((long) filterHash << 32) | (linkedHash & 0xFFFFFFFFL);
        h1 = mix64(h1, packedHashes);                          h2 = mix64b(h2, packedHashes);
        h1 = mix64(h1, Double.doubleToLongBits(field.getPulseScaleA())); h2 = mix64b(h2, Double.doubleToLongBits(field.getPulseScaleB()));
        long packedExtra = ((long) field.getPulseIntervalTicks() << 32)
                | ((long) field.getExpandDurationTicks() << 16)
                | (field.isPulseInPhaseB() ? 1L : 0L)
                | (field.isEntityOnly() ? 2L : 0L);
        h1 = mix64(h1, packedExtra);                           h2 = mix64b(h2, packedExtra);
        out[0] = h1;
        out[1] = h2;
    }

    private static long mix64(long h, long v) {
        h ^= v;
        h *= 0x9E3779B97F4A7C15L;
        return h ^ (h >>> 31);
    }

    private static long mix64b(long h, long v) {
        h ^= Long.rotateLeft(v, 19);
        h *= 0x94D049BB133111EBL;
        return h ^ (h >>> 29);
    }

    public long getFieldSyncPacketsSent() {
        return fieldSyncPacketsSent;
    }

    private void emitRewindFx(ChronoField field, TickSnapshot restored) {
        if (restored.worldEvents().isEmpty() && restored.blockDeltas().isEmpty()) return;
        Vec3 fxPos = field.getCenter();
        if (!restored.worldEvents().isEmpty()) {
            WorldEventDelta ev = restored.worldEvents().getFirst();
            fxPos = Vec3.atCenterOf(ev.pos());
        } else if (!restored.blockDeltas().isEmpty()) {
            fxPos = Vec3.atCenterOf(restored.blockDeltas().getFirst().pos());
        }
        RewindEffectPayload payload = new RewindEffectPayload(
                field.getId(), fxPos.x, fxPos.y, fxPos.z,
                Math.min(24, Math.max(4, restored.blockDeltas().size() * 2 + restored.entityFrames().size()))
        );
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(fxPos) <= 128.0 * 128.0) {
                ModNetworking.sendToPlayer(player, payload);
            }
        }
    }

    private int resolveChainAnalogPower(String sourceId) {
        ChronoField first = savedData.getFieldsMap().get(sourceId);
        if (first == null) return -1;
        if (first.getAnchorPos() != null && level.isLoaded(first.getAnchorPos())) {
            BlockEntity be = level.getBlockEntity(first.getAnchorPos());
            if (be instanceof ChronoAnchorBlockEntity anchor
                    && anchor.getRedstoneMode() == ChronoAnchorBlockEntity.REDSTONE_ANALOG_SPEED) {
                return level.getBestNeighborSignal(first.getAnchorPos());
            }
        }
        String nextId = first.getLinkedRedstoneFieldId();
        if (nextId == null) return -1;

        Set<String> visited = new HashSet<>(4);
        visited.add(sourceId);
        String currentId = nextId;
        while (currentId != null && visited.add(currentId)) {
            ChronoField source = savedData.getFieldsMap().get(currentId);
            if (source == null) return -1;
            if (source.getAnchorPos() != null && level.isLoaded(source.getAnchorPos())) {
                BlockEntity be = level.getBlockEntity(source.getAnchorPos());
                if (be instanceof ChronoAnchorBlockEntity anchor
                        && anchor.getRedstoneMode() == ChronoAnchorBlockEntity.REDSTONE_ANALOG_SPEED) {
                    return level.getBestNeighborSignal(source.getAnchorPos());
                }
            }
            currentId = source.getLinkedRedstoneFieldId();
        }
        return -1;
    }

    private void notifyNearbyPlayers(Vec3 pos, double range, Component message) {
        double rangeSq = range * range;
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(pos) <= rangeSq) {
                player.sendOverlayMessage(message);
            }
        }
    }

    // ---- Multiplayer Networking Sync ----

    public void syncAllToPlayer(ServerPlayer player) {
        ResourceKey<Level> dim = level.dimension();
        Collection<ChronoField> allFields = savedData.getFieldsMap().values();
        Map<String, Integer> followerCounts = null;
        for (ChronoField f : allFields) {
            String linked = f.getLinkedRedstoneFieldId();
            if (linked != null) {
                if (followerCounts == null) followerCounts = new HashMap<>(4);
                followerCounts.merge(linked, 1, Integer::sum);
            }
        }
        int activeRifts = countActiveRifts();
        for (ChronoField field : allFields) {
            double maxDist = field.getRadius() + 128.0;
            if (player.position().distanceToSqr(field.getCenter()) > maxDist * maxDist) continue;
            boolean exempt = field.isPlayerFieldExempt(player);
            TemporalRiftSpawner.RiftForecast forecast = field.getAnchorPos() != null
                    ? TemporalRiftSpawner.evaluateForecast(level, field, activeRifts)
                    : TemporalRiftSpawner.RiftForecast.NONE;
            int followers = followerCounts != null ? followerCounts.getOrDefault(field.getId(), 0) : 0;
            ModNetworking.sendToPlayer(player, FieldSyncPayload.fromField(
                    dim, field, exempt, followers, forecast));
            syncedPlayersByField.computeIfAbsent(field.getId(), k -> new HashMap<>()).put(player.getUUID(), exempt);
        }
        if (!singleEntityStasis.isEmpty()) {
            double maxDistSq = 128.0 * 128.0;
            for (Map.Entry<UUID, Integer> entry : singleEntityStasis.entrySet()) {
                int remaining = entry.getValue();
                if (remaining <= 0) continue;
                Entity entity = level.getEntity(entry.getKey());
                if (entity != null && player.position().distanceToSqr(entity.position()) <= maxDistSq) {
                    ModNetworking.sendToPlayer(player, new EntityStasisSyncPayload(entity.getId(), remaining));
                }
            }
        }
        if (!linkedTimes.isEmpty()) {
            double maxDistSq = 128.0 * 128.0;
            for (Map.Entry<UUID, EntityDilation> entry : linkedTimes.entrySet()) {
                EntityDilation linked = entry.getValue();
                Entity entity = level.getEntity(entry.getKey());
                if (entity != null && (entity == player || player.position().distanceToSqr(entity.position()) <= maxDistSq)) {
                    ModNetworking.sendToPlayer(player, new EntityTimeOverridePayload(entity.getId(), (float) linked.scale, linked.remainingTicks, true));
                }
            }
        }
        if (!entityDilations.isEmpty()) {
            double maxDistSq = 128.0 * 128.0;
            for (Map.Entry<UUID, EntityDilation> entry : entityDilations.entrySet()) {
                EntityDilation ed = entry.getValue();
                if (ed.remainingTicks <= 0) continue;
                Entity entity = level.getEntity(entry.getKey());
                if (entity != null && (entity == player || player.position().distanceToSqr(entity.position()) <= maxDistSq)) {
                    ModNetworking.sendToPlayer(player, new EntityTimeOverridePayload(entity.getId(), (float) ed.scale, ed.remainingTicks, false));
                }
            }
        }
    }

    public void broadcastFieldSync(ChronoField field) {
        if (level.players().isEmpty()) return;
        TemporalRiftSpawner.RiftForecast forecast = field.getAnchorPos() != null
                ? TemporalRiftSpawner.evaluateForecast(level, field, countActiveRifts())
                : TemporalRiftSpawner.RiftForecast.NONE;
        broadcastFieldSync(field, countLinkedFollowers(field.getId()), forecast);
    }

    private void broadcastFieldSync(ChronoField field, int followers, TemporalRiftSpawner.RiftForecast forecast) {
        ResourceKey<Level> dim = level.dimension();
        Vec3 center = field.getCenter();
        double enterDist = field.getRadius() + 128.0;
        double enterDistSq = enterDist * enterDist;
        double leaveDist = field.getRadius() + 160.0;
        double leaveDistSq = leaveDist * leaveDist;
        Map<UUID, Boolean> synced = syncedPlayersByField.computeIfAbsent(field.getId(), k -> new HashMap<>(4));
        FieldSyncPayload exemptPayload = null;
        FieldSyncPayload nonExemptPayload = null;
        FieldRemovePayload removePayload = null;
        for (ServerPlayer player : level.players()) {
            double distSq = player.position().distanceToSqr(center);
            UUID pid = player.getUUID();
            boolean inSyncRange = distSq <= enterDistSq || (distSq <= leaveDistSq && synced.containsKey(pid));
            if (inSyncRange) {
                boolean exempt = field.isPlayerFieldExempt(player);
                FieldSyncPayload payload;
                if (exempt) {
                    if (exemptPayload == null) exemptPayload = FieldSyncPayload.fromField(dim, field, true, followers, forecast);
                    payload = exemptPayload;
                } else {
                    if (nonExemptPayload == null) nonExemptPayload = FieldSyncPayload.fromField(dim, field, false, followers, forecast);
                    payload = nonExemptPayload;
                }
                ModNetworking.sendToPlayer(player, payload);
                synced.put(pid, exempt);
                fieldSyncPacketsSent++;
            } else if (distSq > leaveDistSq && synced.remove(pid) != null) {
                if (removePayload == null) removePayload = new FieldRemovePayload(dim, field.getId());
                ModNetworking.sendToPlayer(player, removePayload);
            }
        }
        if (synced.size() > level.players().size()) {
            synced.keySet().removeIf(uuid -> {
                ServerPlayer p = level.getServer().getPlayerList().getPlayer(uuid);
                return p == null || p.level() != level;
            });
        }
    }

    /**
     * Sends an idle field only to players who newly entered its sync range or whose exemption
     * status changed (e.g. toggling Spectator mode), avoiding redundant broadcasts to other players.
     */
    private void syncNewlyEnteredOrChangedPlayers(ChronoField field, int followers, TemporalRiftSpawner.RiftForecast forecast) {
        Map<UUID, Boolean> synced = syncedPlayersByField.computeIfAbsent(field.getId(), k -> new HashMap<>(4));
        ResourceKey<Level> dim = level.dimension();
        Vec3 center = field.getCenter();
        double enterDist = field.getRadius() + 128.0;
        double enterDistSq = enterDist * enterDist;
        double leaveDist = field.getRadius() + 160.0;
        double leaveDistSq = leaveDist * leaveDist;

        for (ServerPlayer player : level.players()) {
            double distSq = player.position().distanceToSqr(center);
            if (distSq <= enterDistSq) {
                boolean exempt = field.isPlayerFieldExempt(player);
                Boolean prev = synced.get(player.getUUID());
                if (prev == null || prev != exempt) {
                    ModNetworking.sendToPlayer(player, FieldSyncPayload.fromField(dim, field, exempt, followers, forecast));
                    synced.put(player.getUUID(), exempt);
                    fieldSyncPacketsSent++;
                }
            } else if (distSq > leaveDistSq) {
                if (synced.remove(player.getUUID()) != null) {
                    ModNetworking.sendToPlayer(player, new FieldRemovePayload(dim, field.getId()));
                }
            }
        }
        if (synced.size() > level.players().size()) {
            synced.keySet().removeIf(uuid -> {
                ServerPlayer p = level.getServer().getPlayerList().getPlayer(uuid);
                return p == null || p.level() != level;
            });
        }
    }

    public void broadcastFieldRemove(String fieldId) {
        FieldRemovePayload payload = new FieldRemovePayload(level.dimension(), fieldId);
        Map<UUID, Boolean> synced = syncedPlayersByField.remove(fieldId);
        if (synced == null || synced.isEmpty()) return;
        for (UUID uuid : synced.keySet()) {
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(uuid);
            if (player != null && player.level() == level) {
                ModNetworking.sendToPlayer(player, payload);
            }
        }
    }
}
