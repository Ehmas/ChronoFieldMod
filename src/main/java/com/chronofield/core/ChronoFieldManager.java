package com.chronofield.core;

import java.util.function.Predicate;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.causality.TickSnapshot;
import com.chronofield.causality.WorldEventDelta;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.loop.LoopRecorder;
import com.chronofield.network.EntityStasisSyncPayload;
import com.chronofield.network.FieldRemovePayload;
import com.chronofield.network.FieldSyncPayload;
import com.chronofield.network.ModNetworking;
import com.chronofield.network.RewindEffectPayload;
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
    private static final Map<ServerLevel, ChronoFieldManager> MANAGERS = new WeakHashMap<>();
    /** Whether any level has an operational Stasis field: lets hot paths skip the manager lookup. */
    private static volatile boolean anyOperationalStasis = false;

    private final ServerLevel level;
    private final ChronoFieldSavedData savedData;
    private final ChunkFieldIndex spatialIndex = new ChunkFieldIndex();
    private final PhaseShiftPhysics phaseShiftPhysics = new PhaseShiftPhysics();
    private final FrozenExplosions frozenExplosions = new FrozenExplosions();

    // Single-entity short local stasis applied by Phase Caliper: entity UUID -> remaining ticks
    private final Map<UUID, Integer> singleEntityStasis = new HashMap<>();

    private int syncTickCounter = 0;
    /** Sync rounds since every field was last sent whether it changed or not (refreshes HUD telemetry). */
    private int syncRoundsSinceRefresh = 0;
    private static final int SYNC_REFRESH_ROUNDS = 10;
    /** What each field looked like to clients when it was last sent in a periodic sync. */
    private final Map<String, List<Object>> lastSyncSignature = new HashMap<>();
    /** FieldSync packets sent, for the performance test. */
    private long fieldSyncPacketsSent;
    private boolean hasOperationalStasis = false;
    private boolean hasRecordingFields = false;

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
        return !savedData.getFieldsMap().isEmpty() || !singleEntityStasis.isEmpty();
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
        for (ChronoField field : savedData.getFieldsMap().values()) {
            if (!field.isTemporary()) {
                recording = true;
            }
            if (field.isOperational() && field.getMode() == TimeMode.STASIS) {
                stasis = true;
            }
            if (stasis && recording) break;
        }
        setOperationalStasis(stasis);
        this.hasRecordingFields = recording;
    }

    private void setOperationalStasis(boolean stasis) {
        if (this.hasOperationalStasis == stasis) return;
        this.hasOperationalStasis = stasis;
        // A manager being constructed is not in MANAGERS yet, so a new Stasis must not wait for the scan
        if (stasis) anyOperationalStasis = true;
        else refreshAnyOperationalStasis();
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

    /** Hourglass bubbles are never pushed out to make room for orb and arrow bubbles. */
    public static final String HOURGLASS_PREFIX = "hourglass_";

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
            if (f.isTemporary() && !f.getId().startsWith(HOURGLASS_PREFIX)) {
                tempCount++;
                if (oldestTemp == null || f.getCreatedOrder() < oldestTemp.getCreatedOrder()) {
                    oldestTemp = f;
                }
            }
        }
        if (tempCount >= MAX_TEMPORARY_ORB_FIELDS && oldestTemp != null) {
            removeField(oldestTemp.getId());
        }

        long order = savedData.allocateOrder();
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
        savedData.setDirty();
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
    public void propagateChainModeAndStatus(ChronoField master) {
        List<ChronoField> followers = collectChainFollowers(master.getId());
        if (followers.isEmpty()) return;

        TimeMode masterMode = master.getMode();
        boolean masterActive = master.isActive();
        double masterScale = master.getConfiguredTimeScale();

        for (ChronoField follower : followers) {
            if (!masterActive && follower.getMode() == TimeMode.REWIND) {
                follower.getCausalityRecorder().releaseRewoundEntities(level);
                follower.finishRewind();
            }
            follower.setActive(masterActive);
            if (masterMode == TimeMode.DILATION || masterMode == TimeMode.STASIS) {
                if (follower.getMode() == TimeMode.LOOP) {
                    follower.getLoopRecorder().stop(level);
                }
                if (follower.getMode() == TimeMode.REWIND) {
                    follower.getCausalityRecorder().releaseRewoundEntities(level);
                }
                follower.setMode(masterMode);
                follower.setConfiguredTimeScale(masterScale);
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
            if (follower.isTemporary()) continue;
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
        spatialIndex.indexField(field);
        broadcastFieldSync(field);
    }

    public void reindexField(ChronoField field) {
        spatialIndex.indexField(field);
        savedData.setDirty();
        broadcastFieldSync(field);
    }

    public void markDirtyAndSync(ChronoField field) {
        refreshCachedFlags();
        savedData.setDirty();
        broadcastFieldSync(field);
    }

    // ---- Single-Entity Local Stasis (Phase Caliper) ----

    public void applyLocalEntityStasis(UUID entityId, int durationTicks) {
        int ticks = Math.max(1, durationTicks);
        singleEntityStasis.put(entityId, ticks);
        Entity e = level.getEntity(entityId);
        if (e != null) {
            phaseShiftPhysics.updateBoundaryState(e, 0.0, true);
            broadcastEntityStasis(e, ticks);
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
            phaseShiftPhysics.updateBoundaryState(e, 1.0, false);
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
        for (ChronoField field : fields) {
            boolean allLoaded = spatialIndex.areAllFieldChunksLoaded(level, field);
            boolean shouldPause = !allLoaded;
            if (field.isPausedUnloadedChunk() != shouldPause) {
                field.setPausedUnloadedChunk(shouldPause);
                broadcastFieldSync(field);
            }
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
            if (passenger instanceof Player rider && field.isPlayerExempt(rider)) return true;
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

        ChronoField best = null;
        int matchCount = 0;
        double productScale = 1.0;
        double minScale = Double.POSITIVE_INFINITY;
        double maxScale = Double.NEGATIVE_INFINITY;
        ChronoField minField = null;
        ChronoField maxField = null;
        ChronoField newest = null;
        ChronoField stasisOrRewind = null;

        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (!f.isOperational() || !f.contains(x, y, z)) continue;
            if (subjectEntity instanceof Player p) {
                if (f.isPlayerExempt(p)) continue;
            } else if (subjectEntity != null) {
                if (!f.affectsEntity(subjectEntity)) continue;
                // A horse, boat or minecart carrying an exempt player is exempt too, or it would hold its rider still
                if (subjectEntity.isVehicle() && carriesExemptPlayer(subjectEntity, f)) continue;
            } else {
                if (!f.affectsBlocks()) continue;
            }

            matchCount++;
            if (best == null || f.getPriority() > best.getPriority()) {
                best = f;
            }
            if (newest == null || f.getCreatedOrder() > newest.getCreatedOrder()) {
                newest = f;
            }
            double s = f.getEffectiveTimeScale();
            if (f.getMode() == TimeMode.STASIS || f.getMode() == TimeMode.REWIND) {
                if (stasisOrRewind == null || f.getPriority() >= stasisOrRewind.getPriority()) {
                    stasisOrRewind = f;
                }
            }
            if (f.getMode() == TimeMode.DILATION) {
                productScale *= s;
            }
            if (minField == null || s < minScale || (s == minScale && f.getPriority() > minField.getPriority())) {
                minScale = s;
                minField = f;
            }
            if (maxField == null || s > maxScale || (s == maxScale && f.getPriority() > maxField.getPriority())) {
                maxScale = s;
                maxField = f;
            }
        }

        if (matchCount == 0 || best == null) {
            return ResolvedFieldState.NORMAL;
        }

        if (matchCount == 1) {
            return new ResolvedFieldState(best, best.getMode(), best.getEffectiveTimeScale(), best.getTicksToRunThisServerTick());
        }

        OverlapRule rule = ChronoFieldConfig.get().getOverlapRule();
        return switch (rule) {
            case NEWEST -> new ResolvedFieldState(newest, newest.getMode(), newest.getEffectiveTimeScale(), newest.getTicksToRunThisServerTick());
            case MIN_SPEED -> {
                ChronoField chosen = stasisOrRewind != null ? stasisOrRewind : minField;
                int ticks = minScale <= 0.0 ? 0 : chosen.getTicksToRunThisServerTick();
                yield new ResolvedFieldState(chosen, minScale == 0.0 ? TimeMode.STASIS : chosen.getMode(), minScale, ticks);
            }
            case MAX_SPEED -> new ResolvedFieldState(
                    maxField, maxField.getMode(), maxScale, maxField.getTicksToRunThisServerTick());
            case PRIORITY_MULTIPLICATIVE -> {
                // Stasis (0x) and Rewind always override Dilation acceleration!
                if (stasisOrRewind != null) {
                    yield new ResolvedFieldState(stasisOrRewind, stasisOrRewind.getMode(), stasisOrRewind.getEffectiveTimeScale(), 0);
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

    public void onStartServerTick() {
        long gameTime = level.getGameTime();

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
                }
            }
        }

        // Update Chrono-Links: propagate analog redstone ONLY when the source Anchor is in ANALOG_SPEED mode
        // (so Synchronized Anchor Chains in Ignore/Toggle/Rewind Pulse mode never get pinned to 0.05x!)
        for (ChronoField field : savedData.getFieldsMap().values()) {
            String linkedId = field.getLinkedRedstoneFieldId();
            if (linkedId != null) {
                int analogPower = resolveChainAnalogPower(linkedId);
                field.setRedstoneOverridePower(analogPower);
            }
        }

        // Check chunk loaded safety, advance fractional accumulators, open causality tick buckets
        boolean stasis = false;
        boolean recording = false;
        for (ChronoField field : savedData.getFieldsMap().values()) {
            boolean allLoaded = spatialIndex.areAllFieldChunksLoaded(level, field);
            field.setPausedUnloadedChunk(!allLoaded);
            field.advanceTickAccumulator();

            if (!field.isTemporary()) {
                recording = true;
            }
            if (field.isOperational()) {
                if (field.getMode() == TimeMode.STASIS) {
                    stasis = true;
                }
                if (field.getMode() != TimeMode.REWIND && !field.isTemporary()) {
                    field.getCausalityRecorder().beginTick(level, field, gameTime);
                }
            } else if (field.getCausalityRecorder().hasHeldRewoundEntities()) {
                field.getCausalityRecorder().releaseRewoundEntities(level);
            }
        }
        setOperationalStasis(stasis);
        this.hasRecordingFields = recording;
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
                        broadcastFieldSync(field);
                        break;
                    }
                    emitRewindFx(field, restored);
                }
                if (field.getRewindRemainingTicks() <= 0 && field.getMode() == TimeMode.REWIND) {
                    field.getCausalityRecorder().releaseRewoundEntities(level);
                    field.finishRewind();
                    broadcastFieldSync(field);
                }
            } else if (!field.isTemporary()) {
                // Commit forward causality snapshot for potential future Rewind (skipped for temporary orbs)
                field.getCausalityRecorder().finishTick(level, field);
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
        phaseShiftPhysics.tickCleanup();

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
                for (ChronoField field : allFields) {
                    int followers = followerCounts != null ? followerCounts.getOrDefault(field.getId(), 0) : 0;
                    // Running slow or fractional Dilation keeps the tight resync: clients step its tick
                    // accumulator themselves and would drift. At 1x, 2x, 3x... the accumulator stays at zero.
                    double scale = field.getEffectiveTimeScale();
                    boolean clientsStepIt = field.getMode() == TimeMode.DILATION && field.isOperational()
                            && Math.abs(scale - Math.rint(scale)) > 1.0E-6;
                    List<Object> signature = syncSignature(field, followers);
                    List<Object> previous = lastSyncSignature.put(field.getId(), signature);
                    if (refresh || clientsStepIt || !signature.equals(previous)) {
                        broadcastFieldSync(field, followers);
                    }
                }
                if (lastSyncSignature.size() > allFields.size()) {
                    lastSyncSignature.keySet().retainAll(savedData.getFieldsMap().keySet());
                }
            }
        }
    }

    /**
     * Everything a client sees of a field, except the per-tick telemetry: tick time, flux noise below one
     * unit, and the rewind history only to the second (it grows every tick while it fills up). Includes which nearby players are exempt: becoming a spectator changes that.
     */
    private List<Object> syncSignature(ChronoField field, int followers) {
        LoopRecorder loop = field.getLoopRecorder();
        Vec3 c = field.getCenter();
        List<Object> sig = new ArrayList<>(40);
        Collections.addAll(sig, c.x, c.y, c.z, field.getRadius(), field.getShape(), field.getBoundingBox(), field.getMode(),
                field.getConfiguredTimeScale(), field.getEffectiveTimeScale(), field.getTickAccumulator(),
                field.isActive(), field.isPausedUnloadedChunk(), field.isStarvedOfFlux(), field.isOverloaded(),
                Math.round(field.getLastReportedFlux()), Math.round(field.getLastReportedMaxFlux()),
                field.getCausalityRecorder().recordedTickCount() / 20, field.getMaxRewindTicks(), field.getRewindSpeed(),
                field.isAutoRewindOnExplosion(), field.getRewindRemainingTicks(), field.getPriority(),
                loop.getState(), loop.getProgress(), loop.getRecordedLayerCount(), loop.getMaxLayers(),
                field.getExemptionMode(), field.isCreativeMode(), field.getVisibility(), field.getFilterMode(),
                field.getFilteredEntityTypes().size(), field.getFilteredEntityTypes().hashCode(),
                field.getLinkedRedstoneFieldId(), followers);
        double maxDist = field.getRadius() + 128.0;
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(c) <= maxDist * maxDist && field.isPlayerExempt(player)) {
                sig.add(player.getUUID());
            }
        }
        return sig;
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
        Set<String> visited = new HashSet<>();
        String currentId = sourceId;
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
        for (ChronoField field : savedData.getFieldsMap().values()) {
            ModNetworking.sendToPlayer(player, FieldSyncPayload.fromField(
                    level.dimension(), field, field.isPlayerExempt(player), countLinkedFollowers(field.getId())));
        }
    }

    public void broadcastFieldSync(ChronoField field) {
        if (level.players().isEmpty()) return;
        broadcastFieldSync(field, countLinkedFollowers(field.getId()));
    }

    private void broadcastFieldSync(ChronoField field, int followers) {
        ResourceKey<Level> dim = level.dimension();
        double maxDist = field.getRadius() + 128.0;
        double maxDistSq = maxDist * maxDist;
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(field.getCenter()) <= maxDistSq) {
                ModNetworking.sendToPlayer(player, FieldSyncPayload.fromField(dim, field, field.isPlayerExempt(player), followers));
                fieldSyncPacketsSent++;
            }
        }
    }

    public void broadcastFieldRemove(String fieldId) {
        FieldRemovePayload payload = new FieldRemovePayload(level.dimension(), fieldId);
        for (ServerPlayer player : level.players()) {
            ModNetworking.sendToPlayer(player, payload);
        }
    }
}
